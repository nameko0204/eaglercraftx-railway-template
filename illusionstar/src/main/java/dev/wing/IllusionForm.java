package dev.wing;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.EulerAngle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 幻影の姿(Illusionary風の装飾)。/illusion で、自分のオン・オフを切り替える。
 *
 * 体はそのまま。まわりに次の飾りが付く。
 *  - 胴体の前のハート(自分の向きに合わせて動く)
 *  - 傾きながらゆれて回る、青と白の市松模様の立方体(大小)と、黒い板、頭上の冠
 *  - 頭上で回る青いリング
 *  - 足元に付いてくる、青と白のチェス盤の床(見た目だけの偽ブロック)
 *
 * 飾りは、防具立てに羊毛ブロックを載せて作る。立方体や板は、複数のブロックを
 * 「ひとつの塊」として同じ向き・同じ傾きに揃えて動かす(位置も同じ回転で計算)。
 */
public class IllusionForm implements Listener, CommandExecutor {

    // ---- 調整用の数字 ----
    private static final double ORBIT_SPEED = 0.05D;    // 飾りが体のまわりを回る速さ(ラジアン/tick)
    private static final double BOB_HEIGHT = 0.12D;     // 上下にゆれる幅
    private static final int FLOOR_RADIUS = 2;          // 床の広さ(2 → 5x5ブロック)
    private static final boolean SHOW_FLOOR = true;     // 足元のチェス盤(重いときは false)
    private static final boolean SHOW_RING = false;      // 頭上の青いリング
    // ---- 画面の文字(動画の「time folds / inward / perfect puppet」) ----
    private static final String[] TEXT_LINES = {"time folds", "inward", "perfect puppet"};
    private static final int[] TEXT_INDENT = {0, 2, 6};     // 行ごとの字下げ(文字数。動画から見積もり)
    private static final double TEXT_DISTANCE = 4.0D;       // 視線の先の距離(遠いほど小さく見える)
    private static final double TEXT_LEFT = 1.7D;           // 視線から左へずらす量
    private static final double TEXT_UP = 1.0D;             // 視線から上へずらす量
    private static final double TEXT_LINE_GAP = 0.28D;      // 行の間隔
    private static final double TEXT_CHAR_WIDTH = 0.13D;    // 1文字の幅(左揃えの計算用)
    private static final int TEXT_TICKS = 60;               // 文字を出している時間(3秒)
    // ---- 近くにいる人にだけ聞こえる曲(音符ブロックの音を、サーバー側から鳴らす) ----
    private static final boolean MUSIC = false;   // 曲は /illu に移したので、こちらの音符ブロックの曲は止めてある
    private static final double MUSIC_RADIUS = 24.0D;       // 曲が聞こえる範囲(自分の周り)
    private static final float MUSIC_VOLUME = 2.0F;         // 大きいほど遠くまで聞こえる
    private static final int MUSIC_STEP_TICKS = 5;          // 1音の長さ(5tick=0.25秒。小さいほど速い)
    // 0=低いファ#(ふつうの音符ブロックの一番低い音)、12=1オクターブ上、24=2オクターブ上。-1=休み。
    // 音階: 0=ファ#、2=ソ#、3=ラ、5=シ、7=ド#、8=レ、10=ミ(ファ#短調)
    private static final int[] MELODY = {
            12, -1, 15, -1, 19, -1, 15, -1,
            17, -1, 14, -1, 15, -1, -1, -1,
            12, -1, 15, -1, 19, -1, 20, -1,
            22, -1, 20, -1, 19, -1, -1, -1
    };
    private static final int[] BASS = {
            0, -1, -1, -1, 0, -1, -1, -1,
            8, -1, -1, -1, 8, -1, -1, -1,
            3, -1, -1, -1, 3, -1, -1, -1,
            7, -1, -1, -1, 7, -1, -1, -1
    };
    private static final int UPDATE_TICKS = 3;             // 飾りを動かす間隔(tick)。大きいほど軽いが、動きが粗くなる
    private static final boolean TILT = true;           // 傾き(false なら、傾けずに回すだけ)

    /**
     * 傾きの向きの補正。飾りを傾けたとき、ブロックの向きと塊の位置が
     * 食い違って(立方体が崩れて)見えたら、食い違う軸のほうを -1.0 にする。
     * PITCH=前後の傾き、ROLL=左右の傾き。
     */
    private static final double POSE_PITCH_SIGN = 1.0D;
    private static final double POSE_ROLL_SIGN = 1.0D;

    // ---- 胴体のハート(小さいブロック5×5個のドット絵) ----
    private static final boolean SHOW_HEART = false;        // ハート(防具立てが16個増えるので、軽さ優先でオフ)
    private static final String[] HEART = {
            ".X.X.",
            "XXXXX",
            "XXXXX",
            ".XXX.",
            "..X.."
    };
    private static final double HEART_PIXEL = 0.3125D;      // ドット1個の大きさ
    private static final double HEART_DISTANCE = 0.6D;      // 体の前の距離
    private static final double HEART_CENTER_Y = 1.0D;      // ハートの中心の高さ(足元から)
    private static final byte HEART_COLOR = 0;              // ハートの色(0=白、14=赤)
    private static final double SMALL_CENTER_OFFSET = 0.88D; // 小さい防具立ての足元から頭ブロックの中心まで

    private static final double SEGMENT = 0.625D;       // ブロック1個ぶんの大きさ
    private static final double PIVOT_HEIGHT = 1.5D;    // 防具立ての足元から、頭の回転の中心まで
    private static final double BLOCK_CENTER_ABOVE_PIVOT = 0.25D; // 回転の中心から、頭ブロックの中心まで

    private static final byte BLUE = 11;
    private static final byte WHITE = 0;
    private static final byte BLACK = 15;

    private final JavaPlugin plugin;
    private final Map<UUID, Form> active = new HashMap<UUID, Form>();

    public IllusionForm(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        new BukkitRunnable() {
            @Override
            public void run() {
                tick();
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    /** サーバー停止時: 全員の変身を解く。 */
    public void cleanup() {
        for (Form f : new ArrayList<Form>(active.values())) {
            deactivate(f.player.getUniqueId());
        }
    }

    // ---- 飾り(ひとつの塊 = Body) ----

    private static ItemStack wool(byte color) {
        return new ItemStack(Material.WOOL, 1, (short) color);
    }

    /** 塊の設計図。ブロックの位置は、塊の中心からのずれ(local)で持つ。 */
    private static class Body {
        final List<double[]> local = new ArrayList<double[]>();   // {x, y, z}
        final List<ItemStack> heads = new ArrayList<ItemStack>();
        double ox;      // 体からの位置(回る前)
        double oy;
        double oz;
        double pitchAmp;    // 前後の傾きの大きさ(ラジアン)
        double rollAmp;     // 左右の傾きの大きさ(ラジアン)
        double pitchSpeed;
        double rollSpeed;
        double phase;
        double yawFactor;   // 自分で回る速さ(軌道の回転に対する倍率)

        Body at(double x, double y, double z) {
            ox = x;
            oy = y;
            oz = z;
            return this;
        }

        Body tilt(double pitch, double roll, double pSpeed, double rSpeed, double ph, double yaw) {
            pitchAmp = pitch;
            rollAmp = roll;
            pitchSpeed = pSpeed;
            rollSpeed = rSpeed;
            phase = ph;
            yawFactor = yaw;
            return this;
        }

        void add(double x, double y, double z, byte color) {
            local.add(new double[] {x, y, z});
            heads.add(wool(color));
        }

        /** 市松模様の塊(となり合うブロックが青と白になる)。 */
        Body checker(int nx, int ny, int nz) {
            for (int i = 0; i < nx; i++) {
                for (int j = 0; j < ny; j++) {
                    for (int k = 0; k < nz; k++) {
                        add((i - (nx - 1) / 2.0D) * SEGMENT,
                                (j - (ny - 1) / 2.0D) * SEGMENT,
                                (k - (nz - 1) / 2.0D) * SEGMENT,
                                ((i + j + k) & 1) == 0 ? BLUE : WHITE);
                    }
                }
            }
            return this;
        }

        /** 縦に積んだ黒い板。 */
        Body panel(int height) {
            for (int j = 0; j < height; j++) {
                add(0, (j - (height - 1) / 2.0D) * SEGMENT, 0, BLACK);
            }
            return this;
        }
    }

    private static List<Body> buildBodies() {
        List<Body> b = new ArrayList<Body>();
        // 大きな市松模様の立方体(左前)
        b.add(new Body().checker(2, 2, 2).at(-1.5D, 1.3D, 0.2D)
                .tilt(0.45D, 0.40D, 0.06D, 0.045D, 0.0D, 0.5D));
        // 小さめの市松模様の塊(右手前、低い位置)
        // 黒い板(縦に2個、大きく傾く)
        b.add(new Body().panel(2).at(1.3D, 1.7D, -0.7D)
                .tilt(0.35D, 0.55D, 0.055D, 0.04D, 3.1D, 0.3D));
        // 頭上の冠(青いブロック1個)
        Body crown = new Body().at(0.0D, 3.0D, 0.0D)
                .tilt(0.25D, 0.25D, 0.08D, 0.06D, 0.9D, 1.0D);
        crown.add(0, 0, 0, BLUE);
        b.add(crown);
        return b;
    }

    // ---- 変身中の状態 ----

    private class Form {
        final Player player;
        final List<Body> bodies = buildBodies();
        final List<ArmorStand> stands = new ArrayList<ArmorStand>(); // 全塊のブロックを順に
        final List<ArmorStand> heart = new ArrayList<ArmorStand>();
        final List<ArmorStand> text = new ArrayList<ArmorStand>();  // 画面左上の文字(名札)
        final List<double[]> heartCells = new ArrayList<double[]>(); // {横, 高さ}
        double orbit = 0.0D;
        int ticks = 0;
        int musicStep = 0;

        // 床
        final Set<Long> floorCells = new HashSet<Long>();
        int floorY = Integer.MIN_VALUE;
        int lastBx = Integer.MIN_VALUE;
        int lastBz = Integer.MIN_VALUE;
        List<Player> viewers = new ArrayList<Player>();

        Form(Player player) {
            this.player = player;
        }
    }

    // ---- コマンド ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("ゲーム内から実行してください。");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission("illusion.use")) {
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return true;
        }
        if (active.containsKey(p.getUniqueId())) {
            deactivate(p.getUniqueId());
            p.sendMessage(ChatColor.GRAY + "幻影の姿を解いた。");
        } else {
            activate(p);
        }
        return true;
    }

    private ArmorStand spawnStand(Player p, boolean small, ItemStack head) {
        ArmorStand s = p.getWorld().spawn(p.getLocation(), ArmorStand.class);
        s.setVisible(false);
        s.setGravity(false);
        s.setMarker(true);
        s.setSmall(small);
        s.setInvulnerable(true);
        s.setSilent(true);
        s.setBasePlate(false);
        s.setHelmet(head);
        return s;
    }

    private void activate(Player p) {
        Form f = new Form(p);
        for (Body body : f.bodies) {
            for (ItemStack head : body.heads) {
                f.stands.add(spawnStand(p, false, head));
            }
        }
        // 胴体のハート
        for (int r = 0; SHOW_HEART && r < HEART.length; r++) {
            for (int c = 0; c < HEART[r].length(); c++) {
                if (HEART[r].charAt(c) != 'X') {
                    continue;
                }
                f.heart.add(spawnStand(p, true, wool(HEART_COLOR)));
                double lateral = (c - (HEART[r].length() - 1) / 2.0D) * HEART_PIXEL;
                double height = HEART_CENTER_Y + ((HEART.length - 1) / 2.0D - r) * HEART_PIXEL;
                f.heartCells.add(new double[] {lateral, height});
            }
        }
        active.put(p.getUniqueId(), f);
        // 文字: 見えない防具立ての名札を、視線の左上に出す(白、マイクラの標準フォント)
        for (String line : TEXT_LINES) {
            ArmorStand s = p.getWorld().spawn(p.getLocation(), ArmorStand.class);
            s.setVisible(false);
            s.setGravity(false);
            s.setMarker(true);
            s.setInvulnerable(true);
            s.setSilent(true);
            s.setBasePlate(false);
            s.setCustomName(ChatColor.WHITE + line);
            s.setCustomNameVisible(true);
            f.text.add(s);
        }
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_ENDERMEN_TELEPORT, 1.0f, 0.6f);
        tickOne(f);
    }

    private void deactivate(UUID id) {
        Form f = active.remove(id);
        if (f == null) {
            return;
        }
        for (ArmorStand s : f.stands) {
            s.remove();
        }
        f.stands.clear();
        for (ArmorStand s : f.heart) {
            s.remove();
        }
        f.heart.clear();
        for (ArmorStand s : f.text) {
            s.remove();
        }
        f.text.clear();
        revertFloor(f);
    }

    // ---- 毎tickの動き ----

    private void tick() {
        for (Form f : new ArrayList<Form>(active.values())) {
            if (!f.player.isOnline() || f.player.isDead()) {
                deactivate(f.player.getUniqueId());
                continue;
            }
            tickOne(f);
        }
    }

    // 回転(右手系: x=東、y=上、z=南)。
    private static double[] rotX(double[] v, double a) {
        double c = Math.cos(a);
        double s = Math.sin(a);
        return new double[] {v[0], v[1] * c - v[2] * s, v[1] * s + v[2] * c};
    }

    private static double[] rotZ(double[] v, double a) {
        double c = Math.cos(a);
        double s = Math.sin(a);
        return new double[] {v[0] * c - v[1] * s, v[0] * s + v[1] * c, v[2]};
    }

    /** マイクラの向き(yaw)の回転。向き0で+z(南)を向き、角度が増えると (-sin, cos) の方向へ向く。 */
    private static double[] rotYaw(double[] v, double a) {
        double c = Math.cos(a);
        double s = Math.sin(a);
        return new double[] {v[0] * c - v[2] * s, v[1], v[0] * s + v[2] * c};
    }

    private void tickOne(Form f) {
        f.ticks++;
        f.orbit += ORBIT_SPEED;
        Player p = f.player;
        Location base = p.getLocation();
        double bob = Math.sin(f.ticks * 0.12D) * BOB_HEIGHT;
        World w = base.getWorld();

        boolean doMove = f.ticks % UPDATE_TICKS == 0;   // 飾りは、UPDATE_TICKS ごとにだけ動かす(軽くするため)
        int idx = 0;
        for (Body body : doMove ? f.bodies : new ArrayList<Body>()) {
            // 塊の中心: 体のまわりを回る
            double[] center = rotYaw(new double[] {body.ox, body.oy, body.oz}, f.orbit);
            double cx = base.getX() + center[0];
            double cy = base.getY() + center[1] + bob;
            double cz = base.getZ() + center[2];

            // 塊の向きと傾き(ゆれる)
            double yaw = f.orbit * body.yawFactor + body.phase;
            double pitch = 0.0D;
            double roll = 0.0D;
            if (TILT) {
                pitch = body.pitchAmp * Math.sin(f.ticks * body.pitchSpeed + body.phase);
                roll = body.rollAmp * Math.sin(f.ticks * body.rollSpeed + body.phase * 1.3D);
            }

            // 頭ブロックの中心は、回転の中心の少し上にある。これも同じ回転で動く。
            double[] pivotToBlock = new double[] {0, BLOCK_CENTER_ABOVE_PIVOT, 0};
            pivotToBlock = rotYaw(rotZ(rotX(pivotToBlock, pitch), roll), yaw);

            for (int i = 0; i < body.local.size(); i++) {
                double[] v = body.local.get(i);
                v = rotYaw(rotZ(rotX(v, pitch), roll), yaw);   // 塊まるごと、同じ回転
                double tx = cx + v[0];
                double ty = cy + v[1];
                double tz = cz + v[2];

                Location l = new Location(w,
                        tx - pivotToBlock[0],
                        ty - pivotToBlock[1] - PIVOT_HEIGHT,
                        tz - pivotToBlock[2],
                        (float) Math.toDegrees(yaw), 0.0f);
                ArmorStand s = f.stands.get(idx++);
                s.teleport(l);
                s.setHeadPose(new EulerAngle(pitch * POSE_PITCH_SIGN, 0.0D, roll * POSE_ROLL_SIGN));
            }
        }

        // ハート: 回らずに、自分の向きに合わせて胴体の前に付く
        double yawP = Math.toRadians(base.getYaw());
        double fx = -Math.sin(yawP);
        double fz = Math.cos(yawP);
        double rx = -Math.cos(yawP);
        double rz = -Math.sin(yawP);
        for (int i = 0; doMove && i < f.heart.size(); i++) {
            double[] cell = f.heartCells.get(i);
            Location l = base.clone().add(
                    fx * HEART_DISTANCE + rx * cell[0],
                    cell[1] - SMALL_CENTER_OFFSET,
                    fz * HEART_DISTANCE + rz * cell[0]);
            f.heart.get(i).teleport(l);
        }

        if (MUSIC && f.ticks % MUSIC_STEP_TICKS == 0) {
            playMusic(f, base);
        }

        // 文字: 視線の左上に、左揃えで並べる。一定時間で消える。
        if (!f.text.isEmpty()) {
            if (f.ticks > TEXT_TICKS) {
                for (ArmorStand s : f.text) {
                    s.remove();
                }
                f.text.clear();
            } else {
                Location eye = p.getEyeLocation();
                double ey = Math.toRadians(eye.getYaw());
                double trx = -Math.cos(ey);
                double trz = -Math.sin(ey);
                double dx = eye.getDirection().getX() * TEXT_DISTANCE;
                double dy = eye.getDirection().getY() * TEXT_DISTANCE;
                double dz = eye.getDirection().getZ() * TEXT_DISTANCE;
                for (int i = 0; i < f.text.size(); i++) {
                    double width = TEXT_LINES[i].length() * TEXT_CHAR_WIDTH;
                    // 名札は中央揃えなので、行の左端がそろうように、半分の幅だけ右へずらす
                    double shift = -TEXT_LEFT + TEXT_INDENT[i] * TEXT_CHAR_WIDTH + width / 2.0D;
                    Location l = new Location(w,
                            eye.getX() + dx + trx * shift,
                            eye.getY() + dy + TEXT_UP - i * TEXT_LINE_GAP - 0.5D, // 名札は足元より0.5上に出る
                            eye.getZ() + dz + trz * shift);
                    f.text.get(i).teleport(l);
                }
            }
        }

        if (SHOW_RING && f.ticks % 2 == 0) {
            drawRing(w, base.clone().add(0, 2.3D + bob, 0), 0.9D, f.orbit * 1.4D);
            drawRing(w, base.clone().add(0, 2.6D + bob, 0), 0.6D, -f.orbit * 2.0D);
        }
        if (f.ticks % 4 == 0) {
            w.spawnParticle(Particle.FIREWORKS_SPARK, base.clone().add(0, 1.2D, 0),
                    2, 0.8D, 0.9D, 0.8D, 0.02D);
        }
        if (SHOW_FLOOR) {
            updateFloor(f);
        }
    }

    private static float pitchOf(int semitone) {
        return (float) Math.pow(2.0D, (semitone - 12) / 12.0D);
    }

    /** 自分の位置から、1音ぶんを鳴らす。範囲内のプレイヤーだけに、距離に応じた大きさで聞こえる。 */
    private void playMusic(Form f, Location from) {
        int step = f.musicStep++ % MELODY.length;
        int lead = MELODY[step];
        int bass = BASS[step];
        double r2 = MUSIC_RADIUS * MUSIC_RADIUS;
        for (Player o : from.getWorld().getPlayers()) {
            if (o.getLocation().distanceSquared(from) > r2) {
                continue;
            }
            if (lead >= 0) {
                o.playSound(from, Sound.BLOCK_NOTE_HARP, MUSIC_VOLUME, pitchOf(lead));
            }
            if (bass >= 0) {
                o.playSound(from, Sound.BLOCK_NOTE_BASS, MUSIC_VOLUME, pitchOf(bass));
            }
        }
    }

    private void drawRing(World w, Location c, double r, double phase) {
        int n = 8;
        for (int i = 0; i < n; i++) {
            double t = phase + i * 2.0D * Math.PI / n;
            Location l = c.clone().add(Math.cos(t) * r, 0, Math.sin(t) * r);
            w.spawnParticle(Particle.REDSTONE, l, 0, 0.2D, 0.5D, 1.0D, 1.0D);
        }
    }

    // ---- 足元のチェス盤(見た目だけの偽ブロック) ----

    private static long pack(int x, int z) {
        return (((long) x) << 32) | (z & 0xffffffffL);
    }

    private void updateFloor(Form f) {
        Player p = f.player;
        Location l = p.getLocation();
        int bx = l.getBlockX();
        int bz = l.getBlockZ();
        int fy = l.getBlockY() - 1;
        boolean first = f.floorY == Integer.MIN_VALUE;
        if (!first) {
            if (!p.isOnGround()) {
                return; // ジャンプ中は動かさない
            }
            if (bx == f.lastBx && bz == f.lastBz && fy == f.floorY) {
                return;
            }
        }

        World w = l.getWorld();
        List<Player> nearby = new ArrayList<Player>();
        for (Player o : w.getPlayers()) {
            if (o.getLocation().distanceSquared(l) <= 60.0D * 60.0D) {
                nearby.add(o);
            }
        }

        Set<Long> next = new HashSet<Long>();
        for (int dx = -FLOOR_RADIUS; dx <= FLOOR_RADIUS; dx++) {
            for (int dz = -FLOOR_RADIUS; dz <= FLOOR_RADIUS; dz++) {
                int x = bx + dx;
                int z = bz + dz;
                if (w.getBlockAt(x, fy, z).getType().isSolid()) {
                    next.add(pack(x, z));
                }
            }
        }

        // もう要らないマスを元に戻す
        int oldY = f.floorY;
        for (Long key : f.floorCells) {
            boolean stillThere = fy == oldY && next.contains(key);
            if (!stillThere) {
                int x = (int) (key >> 32);
                int z = (int) (key & 0xffffffffL);
                Block b = w.getBlockAt(x, oldY, z);
                for (Player o : f.viewers) {
                    if (o.isOnline()) {
                        o.sendBlockChange(b.getLocation(), b.getType(), b.getData());
                    }
                }
            }
        }
        // 新しいマスを送る(青と白の格子)
        for (Long key : next) {
            int x = (int) (key >> 32);
            int z = (int) (key & 0xffffffffL);
            byte color = ((x + z) & 1) == 0 ? BLUE : WHITE;
            for (Player o : nearby) {
                o.sendBlockChange(new Location(w, x, fy, z), Material.WOOL, color);
            }
        }

        f.viewers = nearby;
        f.floorCells.clear();
        f.floorCells.addAll(next);
        f.floorY = fy;
        f.lastBx = bx;
        f.lastBz = bz;
    }

    private void revertFloor(Form f) {
        if (f.floorY == Integer.MIN_VALUE) {
            return;
        }
        World w = f.player.getWorld();
        for (Long key : f.floorCells) {
            int x = (int) (key >> 32);
            int z = (int) (key & 0xffffffffL);
            Block b = w.getBlockAt(x, f.floorY, z);
            for (Player o : f.viewers) {
                if (o.isOnline()) {
                    o.sendBlockChange(b.getLocation(), b.getType(), b.getData());
                }
            }
        }
        f.floorCells.clear();
        f.floorY = Integer.MIN_VALUE;
    }

    // ---- イベント ----

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        deactivate(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        deactivate(event.getEntity().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        deactivate(event.getPlayer().getUniqueId());
    }
}

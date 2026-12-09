package dev.wing;

import org.bukkit.ChatColor;
import org.bukkit.GameMode;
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
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.material.MaterialData;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 幻のチェス: 「幻のチェス駒」(ネザー水晶)を右クリックすると、
 * 床に青と白のチェス盤の模様が広がり、ポーンが3体せり上がる。
 * ポーンは一瞬で前へ突進し、青と白の四角い破片になって消える。
 * 通り道の相手にダメージを与える。
 *
 * ポーンは防具立て(見えない台)に、羊毛ブロックを頭として載せて作る(見た目だけ)。
 * 床の模様は、近くのプレイヤーの画面にだけ見せる偽のブロックで、
 * ワールド自体は書き換えない。
 */
public class ChessCharge implements Listener, CommandExecutor {

    // ---- 調整用の数字 ----
    private static final long COOLDOWN_MS = 6000L;      // 再使用までの時間
    private static final double DAMAGE = 8.0D;          // 当たったときのダメージ(8.0 = ハート4個)
    private static final double SPACING = 3.2D;         // ポーンどうしの横の間隔
    private static final double START_DISTANCE = 3.0D;  // 自分からポーンまでの距離
    private static final int APPEAR_TICKS = 6;          // せり上がる時間
    private static final int CHARGE_TICKS = 8;          // 突進の時間
    private static final double CHARGE_SPEED = 1.1D;    // 突進の速さ(ブロック/tick)。進む距離=速さ×時間
    private static final double HIT_RADIUS = 1.9D;      // 駒の当たり判定の半径
    private static final double RISE_FROM = 2.5D;       // せり上がり前の沈み込み(ブロック)
    private static final int BOARD_LINGER_TICKS = 16;   // 駒が消えたあと、盤が残る時間
    private static final int SQUARES_PER_PIECE = 5;     // 出現時の白い四角の数(1体あたり)
    private static final int SQUARE_EXTRA_TICKS = 3;    // 駒が出そろったあと、白い四角が残る時間
    private static final double SQUARE_HEAD_OFFSET = 0.72D; // 小さい防具立ての足元から頭ブロック下端まで
    private static final boolean SHOW_BOARD = true;    // 床のチェス盤の模様(重いときは false)
    private static final boolean TARGET_MOBS = true;    // モブも対象(本番でプレイヤーだけなら false)

    private static final double SEGMENT = 0.625D;       // ブロック1個ぶんの大きさ(頭ブロックの大きさ)
    private static final double HEAD_OFFSET = 1.44D;    // 防具立ての足元から頭ブロック下端まで

    private static final byte BLUE = 11;                // 羊毛の色番号(青)
    private static final byte WHITE = 0;                // 羊毛の色番号(白)

    private static final String ITEM_NAME =
            ChatColor.AQUA + "" + ChatColor.BOLD + "幻のチェス駒";

    private final JavaPlugin plugin;
    private final Map<UUID, Long> cooldown = new HashMap<UUID, Long>();
    private final Set<ArmorStand> allStands = new HashSet<ArmorStand>();

    public ChessCharge(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** サーバー停止時に、残っている駒を消す。 */
    public void cleanup() {
        for (ArmorStand s : allStands) {
            s.remove();
        }
        allStands.clear();
    }

    private ItemStack createItem() {
        ItemStack item = new ItemStack(Material.QUARTZ, 1);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ITEM_NAME);
        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "右クリックで、巨大なポーンが3体現れる",
                ChatColor.GRAY + "駒は一瞬で前へ駆け抜けて、砕け散る"));
        item.setItemMeta(meta);
        return item;
    }

    private boolean isItem(ItemStack item) {
        if (item == null || item.getType() != Material.QUARTZ || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta.hasDisplayName() && ITEM_NAME.equals(meta.getDisplayName());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("ゲーム内から実行してください。");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission("chess.give")) {
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return true;
        }
        p.getInventory().addItem(createItem());
        p.sendMessage(ChatColor.AQUA + "幻のチェス駒を受け取りました。");
        return true;
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (!isItem(player.getInventory().getItemInMainHand())) {
            return;
        }
        event.setCancelled(true);

        long now = System.currentTimeMillis();
        Long last = cooldown.get(player.getUniqueId());
        if (last != null && now - last < COOLDOWN_MS) {
            return;
        }
        cooldown.put(player.getUniqueId(), now);
        new Charge(player).runTaskTimer(plugin, 0L, 1L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cooldown.remove(event.getPlayer().getUniqueId());
    }

    // ---- ポーンの形 ----

    /** ポーンを作るブロック1個ぶん。dx=横、dy=高さ、dz=前後(単位はブロック1個)。 */
    private static class Cell {
        final int dx;
        final int dy;
        final int dz;

        Cell(int dx, int dy, int dz) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }
    }

    private static void plus(List<Cell> out, int y) {
        out.add(new Cell(0, y, 0));
        out.add(new Cell(1, y, 0));
        out.add(new Cell(-1, y, 0));
        out.add(new Cell(0, y, 1));
        out.add(new Cell(0, y, -1));
    }

    /**
     * ポーンの形(下から)。
     * 0段: 広い台座 / 1〜2段: 細い胴 / 3段: 襟の広がり / 4段: 丸い頭 / 5段: 頭のてっぺん。
     * 高さは約3.75ブロック。
     */
    private static List<Cell> pawnShape() {
        List<Cell> c = new ArrayList<Cell>();
        plus(c, 0);
        c.add(new Cell(0, 1, 0));
        c.add(new Cell(0, 2, 0));
        plus(c, 3);
        plus(c, 4);
        c.add(new Cell(0, 5, 0));
        return c;
    }

    /** 左半分は白、右半分は青(動画のポーンは白と青の塗り分け)。 */
    private static ItemStack headFor(Cell cell) {
        byte color = cell.dx > 0 ? BLUE : WHITE;
        return new ItemStack(Material.WOOL, 1, (short) color);
    }

    /** ポーン1体。足元の基準位置を持ち、防具立てをまとめて動かす。 */
    private class Piece {
        private final double lateral;               // 中心からの横のずれ(右が+)
        private final List<Cell> cells = pawnShape();
        private final List<ArmorStand> stands = new ArrayList<ArmorStand>();

        Piece(double lateral) {
            this.lateral = lateral;
        }

        void spawn(Location base, Vector right, Vector forward) {
            for (Cell cell : cells) {
                ArmorStand s = base.getWorld().spawn(standLoc(base, right, forward, cell),
                        ArmorStand.class);
                s.setVisible(false);
                s.setGravity(false);
                s.setMarker(true);
                s.setSmall(false);
                s.setInvulnerable(true);
                s.setSilent(true);
                s.setBasePlate(false);
                s.setHelmet(headFor(cell));
                stands.add(s);
                allStands.add(s);
            }
        }

        private Location standLoc(Location base, Vector right, Vector forward, Cell cell) {
            return base.clone()
                    .add(right.clone().multiply(cell.dx * SEGMENT))
                    .add(forward.clone().multiply(cell.dz * SEGMENT))
                    .add(0, cell.dy * SEGMENT - HEAD_OFFSET, 0);
        }

        void moveTo(Location base, Vector right, Vector forward) {
            for (int i = 0; i < stands.size(); i++) {
                stands.get(i).teleport(standLoc(base, right, forward, cells.get(i)));
            }
        }

        void remove() {
            for (ArmorStand s : stands) {
                s.remove();
                allStands.remove(s);
            }
            stands.clear();
        }
    }

    // ---- 技本体 ----

    private class Charge extends BukkitRunnable {
        private final Player owner;
        private final World world;
        private final Vector forward;
        private final Vector right;
        private final Location origin;      // 技を出した場所(足元)
        private final List<Piece> pieces = new ArrayList<Piece>();
        private final Set<UUID> alreadyHit = new HashSet<UUID>();
        private final List<Player> viewers = new ArrayList<Player>();
        private final List<int[]> boardCells = new ArrayList<int[]>(); // {x, z, 色}
        private final int floorY;
        private final List<ArmorStand> squares = new ArrayList<ArmorStand>(); // 出現時の白い四角
        private final java.util.Random rnd = new java.util.Random();
        private boolean piecesGone = false;
        private int age = 0;

        Charge(Player owner) {
            this.owner = owner;
            this.world = owner.getWorld();
            double yaw = Math.toRadians(owner.getLocation().getYaw());
            this.forward = new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
            this.right = new Vector(-Math.cos(yaw), 0, -Math.sin(yaw));
            this.origin = owner.getLocation().clone();
            this.floorY = origin.getBlockY() - 1;

            pieces.add(new Piece(-SPACING));
            pieces.add(new Piece(0.0D));
            pieces.add(new Piece(SPACING));
            for (Piece p : pieces) {
                p.spawn(baseOf(p, 0.0D, RISE_FROM), right, forward);
            }
            if (SHOW_BOARD) {
                showBoard();
            }
            spawnSquares();
            world.playSound(origin, Sound.ENTITY_ENDERMEN_TELEPORT, 1.0f, 0.7f);
        }

        /** 出現時に、ポーンのまわりへ浮かぶ白い四角(小さい防具立てに白い羊毛を載せたもの)。 */
        private void spawnSquares() {
            for (Piece p : pieces) {
                Location base = baseOf(p, 0.0D, 0.0D);
                for (int i = 0; i < SQUARES_PER_PIECE; i++) {
                    Location l = base.clone()
                            .add(right.clone().multiply((rnd.nextDouble() - 0.5D) * 3.6D))
                            .add(forward.clone().multiply((rnd.nextDouble() - 0.5D) * 3.0D))
                            .add(0, 1.0D + rnd.nextDouble() * 3.4D - SQUARE_HEAD_OFFSET, 0);
                    ArmorStand s = world.spawn(l, ArmorStand.class);
                    s.setVisible(false);
                    s.setGravity(false);
                    s.setMarker(true);
                    s.setSmall(true);
                    s.setInvulnerable(true);
                    s.setSilent(true);
                    s.setBasePlate(false);
                    s.setHelmet(new ItemStack(Material.WOOL, 1, (short) WHITE));
                    squares.add(s);
                    allStands.add(s);
                }
            }
        }

        private void removeSquares() {
            for (ArmorStand s : squares) {
                s.remove();
                allStands.remove(s);
            }
            squares.clear();
        }

        /** ポーンの足元の位置。advance=前へ進んだ距離、sink=地面へ沈めている量。 */
        private Location baseOf(Piece p, double advance, double sink) {
            return origin.clone()
                    .add(forward.clone().multiply(START_DISTANCE + advance))
                    .add(right.clone().multiply(p.lateral))
                    .add(0, -sink, 0);
        }

        @Override
        public void run() {
            if (!owner.isOnline() && !piecesGone) {
                breakPieces();
            }
            age++;

            if (!squares.isEmpty()) {
                if (age > APPEAR_TICKS + SQUARE_EXTRA_TICKS) {
                    removeSquares();
                } else {
                    for (ArmorStand s : squares) {
                        s.teleport(s.getLocation().add(0, 0.1D, 0)); // ゆっくり浮き上がる
                    }
                }
            }

            if (piecesGone) {
                if (age > APPEAR_TICKS + CHARGE_TICKS + BOARD_LINGER_TICKS) {
                    hideBoard();
                    cancel();
                }
                return;
            }

            if (age <= APPEAR_TICKS) {
                // せり上がり(最初に勢いよく、だんだん遅く)
                double f = (double) age / APPEAR_TICKS;
                double sink = RISE_FROM * (1.0D - f) * (1.0D - f);
                for (Piece p : pieces) {
                    p.moveTo(baseOf(p, 0.0D, sink), right, forward);
                    if (age == APPEAR_TICKS) {
                        blueRing(baseOf(p, 0.0D, 0.0D).add(0, 0.2D, 0), 1.6D);
                    }
                }
                return;
            }

            int step = age - APPEAR_TICKS;
            if (step == 1) {
                world.playSound(origin, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1.5f, 0.8f);
            }
            if (step > CHARGE_TICKS) {
                breakPieces();
                return;
            }

            double advance = CHARGE_SPEED * step;
            for (Piece p : pieces) {
                Location base = baseOf(p, advance, 0.0D);
                p.moveTo(base, right, forward);
                hitCheck(base);
                world.spawnParticle(Particle.FIREWORKS_SPARK, base.clone().add(0, 1.0D, 0),
                        2, 0.4D, 0.8D, 0.4D, 0.01D);
            }
        }

        private void hitCheck(Location base) {
            Location mid = base.clone().add(0, 1.5D, 0);
            for (Entity e : world.getNearbyEntities(mid, HIT_RADIUS, 2.0D, HIT_RADIUS)) {
                if (!(e instanceof LivingEntity) || e instanceof ArmorStand || e.equals(owner)) {
                    continue;
                }
                if (e instanceof Player) {
                    if (((Player) e).getGameMode() == GameMode.SPECTATOR) {
                        continue;
                    }
                } else if (!TARGET_MOBS) {
                    continue;
                }
                if (!alreadyHit.add(e.getUniqueId())) {
                    continue; // 1回の技で、同じ相手には1回だけ
                }
                LivingEntity le = (LivingEntity) e;
                le.damage(DAMAGE, owner);
                le.setVelocity(forward.clone().multiply(0.9D).setY(0.35D));
                world.spawnParticle(Particle.FIREWORKS_SPARK, le.getLocation().add(0, 1.0D, 0),
                        10, 0.3D, 0.4D, 0.3D, 0.08D);
            }
        }

        /** 駒が消える: 青と白の四角い破片になって砕ける。 */
        private void breakPieces() {
            removeSquares();
            double endAdvance = CHARGE_SPEED * CHARGE_TICKS;
            MaterialData blue = new MaterialData(Material.WOOL, BLUE);
            MaterialData white = new MaterialData(Material.WOOL, WHITE);
            for (Piece p : pieces) {
                Location mid = baseOf(p, endAdvance, 0.0D).add(0, 1.8D, 0);
                world.spawnParticle(Particle.BLOCK_DUST, mid, 10, 0.7D, 1.2D, 0.7D, 0.1D, blue);
                world.spawnParticle(Particle.BLOCK_DUST, mid, 10, 0.7D, 1.2D, 0.7D, 0.1D, white);
                blueRing(mid.clone().add(0, -1.0D, 0), 1.6D);
                p.remove();
            }
            world.playSound(origin, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 0.6f);
            piecesGone = true;
        }

        /** 青い円(粒は少なめ)。 */
        private void blueRing(Location c, double r) {
            int n = 12;
            for (int i = 0; i < n; i++) {
                double t = i * 2.0D * Math.PI / n;
                Location l = c.clone().add(Math.cos(t) * r, 0, Math.sin(t) * r);
                world.spawnParticle(Particle.REDSTONE, l, 0, 0.2D, 0.5D, 1.0D, 1.0D);
            }
        }

        // ---- 床のチェス盤(見た目だけの偽ブロック) ----

        private void showBoard() {
            for (Player p : world.getPlayers()) {
                if (p.getLocation().distanceSquared(origin) <= 50.0D * 50.0D) {
                    viewers.add(p);
                }
            }
            // 0.5刻みで並べて、向きが斜めでも隙間を作らない。2ブロック四方で1マス。
            Set<Long> seen = new HashSet<Long>();
            for (double i = -8.0D; i < 8.0D; i += 0.5D) {
                for (double j = 0.5D; j < 13.0D; j += 0.5D) {
                    Location l = origin.clone()
                            .add(right.clone().multiply(i))
                            .add(forward.clone().multiply(j));
                    int x = l.getBlockX();
                    int z = l.getBlockZ();
                    long key = (((long) x) << 32) ^ (z & 0xffffffffL);
                    if (!seen.add(key)) {
                        continue;
                    }
                    int tile = (int) (Math.floor(i / 2.0D) + Math.floor(j / 2.0D));
                    boolean blueTile = (tile & 1) == 0;
                    if (!world.getBlockAt(x, floorY, z).getType().isSolid()) {
                        continue;
                    }
                    boardCells.add(new int[] {x, z, blueTile ? BLUE : WHITE});
                }
            }
            for (int[] c : boardCells) {
                for (Player p : viewers) {
                    p.sendBlockChange(new Location(world, c[0], floorY, c[1]),
                            Material.WOOL, (byte) c[2]);
                }
            }
        }

        private void hideBoard() {
            for (int[] c : boardCells) {
                Block b = world.getBlockAt(c[0], floorY, c[1]);
                for (Player p : viewers) {
                    if (p.isOnline()) {
                        p.sendBlockChange(b.getLocation(), b.getType(), b.getData());
                    }
                }
            }
            boardCells.clear();
        }
    }
}

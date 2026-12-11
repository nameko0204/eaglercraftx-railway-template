package dev.wing;

import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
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
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * 幻星の連弾: 「幻星の欠片」(ネザースター)を右クリックすると、
 * 真上から青い星が10発出現し、近くのプレイヤーを弧を描きながら追尾してダメージを与える。
 * 対象はプレイヤーのみ(自分は除く)。
 */
public class StarBarrage implements Listener, CommandExecutor {

    // ---- 調整用の数字 ----
    private static final int STAR_COUNT = 10;          // 星の数
    private static final long SPAWN_INTERVAL = 2L;     // 次の星が出るまでのtick数
    private static final long COOLDOWN_MS = 8000L;     // 技の再使用までの時間
    private static final double RANGE = 30.0D;         // 狙える距離
    private static final double DAMAGE = 2.0D;         // 1発のダメージ(2.0 = ハート1個)
    private static final double HIT_RADIUS = 1.5D;     // 当たり判定の半径
    private static final int MAX_AGE = 200;            // 星の寿命(tick。200 = 10秒)
    private static final int LAUNCH_TICKS = 8;         // 上に昇って散る時間(追尾前)
    private static final double TURN_START = 0.03D;    // 追尾の曲がりやすさ(初期。弱体化済み)
    private static final double TURN_MAX = 0.06D;      // 追尾の曲がりやすさ(最大。小さいほど避けやすい)
    private static final double SPEED_MAX = 0.22D;     // 星の最高速度(ブロック/tick)。走り(約0.28)より遅い=走れば逃げ切れる
    private static final double SPEED_START = 0.12D;   // 星の初速(ブロック/tick)
    private static final double EXPLOSION_RADIUS = 3.0D;    // 着弾の爆発(青い球殻と円)の大きさ
    private static final double LAUNCH_BURST_RADIUS = 1.2D; // 発射時の青い弾けの大きさ
    private static final int SHELL_POINTS = 12;             // 球殻の粒の数(重いときは減らす)
    private static final int RING_POINTS = 12;              // 円の粒の数(重いときは減らす)
    private static final boolean TARGET_MOBS = true;   // モブも狙う(1人テスト用。本番でプレイヤーだけにするなら false)

    private static final String ITEM_NAME =
            ChatColor.BLUE + "" + ChatColor.BOLD + "幻星の欠片";

    private final JavaPlugin plugin;
    private final Map<UUID, Long> cooldown = new HashMap<UUID, Long>();
    private final Random random = new Random();

    public StarBarrage(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private ItemStack createItem() {
        ItemStack item = new ItemStack(Material.NETHER_STAR, 1);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ITEM_NAME);
        meta.setLore(Arrays.asList(
                ChatColor.GRAY + "右クリックで、頭上から青い星が降る",
                ChatColor.GRAY + "星は、近くの相手を追いかける"));
        item.setItemMeta(meta);
        return item;
    }

    private boolean isItem(ItemStack item) {
        if (item == null || item.getType() != Material.NETHER_STAR || !item.hasItemMeta()) {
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
        if (!p.hasPermission("star.give")) {
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return true;
        }
        p.getInventory().addItem(createItem());
        p.sendMessage(ChatColor.BLUE + "幻星の欠片を受け取りました。");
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
        launch(player);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cooldown.remove(event.getPlayer().getUniqueId());
    }

    private void launch(final Player owner) {
        new BukkitRunnable() {
            private int spawned = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || owner.isDead() || spawned >= STAR_COUNT) {
                    cancel();
                    return;
                }
                spawnStar(owner);
                spawned++;
            }
        }.runTaskTimer(plugin, 0L, SPAWN_INTERVAL);
    }

    private void spawnStar(Player owner) {
        Location start = owner.getLocation().add(
                (random.nextDouble() - 0.5D) * 1.2D, 2.6D, (random.nextDouble() - 0.5D) * 1.2D);
        Vector initial = new Vector(
                (random.nextDouble() - 0.5D) * 0.8D,
                0.5D + random.nextDouble() * 0.3D,
                (random.nextDouble() - 0.5D) * 0.8D);
        owner.getWorld().playSound(start, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.6f);
        // 発射: 丸い青い弾けるエフェクトの中から星が出る
        new Burst(start, new Vector(0, 1, 0), LAUNCH_BURST_RADIUS, 2).runTaskTimer(plugin, 0L, 1L);
        new Star(owner, start, initial.normalize()).runTaskTimer(plugin, 0L, 1L);
    }

    private LivingEntity findTarget(Player owner, Location from) {
        LivingEntity best = null;
        double bestDist = RANGE * RANGE;
        World world = from.getWorld();
        for (LivingEntity e : world.getLivingEntities()) {
            if (!isValidTarget(owner, e)) {
                continue;
            }
            double d = e.getLocation().distanceSquared(from);
            if (d <= bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    /**
     * 狙える相手。プレイヤーに加えて、TARGET_MOBS が true ならモブも対象
     * (1人でのテスト用: /summon zombie ~ ~ ~8 {NoAI:1b} など)。
     */
    private boolean isValidTarget(Player owner, LivingEntity e) {
        if (e == null || e.isDead() || !e.isValid() || e.equals(owner)) {
            return false;
        }
        if (e instanceof Player) {
            return ((Player) e).getGameMode() != GameMode.SPECTATOR;
        }
        return TARGET_MOBS;
    }

    private Location center(LivingEntity e) {
        return e.getLocation().add(0, e.getHeight() / 2.0D, 0);
    }

    /** 単位球面上の均等な点(フィボナッチ球)。 */
    private static Vector sphere(int i, int n) {
        double y = 1.0D - 2.0D * (i + 0.5D) / n;
        double r = Math.sqrt(Math.max(0.0D, 1.0D - y * y));
        double phi = i * 2.399963229728653D;
        return new Vector(Math.cos(phi) * r, y, Math.sin(phi) * r);
    }

    private static void blue(World w, Location l) {
        w.spawnParticle(Particle.REDSTONE, l, 0, 0.2D, 0.5D, 1.0D, 1.0D);
    }

    /**
     * 着弾の爆発。中心は白い核と、外へ飛ぶ白い火花・煙。
     * そのまわりに、同じ大きさまで広がる青い球殻と青い円(Burst)を重ねる。
     * クリーパーなどの標準の爆発粒子は使わない。
     */
    private void explode(Location c, Vector dir) {
        World w = c.getWorld();
        for (int i = 0; i < 6; i++) {
            Location l = c.clone().add(
                    (random.nextDouble() - 0.5D) * 0.7D,
                    (random.nextDouble() - 0.5D) * 0.7D,
                    (random.nextDouble() - 0.5D) * 0.7D);
            w.spawnParticle(Particle.REDSTONE, l, 0, 1.0D, 1.0D, 1.0D, 1.0D);
        }
        for (int i = 0; i < 16; i++) {
            Vector u = sphere(i, 16);
            w.spawnParticle(Particle.FIREWORKS_SPARK, c, 0, u.getX(), u.getY(), u.getZ(), 0.35D);
        }
        for (int i = 0; i < 8; i++) {
            Vector u = sphere(i, 8);
            w.spawnParticle(Particle.CLOUD, c, 0, u.getX(), u.getY(), u.getZ(), 0.25D);
        }
        new Burst(c, dir, EXPLOSION_RADIUS, 3).runTaskTimer(plugin, 0L, 1L);
        w.playSound(c, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1.5f, 1.2f);
        w.playSound(c, Sound.ENTITY_FIREWORK_TWINKLE, 1.5f, 1.0f);
    }

    /** 青い球殻と青い円が、中心から広がって弾ける演出。 */
    private class Burst extends BukkitRunnable {
        private final Location c;
        private final Vector u;
        private final Vector v;
        private final double maxR;
        private final int steps;
        private int step = 0;

        Burst(Location center, Vector normal, double maxR, int steps) {
            this.c = center.clone();
            this.maxR = maxR;
            this.steps = steps;
            Vector n = normal.clone();
            if (n.lengthSquared() < 1.0E-6D) {
                n = new Vector(0, 1, 0);
            }
            n.normalize();
            Vector ref = Math.abs(n.getY()) > 0.9D ? new Vector(1, 0, 0) : new Vector(0, 1, 0);
            this.u = n.clone().crossProduct(ref).normalize();
            this.v = n.clone().crossProduct(this.u).normalize();
        }

        @Override
        public void run() {
            step++;
            double f = (double) step / steps;
            double r = maxR * (1.0D - (1.0D - f) * (1.0D - f)); // 最初に勢いよく広がり、だんだん遅く
            World w = c.getWorld();

            for (int i = 0; i < SHELL_POINTS; i++) {
                Vector s = sphere(i, SHELL_POINTS);
                blue(w, c.clone().add(s.getX() * r, s.getY() * r, s.getZ() * r));
            }
            for (int i = 0; i < RING_POINTS; i++) {
                double t = i * 2.0D * Math.PI / RING_POINTS;
                double cx = Math.cos(t) * r;
                double sx = Math.sin(t) * r;
                // 進行方向に垂直な円
                blue(w, c.clone().add(
                        u.getX() * cx + v.getX() * sx,
                        u.getY() * cx + v.getY() * sx,
                        u.getZ() * cx + v.getZ() * sx));
                // 水平な円
                blue(w, c.clone().add(cx, 0, sx));
            }
            if (step >= steps) {
                cancel();
            }
        }
    }

    /** 星1発ぶんの動き。 */
    private class Star extends BukkitRunnable {
        private final Player owner;
        private final Location pos;
        private Vector dir;
        private LivingEntity target;
        private int age = 0;

        Star(Player owner, Location start, Vector dir) {
            this.owner = owner;
            this.pos = start.clone();
            this.dir = dir;
        }

        @Override
        public void run() {
            age++;
            if (age > MAX_AGE) {
                cancel();
                return;
            }

            if (age <= LAUNCH_TICKS) {
                // 追尾の前: 頭上へ昇って散る
                pos.add(dir.clone().multiply(0.35D));
                draw();
                return;
            }

            if (target == null || !isValidTarget(owner, target)
                    || !target.getWorld().equals(pos.getWorld())) {
                target = findTarget(owner, pos);
                if (target == null) {
                    fizzle();
                    cancel();
                    return;
                }
            }

            Vector aim = center(target).toVector().subtract(pos.toVector());
            if (aim.lengthSquared() < 1.0E-6D) {
                hit();
                cancel();
                return;
            }
            aim.normalize();

            double turn = Math.min(TURN_MAX, TURN_START + (age - LAUNCH_TICKS) * 0.0005D);
            Vector next = dir.clone().multiply(1.0D - turn).add(aim.multiply(turn));
            if (next.lengthSquared() < 1.0E-6D) {
                next = aim;
            }
            dir = next.normalize();

            double speed = Math.min(SPEED_MAX, SPEED_START + (age - LAUNCH_TICKS) * 0.01D);
            pos.add(dir.clone().multiply(speed));
            draw();

            if (pos.distance(center(target)) <= HIT_RADIUS) {
                hit();
                cancel();
            }
        }

        private void draw() {
            World w = pos.getWorld();
            // 青い星(青の粒 + 白い火花)
            for (int i = 0; i < 1; i++) {
                Location l = pos.clone().add(
                        (random.nextDouble() - 0.5D) * 0.25D,
                        (random.nextDouble() - 0.5D) * 0.25D,
                        (random.nextDouble() - 0.5D) * 0.25D);
                w.spawnParticle(Particle.REDSTONE, l, 0, 0.2D, 0.5D, 1.0D, 1.0D);
            }
            w.spawnParticle(Particle.FIREWORKS_SPARK, pos, 1, 0, 0, 0, 0);
        }

        private void hit() {
            target.damage(DAMAGE, owner);
            explode(center(target), dir);
        }

        private void fizzle() {
            pos.getWorld().spawnParticle(Particle.FIREWORKS_SPARK, pos, 6, 0.2D, 0.2D, 0.2D, 0.02D);
        }
    }
}

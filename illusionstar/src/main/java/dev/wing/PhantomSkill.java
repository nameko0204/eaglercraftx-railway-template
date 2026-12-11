package dev.wing;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * 幻影の刻印。シフト(しゃがみ)でモードを切り替える。
 * モード1「星とレーザー」: 星を5発 → 当たるたび鈍足レベル+1 → 数秒チャージ → レーザーを5秒
 * モード2「地雷」: 見えにくい地雷を置く。踏むと爆発し、踏んだ人は攻撃力ダウン。
 *                  置いた人には、踏まれた人の位置が光って見える。
 */
public class PhantomSkill implements CommandExecutor, Listener {

    // ---- 星(モード1) ----
    private static final int STAR_COUNT = 5;
    private static final long STAR_INTERVAL = 4L;
    private static final double STAR_DAMAGE = 3.0;          // Starより少し強い(Starは2.0)
    private static final double STAR_RANGE = 30.0;
    private static final double STAR_HIT_RADIUS = 1.5;
    private static final int STAR_MAX_AGE = 70;
    private static final int STAR_LAUNCH_TICKS = 8;
    private static final double STAR_TURN_START = 0.08;     // Starの弱体版(0.03)より曲がる
    private static final double STAR_TURN_MAX = 0.14;
    private static final double STAR_SPEED_START = 0.5; 
    private static final double STAR_SPEED_MAX = 0.9; 
    private static final int SLOW_TICKS = 100;              // 鈍足の時間

    // ---- チャージとレーザー ----
    private static final int CHARGE_WAIT_TICKS = 40;        // 最後の星のあと、チャージを始めるまで
    private static final int CHARGE_TICKS = 60;             // チャージ(3秒)
    private static final int LASER_TICKS = 100;             // レーザー(5秒)
    private static final double LASER_RANGE = 30.0;
    private static final double LASER_DAMAGE = 1.5;         // 10tickごとに受けるダメージ
    private static final int LASER_DAMAGE_INTERVAL = 10;
    private static final double LASER_HIT_RADIUS = 1.8;   // レーザーの太さ(当たり判定)
    private static final double LASER_VISUAL_RADIUS = 0.7; // 見た目の太さ
    private static final long VOLLEY_COOLDOWN_MS = 15000L;

    // ---- 地雷(モード2) ----
    private static final int MINE_MAX = 3;                  // 1人が同時に置ける数
    private static final long MINE_COOLDOWN_MS = 3000L;
    private static final long MINE_LIFE_MS = 5 * 60 * 1000L;
    private static final double MINE_TRIGGER_RADIUS = 0.9;
    private static final double MINE_DAMAGE = 6.0;
    private static final int WEAK_TICKS = 20 * 8;           // 攻撃力ダウンの時間
    private static final int WEAK_LEVEL = 2;                // 弱体化レベル(amplifier)
    private static final int REVEAL_TICKS = 20 * 8;         // 踏んだ人が光って見える時間

    private static final boolean TARGET_MOBS = true;        // モブも狙う(テスト用)

    private static final String ITEM_NAME = ChatColor.AQUA + "" + ChatColor.BOLD + "幻影の刻印";

    private final JavaPlugin plugin;
    private final Random random = new Random();
    private final Map<UUID, Integer> mode = new HashMap<UUID, Integer>();
    private final Map<UUID, Long> cooldown = new HashMap<UUID, Long>();
    private final Set<UUID> busy = new HashSet<UUID>();
    private final List<Mine> mines = new ArrayList<Mine>();

    public PhantomSkill(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // 地雷の見張り(2tickごと)
        new BukkitRunnable() {
            @Override
            public void run() {
                tickMines();
            }
        }.runTaskTimer(plugin, 2L, 2L);
    }

    public void cleanup() {
        mines.clear();
    }

    // ---- /phantom ----
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        Player p = (Player) sender;
        ItemStack it = new ItemStack(Material.PRISMARINE_SHARD);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(ITEM_NAME);
        m.setLore(Arrays.asList(ChatColor.GRAY + "シフトでモード切り替え", ChatColor.GRAY + "右クリックで発動"));
        m.addEnchant(Enchantment.DURABILITY, 1, true);
        m.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        it.setItemMeta(m);
        p.getInventory().addItem(it);
        p.sendMessage(ChatColor.AQUA + "幻影の刻印を受け取りました。シフトでモード切り替え、右クリックで発動。");
        return true;
    }

    private boolean isItem(ItemStack it) {
        return it != null && it.getType() == Material.PRISMARINE_SHARD && it.hasItemMeta()
                && ITEM_NAME.equals(it.getItemMeta().getDisplayName());
    }

    private int modeOf(Player p) {
        Integer m = mode.get(p.getUniqueId());
        return m == null ? 0 : m;
    }

    private String modeName(int m) {
        return m == 0 ? "星とレーザー" : "地雷";
    }

    // ---- シフトで切り替え ----
    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        Player p = e.getPlayer();
        if (!e.isSneaking() || !isItem(p.getInventory().getItemInMainHand())) {
            return;
        }
        int next = 1 - modeOf(p);
        mode.put(p.getUniqueId(), next);
        p.sendMessage(ChatColor.AQUA + "モード: " + ChatColor.WHITE + modeName(next));
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_PLING, 1f, next == 0 ? 1.4f : 0.8f);
    }

    // ---- 右クリックで発動 ----
    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        switch (e.getAction()) {
            case RIGHT_CLICK_AIR:
            case RIGHT_CLICK_BLOCK:
                break;
            default:
                return;
        }
        Player p = e.getPlayer();
        if (!isItem(p.getInventory().getItemInMainHand())) {
            return;
        }
        e.setCancelled(true);
        if (busy.contains(p.getUniqueId())) {
            return;
        }
        long now = System.currentTimeMillis();
        Long until = cooldown.get(p.getUniqueId());
        if (until != null && until > now) {
            p.sendMessage(ChatColor.GRAY + "あと " + ((until - now) / 1000 + 1) + " 秒で使えます");
            return;
        }
        if (modeOf(p) == 0) {
            cooldown.put(p.getUniqueId(), now + VOLLEY_COOLDOWN_MS);
            startVolley(p);
        } else {
            placeMine(p, now);
        }
    }

    // =====================================================
    // モード1: 星 → チャージ → レーザー
    // =====================================================
    private void startVolley(final Player owner) {
        busy.add(owner.getUniqueId());
        final Map<UUID, Integer> hits = new HashMap<UUID, Integer>();
        owner.getWorld().playSound(owner.getLocation(), Sound.ENTITY_FIREWORK_LAUNCH, 1f, 1.2f);

        new BukkitRunnable() {
            int tick = 0;
            int spawned = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || owner.isDead()) {
                    busy.remove(owner.getUniqueId());
                    cancel();
                    return;
                }
                if (spawned < STAR_COUNT) {
                    if (tick % STAR_INTERVAL == 0) {
                        Location start = owner.getEyeLocation().add(
                                (random.nextDouble() - 0.5) * 1.2, 1.0, (random.nextDouble() - 0.5) * 1.2);
                        new Star(owner, start, hits, spawned == 0).runTaskTimer(plugin, 0L, 1L);
                        owner.getWorld().playSound(start, Sound.ENTITY_FIREWORK_TWINKLE, 0.6f, 1.5f);
                        spawned++;
                    }
                } else if (tick >= STAR_COUNT * STAR_INTERVAL + CHARGE_WAIT_TICKS) {
                    cancel();
                    startCharge(owner);
                    return;
                }
                tick++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void startCharge(final Player owner) {
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || owner.isDead()) {
                    busy.remove(owner.getUniqueId());
                    cancel();
                    return;
                }
                if (t >= CHARGE_TICKS) {
                    cancel();
                    startLaser(owner);
                    return;
                }
                // 前方の1点に光が集まる
                Location muzzle = owner.getEyeLocation().add(owner.getEyeLocation().getDirection().multiply(1.5));
                double r = 1.6 * (1.0 - t / (double) CHARGE_TICKS) + 0.1;
                World w = owner.getWorld();
                if (t % 2 == 0) {
                    for (int i = 0; i < 3; i++) {
                        double a = random.nextDouble() * Math.PI * 2;
                        double b = (random.nextDouble() - 0.5) * Math.PI;
                        Location l = muzzle.clone().add(
                                Math.cos(a) * Math.cos(b) * r, Math.sin(b) * r, Math.sin(a) * Math.cos(b) * r);
                        w.spawnParticle(Particle.REDSTONE, l, 0, 0.0, 0.8, 1.0, 1.0);
                    }
                }
                if (t % 10 == 0) {
                    w.playSound(muzzle, Sound.BLOCK_NOTE_PLING, 0.7f, 0.6f + t / (float) CHARGE_TICKS * 1.4f);
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void startLaser(final Player owner) {
        owner.getWorld().playSound(owner.getLocation(), Sound.ENTITY_ENDERDRAGON_GROWL, 0.8f, 1.6f);
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || owner.isDead() || t >= LASER_TICKS) {
                    busy.remove(owner.getUniqueId());
                    cancel();
                    return;
                }
                Location eye = owner.getEyeLocation();
                Vector dir = eye.getDirection().normalize();
                World w = owner.getWorld();
                boolean drawTick = t % 2 == 0;
                boolean damageTick = t % LASER_DAMAGE_INTERVAL == 0;
                Set<Entity> damaged = new HashSet<Entity>();

                Vector side = dir.clone().crossProduct(new Vector(0, 1, 0));
                if (side.lengthSquared() < 1.0E-6) {
                    side = new Vector(1, 0, 0);
                }
                side.normalize();
                Vector up = side.clone().crossProduct(dir).normalize();
                Location p = eye.clone().add(0, -0.3, 0);
                for (double d = 1.0; d <= LASER_RANGE; d += 1.0) {
                    p = eye.clone().add(0, -0.3, 0).add(dir.clone().multiply(d));
                    if (p.getBlock().getType().isSolid()) {
                        break;
                    }
                    if (drawTick && ((int) d) % 2 == 0) {
                        w.spawnParticle(Particle.REDSTONE, p, 0, 0.0, 0.8, 1.0, 1.0);
                        for (int k = 0; k < 4; k++) {
                            double a = k * Math.PI / 2 + t * 0.3;
                            Location q = p.clone()
                                    .add(side.clone().multiply(Math.cos(a) * LASER_VISUAL_RADIUS))
                                    .add(up.clone().multiply(Math.sin(a) * LASER_VISUAL_RADIUS));
                            w.spawnParticle(Particle.REDSTONE, q, 0, 0.3, 0.9, 1.0, 1.0);
                        }
                    }
                    if (damageTick) {
                        for (Entity en : w.getNearbyEntities(p, LASER_HIT_RADIUS, LASER_HIT_RADIUS, LASER_HIT_RADIUS)) {
                            if (isValid(owner, en) && damaged.add(en)) {
                                ((LivingEntity) en).damage(LASER_DAMAGE, owner);
                            }
                        }
                    }
                }
                if (drawTick) {
                    w.spawnParticle(Particle.FIREWORKS_SPARK, p, 2, 0.1, 0.1, 0.1, 0.02);
                }
                if (t % 20 == 0) {
                    w.playSound(owner.getLocation(), Sound.BLOCK_NOTE_BASS, 0.6f, 2f);
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private boolean isValid(Player owner, Entity e) {
        if (e.equals(owner) || e.isDead() || !(e instanceof LivingEntity) || e instanceof ArmorStand) {
            return false;
        }
        if (e instanceof Player) {
            return ((Player) e).getGameMode() != GameMode.SPECTATOR;
        }
        return TARGET_MOBS;
    }

    private LivingEntity findTarget(Player owner, Location from) {
        LivingEntity best = null;
        double bestD = STAR_RANGE * STAR_RANGE;
        for (Entity e : from.getWorld().getNearbyEntities(from, STAR_RANGE, STAR_RANGE, STAR_RANGE)) {
            if (!isValid(owner, e)) {
                continue;
            }
            double d = e.getLocation().distanceSquared(from);
            if (d < bestD) {
                bestD = d;
                best = (LivingEntity) e;
            }
        }
        return best;
    }

    private Location center(LivingEntity e) {
        return e.getLocation().add(0, e.getHeight() / 2.0, 0);
    }

    /** 追いかける星。当たるごとに、その相手の鈍足レベルが1ずつ上がる。 */
    private class Star extends BukkitRunnable {
        private final Player owner;
        private final Location pos;
        private final Map<UUID, Integer> hits;
        private Vector dir;
        private LivingEntity target;
        private int age = 0;
        private final boolean first;       // 最初の1発は当たりやすい
        private final int launchTicks;

        Star(Player owner, Location start, Map<UUID, Integer> hits, boolean first) {
            this.first = first;
            this.launchTicks = first ? 3 : STAR_LAUNCH_TICKS;
            this.owner = owner;
            this.pos = start;
            this.hits = hits;
            this.dir = new Vector((random.nextDouble() - 0.5) * 0.6, 1.0, (random.nextDouble() - 0.5) * 0.6).normalize();
        }

        @Override
        public void run() {
            age++;
            if (age > STAR_MAX_AGE || !owner.isOnline()) {
                cancel();
                return;
            }
            World w = pos.getWorld();
            if (age <= launchTicks) {
                pos.add(dir.clone().multiply(0.35));
                draw(w);
                return;
            }
            if (target == null || !isValid(owner, target) || !target.getWorld().equals(w)) {
                target = findTarget(owner, pos);
                if (target == null) {
                    cancel();
                    return;
                }
            }
            Vector aim = center(target).toVector().subtract(pos.toVector());
            if (aim.lengthSquared() < 1.0E-6) {
                hit();
                cancel();
                return;
            }
            aim.normalize();
            double turn = Math.min(STAR_TURN_MAX, STAR_TURN_START + (age - launchTicks) * 0.002);
            if (first) {
                turn = Math.min(0.5, turn * 3.5);   // 最初の球は強く追う
            }
            Vector next = dir.clone().multiply(1.0 - turn).add(aim.multiply(turn));
            if (next.lengthSquared() < 1.0E-6) {
                next = aim;
            }
            dir = next.normalize();
            double speed = Math.min(STAR_SPEED_MAX, STAR_SPEED_START + (age - launchTicks) * 0.01);
            pos.add(dir.clone().multiply(speed));
            draw(w);
            if (pos.distance(center(target)) <= (first ? 3.2 : STAR_HIT_RADIUS)) {
                hit();
                cancel();
            }
        }

        private void draw(World w) {
            w.spawnParticle(Particle.REDSTONE, pos, 0, 0.2, 0.5, 1.0, 1.0);
            w.spawnParticle(Particle.FIREWORKS_SPARK, pos, 1, 0, 0, 0, 0);
        }

        private void hit() {
            target.damage(STAR_DAMAGE, owner);
            Location c = center(target);
            World w = c.getWorld();
            w.spawnParticle(Particle.FIREWORKS_SPARK, c, 12, 0.4, 0.4, 0.4, 0.08);
            w.spawnParticle(Particle.CLOUD, c, 6, 0.3, 0.3, 0.3, 0.02);
            w.playSound(c, Sound.ENTITY_FIREWORK_BLAST, 1f, 1.3f);
            UUID id = target.getUniqueId();
            Integer n = hits.get(id);
            int count = (n == null ? 0 : n) + 1;
            hits.put(id, count);
            // 1発目=鈍足I(amplifier 0)、2発目=II ...
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOW, SLOW_TICKS, count - 1, false, true), true);
        }
    }

    // =====================================================
    // モード2: 地雷
    // =====================================================
    private static class Mine {
        final UUID owner;
        final Location loc;
        final long expire;

        Mine(UUID owner, Location loc, long expire) {
            this.owner = owner;
            this.loc = loc;
            this.expire = expire;
        }
    }

    private void placeMine(Player p, long now) {
        int mine = 0;
        for (Mine m : mines) {
            if (m.owner.equals(p.getUniqueId())) {
                mine++;
            }
        }
        if (mine >= MINE_MAX) {
            p.sendMessage(ChatColor.GRAY + "地雷は同時に " + MINE_MAX + " 個までです");
            return;
        }
        Block b = p.getLocation().getBlock();
        Location l = new Location(b.getWorld(), b.getX() + 0.5, p.getLocation().getY(), b.getZ() + 0.5);
        mines.add(new Mine(p.getUniqueId(), l, now + MINE_LIFE_MS));
        cooldown.put(p.getUniqueId(), now + MINE_COOLDOWN_MS);
        p.sendMessage(ChatColor.AQUA + "地雷を設置 (" + (mine + 1) + "/" + MINE_MAX + ")");
        p.playSound(p.getLocation(), Sound.BLOCK_STONE_PRESSUREPLATE_CLICK_ON, 0.6f, 0.8f);
    }

    private int mineTick = 0;

    private void tickMines() {
        mineTick++;
        long now = System.currentTimeMillis();
        Iterator<Mine> it = mines.iterator();
        while (it.hasNext()) {
            Mine m = it.next();
            if (now > m.expire) {
                it.remove();
                continue;
            }
            World w = m.loc.getWorld();
            // 見えにくい目印: 置いた人にだけ薄く、他の人にはごくまれに小さく
            if (mineTick % 10 == 0) {
                Player own = plugin.getServer().getPlayer(m.owner);
                if (own != null && own.getWorld().equals(w)) {
                    own.spawnParticle(Particle.REDSTONE, m.loc.clone().add(0, 0.1, 0), 0, 0.0, 0.8, 1.0, 1.0);
                }
            }
            if (mineTick % 40 == 0 && random.nextInt(3) == 0) {
                w.spawnParticle(Particle.SUSPENDED_DEPTH, m.loc.clone().add(0, 0.05, 0), 1, 0.2, 0, 0.2, 0);
            }
            // 踏んだか
            for (Player v : w.getPlayers()) {
                if (v.getUniqueId().equals(m.owner) || v.getGameMode() == GameMode.SPECTATOR || v.isDead()) {
                    continue;
                }
                Location vl = v.getLocation();
                double dx = vl.getX() - m.loc.getX();
                double dz = vl.getZ() - m.loc.getZ();
                double dy = vl.getY() - m.loc.getY();
                if (dx * dx + dz * dz <= MINE_TRIGGER_RADIUS * MINE_TRIGGER_RADIUS && dy > -1.0 && dy < 1.2) {
                    it.remove();
                    explodeMine(m, v);
                    break;
                }
            }
        }
    }

    private void explodeMine(Mine m, final Player victim) {
        Location c = m.loc.clone().add(0, 0.3, 0);
        World w = c.getWorld();
        w.spawnParticle(Particle.EXPLOSION_LARGE, c, 1, 0, 0, 0, 0);
        w.spawnParticle(Particle.REDSTONE, c, 0, 0.0, 0.8, 1.0, 1.0);
        w.playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1f);

        final Player owner = plugin.getServer().getPlayer(m.owner);
        // ブロックは壊さない(ダメージだけ)
        if (owner != null) {
            victim.damage(MINE_DAMAGE, owner);
        } else {
            victim.damage(MINE_DAMAGE);
        }
        victim.setVelocity(new Vector(0, 0.6, 0));
        victim.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, WEAK_TICKS, WEAK_LEVEL, false, true), true);
        victim.sendMessage(ChatColor.RED + "地雷を踏んだ！攻撃力ダウン");

        if (owner == null) {
            return;
        }
        owner.sendMessage(ChatColor.AQUA + victim.getName() + " が地雷を踏んだ！");
        owner.playSound(owner.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 0.8f);

        // 置いた人にだけ、踏んだ人の位置が光って見える(縦の光の柱)
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (t >= REVEAL_TICKS || !owner.isOnline() || !victim.isOnline()) {
                    cancel();
                    return;
                }
                if (victim.getWorld().equals(owner.getWorld()) && t % 2 == 0) {
                    Location l = victim.getLocation();
                    for (double y = 0; y <= 2.5; y += 0.5) {
                        owner.spawnParticle(Particle.REDSTONE, l.clone().add(0, y, 0), 0, 1.0, 1.0, 0.2, 1.0);
                    }
                    owner.spawnParticle(Particle.FIREWORKS_SPARK, l.clone().add(0, 1.0, 0), 1, 0.2, 0.5, 0.2, 0.01);
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }
}

package dev.wing;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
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
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * ロータス(管理者専用の武器)。全体に青・水色の神秘的な演出。
 *
 * パッシブ: ダメージ25%カット / 花びら6枚を1秒ごとに自動で敵へ(1枚ハート0.5)、6枚で1セット→8秒クールダウン
 * 右クリック: 20秒、花びらが周りを回り、ダメージ70%軽減。吸収したダメージでゲージが溜まる。
 *            満タンだと、致命傷を受けたときに復活(全体メッセージ+演出)。
 * 復活後の右クリック: 花びらのコンボ → 大剣の一撃(ハート9+デバフ) → 安全な場所へテレポート。
 */
public class LotusSkill implements CommandExecutor, Listener {

    // ---- 調整用 ----
    private static final String PERM = "lotus.admin";
    private static final double PASSIVE_MULT = 0.75;            // パッシブ(25%カット)
    private static final double BLOOM_MULT = 0.30;              // 開花中(70%軽減)
    private static final long BLOOM_MS = 20000L;
    private static final long BLOOM_COOLDOWN_MS = 30000L;
    private static final double GAUGE_MAX = 40.0;               // 吸収したダメージがこの量で満タン(20=ハート10個分)
    private static final long AWAKE_MS = 60000L;                // 復活後、技を使える時間

    private static final int PETAL_SET = 6;
    private static final long PETAL_SET_COOLDOWN_MS = 8000L;
    private static final double PETAL_DAMAGE = 1.0;             // ハート0.5
    private static final double PETAL_RANGE = 25.0;
    private static final double PETAL_HIT_RADIUS = 2.2;         // 大きめ
    private static final double PETAL_TURN = 0.55;              // 強く追尾
    private static final double PETAL_SPEED = 1.1;

    private static final double COMBO_REACH = 8.0;
    private static final double SLASH_DAMAGE = 1.0;
    private static final double FINISH_DAMAGE = 18.0;           // ハート9
    private static final int DEBUFF_TICKS = 20 * 10;
    private static final boolean TARGET_ALL_MOBS = false;       // false: プレイヤーと敵モブのみ

    private static final String ITEM_NAME = ChatColor.AQUA + "" + ChatColor.BOLD + "ロータス";

    private static class State {
        long bloomUntil;
        long cooldownUntil;
        double absorbed;
        boolean ready;
        long awakeUntil;
        boolean combo;
        int petalsLeft;
        long petalCdUntil;
    }

    private final JavaPlugin plugin;
    private final Random random = new Random();
    private final Map<UUID, State> states = new HashMap<UUID, State>();
    private int tick = 0;

    public LotusSkill(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private State st(Player p) {
        State s = states.get(p.getUniqueId());
        if (s == null) {
            s = new State();
            states.put(p.getUniqueId(), s);
        }
        return s;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        new BukkitRunnable() {
            @Override
            public void run() {
                tick++;
                for (Player p : plugin.getServer().getOnlinePlayers()) {
                    if (p.isDead() || !hasLotus(p)) {
                        continue;
                    }
                    State s = st(p);
                    long now = System.currentTimeMillis();
                    if (s.combo) {
                        continue;
                    }
                    boolean bloom = s.bloomUntil > now;
                    boolean awake = s.awakeUntil > now;
                    if (bloom || awake) {
                        drawOrbit(p, awake);
                    }
                    if (s.bloomUntil != 0 && !bloom) {
                        s.bloomUntil = 0;
                        p.sendMessage(ChatColor.AQUA + "ロータスの花が閉じた。");
                    }
                    if (s.awakeUntil != 0 && !awake) {
                        s.awakeUntil = 0;
                        p.sendMessage(ChatColor.AQUA + "覚醒の力が消えた。");
                    }
                    if (bloom && tick % 5 == 0) {
                        gaugeBar(p, s);
                    }
                    if (tick % 10 == 0) {
                        autoPetals(p, s, now);
                    }
                }
            }
        }.runTaskTimer(plugin, 2L, 2L);
    }

    // ---- /lotus ----
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission(PERM)) {
            p.sendMessage(ChatColor.RED + "管理者専用です。");
            return true;
        }
        ItemStack it = new ItemStack(Material.PRISMARINE_CRYSTALS);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(ITEM_NAME);
        m.setLore(Arrays.asList(
                ChatColor.AQUA + "管理者専用",
                ChatColor.GRAY + "持っていると: ダメージ25%カット / 花びらが自動で飛ぶ",
                ChatColor.GRAY + "右クリック: 開花(20秒・ダメージ70%軽減)",
                ChatColor.GRAY + "ゲージ満タンで致命傷から復活"));
        m.addEnchant(Enchantment.DURABILITY, 1, true);
        m.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        it.setItemMeta(m);
        p.getInventory().addItem(it);
        p.sendMessage(ChatColor.AQUA + "ロータスを受け取りました。");
        return true;
    }

    private boolean isItem(ItemStack it) {
        return it != null && it.getType() == Material.PRISMARINE_CRYSTALS && it.hasItemMeta()
                && ITEM_NAME.equals(it.getItemMeta().getDisplayName());
    }

    /** 管理者権限があり、インベントリにロータスを持っている。 */
    private boolean hasLotus(Player p) {
        if (!p.hasPermission(PERM)) {
            return false;
        }
        for (ItemStack it : p.getInventory().getContents()) {
            if (isItem(it)) {
                return true;
            }
        }
        return false;
    }

    // =====================================================
    // 右クリック
    // =====================================================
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
        if (!p.hasPermission(PERM)) {
            p.sendMessage(ChatColor.RED + "管理者専用です。");
            return;
        }
        State s = st(p);
        long now = System.currentTimeMillis();
        if (s.combo) {
            return;
        }
        if (s.awakeUntil > now) {
            startCombo(p, s);
            return;
        }
        if (s.bloomUntil > now) {
            return;
        }
        if (s.cooldownUntil > now) {
            p.sendMessage(ChatColor.GRAY + "あと " + ((s.cooldownUntil - now) / 1000 + 1) + " 秒で使えます");
            return;
        }
        s.bloomUntil = now + BLOOM_MS;
        s.cooldownUntil = now + BLOOM_COOLDOWN_MS;
        s.absorbed = s.ready ? GAUGE_MAX : 0;
        World w = p.getWorld();
        w.playSound(p.getLocation(), Sound.BLOCK_NOTE_CHIME, 1f, 1.6f);
        w.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.8f);
        bloomBurst(p.getLocation());
        p.sendMessage(ChatColor.AQUA + "ロータス、開花。");
    }

    private void bloomBurst(Location c) {
        World w = c.getWorld();
        for (int ring = 0; ring < 3; ring++) {
            double r = 0.8 + ring * 0.7;
            for (int i = 0; i < 16; i++) {
                double a = i * Math.PI * 2 / 16 + ring * 0.2;
                Location l = c.clone().add(Math.cos(a) * r, 0.15 + ring * 0.25, Math.sin(a) * r);
                if (ring == 1) {
                    light(w, l);
                } else {
                    cyan(w, l);
                }
            }
        }
        w.spawnParticle(Particle.FIREWORKS_SPARK, c.clone().add(0, 1, 0), 16, 0.5, 0.6, 0.5, 0.08);
    }

    // ---- 色つきパーティクル ----
    private void cyan(World w, Location l) {
        w.spawnParticle(Particle.REDSTONE, l, 0, 0.05, 0.8, 1.0, 1.0);
    }

    private void light(World w, Location l) {
        w.spawnParticle(Particle.REDSTONE, l, 0, 0.6, 0.92, 1.0, 1.0);
    }

    private void deep(World w, Location l) {
        w.spawnParticle(Particle.REDSTONE, l, 0, 0.1, 0.3, 1.0, 1.0);
    }

    private void gaugeBar(Player p, State s) {
        int total = 20;
        int on = (int) Math.min(total, Math.round(s.absorbed / GAUGE_MAX * total));
        StringBuilder b = new StringBuilder(ChatColor.AQUA + "ロータス " + ChatColor.DARK_AQUA + "[");
        for (int i = 0; i < total; i++) {
            b.append(i < on ? ChatColor.AQUA : ChatColor.DARK_GRAY).append("|");
        }
        b.append(ChatColor.DARK_AQUA).append("]");
        if (s.ready) {
            b.append(ChatColor.WHITE).append(" READY");
        }
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(b.toString()));
    }

    /** 周りを回る花びら6枚(パーティクル)。 */
    private void drawOrbit(Player p, boolean awake) {
        World w = p.getWorld();
        Location c = p.getLocation();
        double base = tick * 0.16;
        for (int i = 0; i < PETAL_SET; i++) {
            double a = base + i * Math.PI * 2 / PETAL_SET;
            double y = 1.0 + Math.sin(tick * 0.08 + i * 1.3) * 0.45;
            for (int k = 0; k < 3; k++) {
                double aa = a - k * 0.16;
                Location l = c.clone().add(Math.cos(aa) * 1.5, y - k * 0.03, Math.sin(aa) * 1.5);
                if (k == 0) {
                    light(w, l);
                } else if (awake) {
                    deep(w, l);
                } else {
                    cyan(w, l);
                }
            }
        }
    }

    // =====================================================
    // ダメージ処理(25%カット / 70%軽減 / ゲージ / 復活)
    // =====================================================
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player)) {
            return;
        }
        final Player p = (Player) e.getEntity();
        State s = states.get(p.getUniqueId());
        if (s != null && s.combo) {
            e.setCancelled(true);
            return;
        }
        if (!hasLotus(p)) {
            return;
        }
        s = st(p);
        long now = System.currentTimeMillis();
        boolean bloom = s.bloomUntil > now;
        double base = e.getDamage();
        double mult = bloom ? BLOOM_MULT : PASSIVE_MULT;
        e.setDamage(base * mult);

        if (bloom) {
            s.absorbed = Math.min(GAUGE_MAX, s.absorbed + base * (1.0 - mult));
            if (s.absorbed >= GAUGE_MAX && !s.ready) {
                s.ready = true;
                p.sendMessage(ChatColor.AQUA + "ロータスゲージが満タン。致命傷から一度だけ復活できる。");
                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_CHIME, 1f, 2f);
            }
            gaugeBar(p, s);
            Location c = p.getLocation().add(0, 1, 0);
            c.getWorld().spawnParticle(Particle.FIREWORKS_SPARK, c, 4, 0.4, 0.5, 0.4, 0.04);
        }

        if (s.ready && p.getHealth() - e.getFinalDamage() <= 0) {
            e.setCancelled(true);
            revive(p, s);
        }
    }

    // =====================================================
    // 復活
    // =====================================================
    private void revive(final Player p, State s) {
        s.ready = false;
        s.absorbed = 0;
        s.bloomUntil = 0;
        s.awakeUntil = System.currentTimeMillis() + AWAKE_MS;
        p.setHealth(p.getMaxHealth());
        p.setFireTicks(0);
        p.addPotionEffect(new PotionEffect(PotionEffectType.DAMAGE_RESISTANCE, 20 * 4, 4, false, false), true);
        p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 20 * 5, 1, false, false), true);

        // 全体メッセージ
        String name = p.getName();
        String line = ChatColor.DARK_AQUA + "" + ChatColor.STRIKETHROUGH + "                                                ";
        Bukkit.broadcastMessage(line);
        Bukkit.broadcastMessage(ChatColor.AQUA + "" + ChatColor.BOLD + "      ❀  L O T U S  ❀");
        Bukkit.broadcastMessage(ChatColor.WHITE + "   " + name + ChatColor.AQUA + " " + ChatColor.ITALIC
                + "has bloomed anew, reborn from the petals of the Lotus.");
        Bukkit.broadcastMessage(line);
        for (Player all : Bukkit.getOnlinePlayers()) {
            all.sendTitle(ChatColor.AQUA + "" + ChatColor.BOLD + "❀ LOTUS ❀",
                    ChatColor.WHITE + name + ChatColor.AQUA + " blooms again", 10, 60, 25);
            all.playSound(all.getLocation(), Sound.BLOCK_NOTE_CHIME, 1f, 1.2f);
        }

        final Location origin = p.getLocation();
        origin.getWorld().strikeLightningEffect(origin);
        origin.getWorld().playSound(origin, Sound.ENTITY_ENDERDRAGON_GROWL, 1f, 1.5f);

        // 演出: 上昇する螺旋 + 広がる輪 + 光の柱 + 花びらの爆散
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || t > 60) {
                    cancel();
                    return;
                }
                Location c = p.getLocation();
                World w = c.getWorld();
                // 螺旋(3本)
                double h = Math.min(5.5, t * 0.14);
                for (int k = 0; k < 3; k++) {
                    double a = t * 0.45 + k * Math.PI * 2 / 3;
                    double r = 1.4 * (1.0 - t / 90.0);
                    Location l = c.clone().add(Math.cos(a) * r, h, Math.sin(a) * r);
                    light(w, l);
                    cyan(w, l.clone().add(0, -0.25, 0));
                }
                // 広がる輪(2tickごと)
                if (t % 2 == 0) {
                    double rr = t * 0.2;
                    for (int i = 0; i < 20; i++) {
                        double a = i * Math.PI * 2 / 20;
                        cyan(w, c.clone().add(Math.cos(a) * rr, 0.1, Math.sin(a) * rr));
                    }
                }
                // 光の柱(4tickごと)
                if (t % 4 == 0 && t <= 40) {
                    for (double y = 0; y <= 12; y += 1.0) {
                        deep(w, c.clone().add(0, y, 0));
                    }
                }
                if (t == 6) {
                    w.spawnParticle(Particle.FIREWORKS_SPARK, c.clone().add(0, 1.2, 0), 40, 0.6, 0.8, 0.6, 0.25);
                    w.playSound(c, Sound.ENTITY_PLAYER_LEVELUP, 1f, 0.6f);
                }
                if (t == 20) {
                    w.spawnParticle(Particle.CLOUD, c.clone().add(0, 1, 0), 18, 0.5, 0.7, 0.5, 0.12);
                    w.playSound(c, Sound.BLOCK_NOTE_CHIME, 1f, 2f);
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // =====================================================
    // 自動の花びら
    // =====================================================
    private void autoPetals(Player p, State s, long now) {
        if (s.petalsLeft <= 0) {
            if (now < s.petalCdUntil) {
                return;
            }
            if (findTarget(p, p.getEyeLocation(), PETAL_RANGE) == null) {
                return;
            }
            s.petalsLeft = PETAL_SET;
        }
        LivingEntity t = findTarget(p, p.getEyeLocation(), PETAL_RANGE);
        if (t == null) {
            return;
        }
        s.petalsLeft--;
        if (s.petalsLeft <= 0) {
            s.petalCdUntil = now + PETAL_SET_COOLDOWN_MS;
        }
        Location start = p.getEyeLocation().add((random.nextDouble() - 0.5) * 1.6, 0.2, (random.nextDouble() - 0.5) * 1.6);
        new Petal(p, start, t).runTaskTimer(plugin, 0L, 1L);
        p.getWorld().playSound(start, Sound.ENTITY_FIREWORK_TWINKLE, 0.5f, 1.8f);
    }

    private boolean isEnemy(Player owner, Entity e) {
        if (e.equals(owner) || e.isDead() || !(e instanceof LivingEntity) || e instanceof ArmorStand) {
            return false;
        }
        if (e instanceof Player) {
            return ((Player) e).getGameMode() != GameMode.SPECTATOR;
        }
        return TARGET_ALL_MOBS || e instanceof Monster;
    }

    private LivingEntity findTarget(Player owner, Location from, double range) {
        LivingEntity best = null;
        double bestD = range * range;
        for (Entity e : from.getWorld().getNearbyEntities(from, range, range, range)) {
            if (!isEnemy(owner, e)) {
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

    /** かなり当たりやすい花びら: 速く、強く曲がり、当たり判定も大きい。 */
    private class Petal extends BukkitRunnable {
        private final Player owner;
        private final Location pos;
        private LivingEntity target;
        private Vector dir;
        private int age = 0;

        Petal(Player owner, Location start, LivingEntity target) {
            this.owner = owner;
            this.pos = start;
            this.target = target;
            this.dir = center(target).toVector().subtract(start.toVector());
            if (dir.lengthSquared() < 1.0E-6) {
                dir = new Vector(0, 1, 0);
            }
            dir.normalize();
        }

        @Override
        public void run() {
            age++;
            if (age > 50 || !owner.isOnline()) {
                cancel();
                return;
            }
            if (!isEnemy(owner, target) || !target.getWorld().equals(pos.getWorld())) {
                target = findTarget(owner, pos, PETAL_RANGE);
                if (target == null) {
                    cancel();
                    return;
                }
            }
            Vector aim = center(target).toVector().subtract(pos.toVector());
            double dist = aim.length();
            if (dist <= PETAL_HIT_RADIUS) {
                hit();
                cancel();
                return;
            }
            aim.normalize();
            Vector next = dir.clone().multiply(1.0 - PETAL_TURN).add(aim.multiply(PETAL_TURN));
            if (next.lengthSquared() < 1.0E-6) {
                next = aim;
            }
            dir = next.normalize();
            pos.add(dir.clone().multiply(Math.min(PETAL_SPEED, dist)));
            World w = pos.getWorld();
            light(w, pos);
            cyan(w, pos.clone().subtract(dir.clone().multiply(0.35)));
            if (pos.distance(center(target)) <= PETAL_HIT_RADIUS) {
                hit();
                cancel();
            }
        }

        private void hit() {
            Location c = center(target);
            World w = c.getWorld();
            target.damage(PETAL_DAMAGE, owner);
            w.spawnParticle(Particle.FIREWORKS_SPARK, c, 6, 0.25, 0.25, 0.25, 0.05);
            for (int i = 0; i < 6; i++) {
                cyan(w, c.clone().add((random.nextDouble() - 0.5) * 0.8, (random.nextDouble() - 0.5) * 0.8,
                        (random.nextDouble() - 0.5) * 0.8));
            }
            w.playSound(c, Sound.BLOCK_GLASS_BREAK, 0.5f, 2f);
        }
    }

    // =====================================================
    // 復活後: 花びらコンボ → 大剣の一撃 → 安全な場所へ
    // =====================================================
    private void startCombo(final Player owner, final State s) {
        // 目の前の相手
        Vector look = owner.getEyeLocation().getDirection().normalize();
        LivingEntity best = null;
        double bestScore = -1;
        for (Entity e : owner.getNearbyEntities(COMBO_REACH, COMBO_REACH, COMBO_REACH)) {
            if (!isEnemy(owner, e)) {
                continue;
            }
            LivingEntity le = (LivingEntity) e;
            Vector to = center(le).toVector().subtract(owner.getEyeLocation().toVector());
            double d = to.length();
            if (d < 1.0E-6) {
                continue;
            }
            double dot = to.clone().multiply(1.0 / d).dot(look);
            if (dot < 0.6) {
                continue;
            }
            double score = dot - d * 0.03 + (le instanceof Player ? 0.2 : 0);
            if (score > bestScore) {
                bestScore = score;
                best = le;
            }
        }
        if (best == null) {
            owner.sendMessage(ChatColor.GRAY + "目の前に相手がいません");
            return;
        }
        final LivingEntity target = best;
        s.combo = true;
        s.awakeUntil = 0;
        final Location frozen = target.getLocation().clone();
        final double baseAngle = random.nextDouble() * Math.PI * 2;
        owner.getWorld().playSound(owner.getLocation(), Sound.ENTITY_ENDERDRAGON_GROWL, 0.8f, 1.8f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || owner.isDead()) {
                    s.combo = false;
                    cancel();
                    return;
                }
                if (target.isDead()) {
                    finish();
                    return;
                }
                // 相手をその場に固定
                Location tl = target.getLocation();
                frozen.setYaw(tl.getYaw());
                frozen.setPitch(tl.getPitch());
                target.setVelocity(new Vector(0, 0, 0));
                target.teleport(frozen);

                World w = frozen.getWorld();
                Location tc = center(target);

                // 花びらの斬撃(4tickごとに5回)
                if (t < 20 && t % 4 == 0) {
                    int i = t / 4;
                    double a = baseAngle + i * 2.4;
                    Location from = frozen.clone().add(Math.cos(a) * 2.4, 0, Math.sin(a) * 2.4);
                    faceTo(from, tc);
                    owner.teleport(from);
                    slash(w, tc, a);
                    target.setNoDamageTicks(0);
                    target.damage(SLASH_DAMAGE, owner);
                    w.playSound(tc, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 1.5f + i * 0.1f);
                }
                // 大剣のため(上空に光の刃が降りてくる)
                if (t >= 22 && t < 30) {
                    double top = 10 - (t - 22) * 0.9;
                    Location from = frozen.clone().add(Math.cos(baseAngle) * 2.0, 0, Math.sin(baseAngle) * 2.0);
                    faceTo(from, tc);
                    owner.teleport(from);
                    for (double y = top; y <= top + 5; y += 0.6) {
                        light(w, tc.clone().add(0, y - tc.getY() + frozen.getY(), 0));
                        cyan(w, tc.clone().add(0.15, y - tc.getY() + frozen.getY(), 0));
                    }
                    if (t == 22) {
                        w.playSound(tc, Sound.BLOCK_NOTE_CHIME, 1f, 0.7f);
                    }
                }
                // 一撃
                if (t == 30) {
                    target.setNoDamageTicks(0);
                    target.damage(FINISH_DAMAGE, owner);
                    debuff(target);
                    finishBlast(w, tc, frozen);
                }
                if (t >= 36) {
                    finish();
                    return;
                }
                t++;
            }

            private void finish() {
                cancel();
                Location out = safeSpot(owner);
                Location from = owner.getLocation();
                bloomBurst(from);
                owner.getWorld().playSound(from, Sound.ENTITY_ENDERMEN_TELEPORT, 1f, 1.6f);
                owner.teleport(out);
                bloomBurst(out);
                owner.getWorld().playSound(out, Sound.ENTITY_ENDERMEN_TELEPORT, 1f, 1.6f);
                owner.sendMessage(ChatColor.AQUA + "ロータスの力が、あなたを安全な場所へ運んだ。");
                s.combo = false;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void faceTo(Location from, Location to) {
        Vector d = to.toVector().subtract(from.toVector());
        from.setDirection(d);
    }

    /** 斬撃: 相手の両側をなぞる弧と、散る花びら。 */
    private void slash(World w, Location tc, double a) {
        Vector tangent = new Vector(-Math.sin(a), 0, Math.cos(a));
        for (int i = -6; i <= 6; i++) {
            double u = i / 6.0;
            Location l = tc.clone().add(tangent.clone().multiply(u * 2.0)).add(0, (1 - u * u) * 0.6 - u * 0.6, 0);
            if (i % 2 == 0) {
                light(w, l);
            } else {
                cyan(w, l);
            }
        }
        w.spawnParticle(Particle.FIREWORKS_SPARK, tc, 8, 0.3, 0.3, 0.3, 0.12);
    }

    private void finishBlast(World w, Location tc, Location ground) {
        // 縦の光の刃
        for (double y = 0; y <= 12; y += 0.5) {
            light(w, ground.clone().add(0, y, 0));
            cyan(w, ground.clone().add(0.2, y, 0));
            cyan(w, ground.clone().add(-0.2, y, 0));
        }
        // 地面に広がる衝撃の輪
        for (int ring = 1; ring <= 4; ring++) {
            double r = ring * 1.2;
            for (int i = 0; i < 24; i++) {
                double a = i * Math.PI * 2 / 24;
                Location l = ground.clone().add(Math.cos(a) * r, 0.15, Math.sin(a) * r);
                if (ring % 2 == 0) {
                    deep(w, l);
                } else {
                    light(w, l);
                }
            }
        }
        w.spawnParticle(Particle.FIREWORKS_SPARK, tc, 40, 0.6, 0.8, 0.6, 0.3);
        w.spawnParticle(Particle.CLOUD, tc, 15, 0.5, 0.6, 0.5, 0.15);
        w.playSound(tc, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1.6f);
        w.playSound(tc, Sound.ENTITY_LIGHTNING_THUNDER, 0.8f, 1.8f);
        w.playSound(tc, Sound.BLOCK_ANVIL_LAND, 0.8f, 1.4f);
    }

    private void debuff(LivingEntity t) {
        t.addPotionEffect(new PotionEffect(PotionEffectType.SLOW, DEBUFF_TICKS, 3, false, true), true);
        t.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, DEBUFF_TICKS, 3, false, true), true);
        t.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, DEBUFF_TICKS, 0, false, true), true);
        t.addPotionEffect(new PotionEffect(PotionEffectType.CONFUSION, DEBUFF_TICKS, 0, false, true), true);
        t.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_DIGGING, DEBUFF_TICKS, 3, false, true), true);
        t.addPotionEffect(new PotionEffect(PotionEffectType.HUNGER, DEBUFF_TICKS, 3, false, true), true);
        t.addPotionEffect(new PotionEffect(PotionEffectType.POISON, DEBUFF_TICKS, 1, false, true), true);
    }

    /** 25〜45ブロック離れた、安全そうな地上を探す。見つからなければワールドのスポーン。 */
    private Location safeSpot(Player p) {
        World w = p.getWorld();
        Location c = p.getLocation();
        if (w.getEnvironment() == World.Environment.NORMAL) {
            for (int i = 0; i < 40; i++) {
                double a = random.nextDouble() * Math.PI * 2;
                double d = 25 + random.nextDouble() * 20;
                int x = (int) Math.floor(c.getX() + Math.cos(a) * d);
                int z = (int) Math.floor(c.getZ() + Math.sin(a) * d);
                int y = w.getHighestBlockYAt(x, z);
                if (y < 2) {
                    continue;
                }
                Block below = w.getBlockAt(x, y - 1, z);
                Block feet = w.getBlockAt(x, y, z);
                Material m = below.getType();
                if (!m.isSolid() || m == Material.CACTUS || m == Material.MAGMA || feet.isLiquid()
                        || feet.getType().isSolid() || w.getBlockAt(x, y + 1, z).getType().isSolid()) {
                    continue;
                }
                return new Location(w, x + 0.5, y, z + 0.5, p.getLocation().getYaw(), 0f);
            }
        }
        return w.getSpawnLocation();
    }
}

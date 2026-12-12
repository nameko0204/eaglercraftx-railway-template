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
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * ルミノシティ (Sol's RNG)。白金色の光。
 * 外見(原作の説明から): 背中の8枚の羽のような光の破片 / 頭上の光輪(紋章) / 巨大な剣(槍)。
 * 右クリック(変身していないとき): 上空から巨大な剣が降りてきて、それを掴む → 変身。
 * 変身中: シフトで技を切り替え、右クリックで発動。
 *   ブラインディング・ウィットネス(円形斬り) / プリズム(光の雨) / ライトスピード(瞬間移動)
 *   ブリリアンス(剣の叩きつけと光の柱) / アナイアレイト(高速斬り)
 * パッシブ: ダメージ25%カット(持っている間)。
 */
public class LuminositySkill implements CommandExecutor, Listener {

    // ---- 調整用 ----
    private static final String PERM = "luminosity.use";
    private static final double PASSIVE_MULT = 0.75;            // 25%カット
    private static final long FORM_MS = 60000L;                 // 変身が続く時間
    private static final long FORM_COOLDOWN_MS = 90000L;        // 変身の再使用まで
    private static final boolean TARGET_ALL_MOBS = false;       // false: プレイヤーと敵モブのみ

    private static final String[] SKILL_NAMES = {
            "ブラインディング・ウィットネス", "プリズム", "ライトスピード", "ブリリアンス", "アナイアレイト"};
    private static final long[] SKILL_CD_MS = {8000L, 12000L, 2500L, 15000L, 4000L};

    private static final double CIRCLE_DAMAGE = 8.0, CIRCLE_RADIUS = 14.0;
    private static final double PRISM_DAMAGE = 3.0, PRISM_RADIUS = 4.0;
    private static final int PRISM_COUNT = 26;
    private static final double BLINK_DISTANCE = 20.0, BLINK_DAMAGE = 4.0;
    private static final double BRILLIANCE_DAMAGE = 14.0, BRILLIANCE_RADIUS = 10.0;
    private static final double SLASH_DAMAGE = 5.0, SLASH_REACH = 6.0;

    private static final String ITEM_NAME = ChatColor.WHITE + "" + ChatColor.BOLD + "ルミノシティ";

    private static class State {
        long formUntil;
        long formCooldownUntil;
        boolean transforming;
        int selected;
        final long[] skillCd = new long[5];
    }

    private final JavaPlugin plugin;
    private final Random random = new Random();
    private final Map<UUID, State> states = new HashMap<UUID, State>();
    private int tick = 0;

    public LuminositySkill(JavaPlugin plugin) {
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
                tick += 3;
                long now = System.currentTimeMillis();
                for (Player p : plugin.getServer().getOnlinePlayers()) {
                    State s = states.get(p.getUniqueId());
                    if (s == null || s.formUntil == 0 || s.transforming) {
                        continue;
                    }
                    if (p.isDead()) {
                        s.formUntil = 0;
                        continue;
                    }
                    if (now > s.formUntil) {
                        s.formUntil = 0;
                        p.sendMessage(ChatColor.YELLOW + "光が静まった。");
                        burst(p.getLocation().add(0, 1, 0), 14);
                        continue;
                    }
                    drawAura(p);
                }
            }
        }.runTaskTimer(plugin, 3L, 3L);
    }

    // ---- /luminosity ----
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission(PERM)) {
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return true;
        }
        ItemStack it = new ItemStack(Material.GOLD_SWORD);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(ITEM_NAME);
        m.setLore(Arrays.asList(
                ChatColor.YELLOW + "Transcendent",
                ChatColor.GRAY + "持っていると: ダメージ25%カット",
                ChatColor.GRAY + "右クリック: 光の剣を掴み、変身",
                ChatColor.GRAY + "変身中: シフトで技を選び、右クリックで発動"));
        m.addEnchant(Enchantment.DURABILITY, 1, true);
        m.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_UNBREAKABLE, ItemFlag.HIDE_ATTRIBUTES);
        m.setUnbreakable(true);
        it.setItemMeta(m);
        p.getInventory().addItem(it);
        p.sendMessage(ChatColor.YELLOW + "ルミノシティを受け取りました。");
        return true;
    }

    private boolean isItem(ItemStack it) {
        return it != null && it.getType() == Material.GOLD_SWORD && it.hasItemMeta()
                && ITEM_NAME.equals(it.getItemMeta().getDisplayName());
    }

    private boolean hasItem(Player p) {
        for (ItemStack it : p.getInventory().getContents()) {
            if (isItem(it)) {
                return true;
            }
        }
        return false;
    }

    // ---- パッシブ25%カット ----
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player)) {
            return;
        }
        Player p = (Player) e.getEntity();
        State s = states.get(p.getUniqueId());
        if (s != null && s.transforming) {
            e.setCancelled(true);
            return;
        }
        if (p.hasPermission(PERM) && hasItem(p)) {
            e.setDamage(e.getDamage() * PASSIVE_MULT);
        }
    }

    // ---- シフトで技の切り替え(変身中のみ) ----
    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        Player p = e.getPlayer();
        State s = states.get(p.getUniqueId());
        if (s == null || !e.isSneaking() || s.formUntil <= System.currentTimeMillis() || s.transforming
                || !isItem(p.getInventory().getItemInMainHand())) {
            return;
        }
        s.selected = (s.selected + 1) % SKILL_NAMES.length;
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_CHIME, 1f, 1.0f + s.selected * 0.2f);
        actionBar(p, ChatColor.YELLOW + "技: " + ChatColor.WHITE + SKILL_NAMES[s.selected]);
    }

    // ---- 右クリック ----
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
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return;
        }
        State s = st(p);
        long now = System.currentTimeMillis();
        if (s.transforming) {
            return;
        }
        if (s.formUntil > now) {
            useSkill(p, s, now);
            return;
        }
        if (s.formCooldownUntil > now) {
            p.sendMessage(ChatColor.GRAY + "あと " + ((s.formCooldownUntil - now) / 1000 + 1) + " 秒で変身できます");
            return;
        }
        startTransform(p, s);
    }

    private void useSkill(Player p, State s, long now) {
        int k = s.selected;
        if (s.skillCd[k] > now) {
            actionBar(p, ChatColor.GRAY + SKILL_NAMES[k] + " あと " + ((s.skillCd[k] - now) / 1000 + 1) + " 秒");
            return;
        }
        s.skillCd[k] = now + SKILL_CD_MS[k];
        actionBar(p, ChatColor.YELLOW + "" + ChatColor.BOLD + SKILL_NAMES[k]);
        switch (k) {
            case 0:
                skillCircle(p);
                break;
            case 1:
                skillPrism(p);
                break;
            case 2:
                skillBlink(p);
                break;
            case 3:
                skillBrilliance(p);
                break;
            default:
                skillSlash(p);
                break;
        }
    }

    private void actionBar(Player p, String msg) {
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(msg));
    }

    // =====================================================
    // 色(白金色の光)
    // =====================================================
    private void gold(World w, Location l) {
        w.spawnParticle(Particle.REDSTONE, l, 0, 0.82, 0.92, 1.0, 1.0);   // 白〜うっすら青白
    }

    private void white(World w, Location l) {
        w.spawnParticle(Particle.REDSTONE, l, 0, 1.0, 1.0, 1.0, 1.0);
    }

    private void spark(World w, Location l, int n, double spread, double speed) {
        w.spawnParticle(Particle.FIREWORKS_SPARK, l, n, spread, spread, spread, speed);
    }

    private void burst(Location c, int n) {
        World w = c.getWorld();
        spark(w, c, n, 0.5, 0.15);
        w.spawnParticle(Particle.CLOUD, c, Math.max(2, n / 3), 0.4, 0.5, 0.4, 0.05);
    }

    private void hurt(Player owner, LivingEntity t, double dmg) {
        t.setNoDamageTicks(0);
        t.damage(dmg, owner);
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

    private List<LivingEntity> enemiesNear(Player owner, Location c, double r) {
        List<LivingEntity> list = new ArrayList<LivingEntity>();
        for (Entity e : c.getWorld().getNearbyEntities(c, r, r, r)) {
            if (isEnemy(owner, e) && e.getLocation().distanceSquared(c) <= r * r) {
                list.add((LivingEntity) e);
            }
        }
        return list;
    }

    private Vector flat(Player p) {
        Vector f = p.getLocation().getDirection().setY(0);
        if (f.lengthSquared() < 1.0E-6) {
            f = new Vector(0, 0, 1);
        }
        return f.normalize();
    }

    // =====================================================
    // 外見: 背中の8枚の羽(光の破片) + 頭上の光輪(紋章)
    // =====================================================
    private void drawAura(Player p) {
        World w = p.getWorld();
        Location loc = p.getLocation();
        Vector f = flat(p);
        Vector right = new Vector(-f.getZ(), 0, f.getX());
        Location anchor = loc.clone().add(0, 1.35, 0).subtract(f.clone().multiply(0.35));
        double flap = Math.sin(tick * 0.12) * Math.toRadians(8);

        for (int side = -1; side <= 1; side += 2) {
            for (int i = 0; i < 4; i++) {
                double phi = Math.toRadians(62 - i * 30) + flap;
                double len = 3.4 - i * 0.35;
                Vector d = right.clone().multiply(side * Math.cos(phi))
                        .add(new Vector(0, Math.sin(phi), 0))
                        .subtract(f.clone().multiply(0.25)).normalize();
                for (int k = 1; k <= 4; k++) {
                    Location l = anchor.clone().add(d.clone().multiply(len * k / 4.0));
                    if (k == 4) {
                        white(w, l);
                    } else {
                        gold(w, l);
                    }
                }
            }
        }
        // 光輪: 回る輪 + 紋章(十字)
        Location halo = loc.clone().add(0, 2.45, 0);
        for (int i = 0; i < 12; i++) {
            double a = i * Math.PI * 2 / 12 + tick * 0.08;
            Location l = halo.clone().add(Math.cos(a) * 0.9, 0, Math.sin(a) * 0.9);
            if (i % 3 == 0) {
                white(w, l);
            } else {
                gold(w, l);
            }
        }
        for (int i = 0; i < 4; i++) {
            double a = i * Math.PI / 2 - tick * 0.12;
            for (double r = 0.2; r <= 0.65; r += 0.225) {
                gold(w, halo.clone().add(Math.cos(a) * r, 0, Math.sin(a) * r));
            }
        }
        if (tick % 3 == 0) {
            spark(w, loc.clone().add(0, 1.2, 0), 4, 0.8, 0.03);
        }
    }

    // =====================================================
    // 変身: 上から降りてくる巨大な剣を掴む
    // =====================================================
    private void startTransform(final Player p, final State s) {
        s.transforming = true;
        s.formCooldownUntil = System.currentTimeMillis() + FORM_COOLDOWN_MS;
        final Location base = p.getLocation().clone();
        final float yaw = base.getYaw();
        final float pitch0 = base.getPitch();
        final Vector f = flat(p);
        final Vector right = new Vector(-f.getZ(), 0, f.getX());
        final String name = p.getName();
        p.getWorld().playSound(base, Sound.BLOCK_END_GATEWAY_SPAWN, 1f, 1.6f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    s.transforming = false;
                    cancel();
                    return;
                }
                World w = p.getWorld();
                // その場に固定して、上を見上げさせる
                Location hold = base.clone();
                hold.setYaw(yaw);
                hold.setPitch(t < 28 ? -55f : pitch0);
                p.teleport(hold);
                p.setVelocity(new Vector(0, 0, 0));

                // 剣の先端の高さ: 上空 → 頭上 → 手元
                double tipY;
                if (t <= 22) {
                    tipY = base.getY() + 16 - t * 0.55;
                } else if (t <= 27) {
                    tipY = base.getY() + 3.9 - (t - 22) * 0.58;
                } else {
                    tipY = -1;
                }
                if (tipY > 0) {
                    Location tip = base.clone();
                    tip.setY(tipY);
                    drawGiantSword(w, tip, right, t);
                    if (t % 4 == 0 && t <= 22) {
                        w.playSound(base, Sound.BLOCK_NOTE_CHIME, 1f, 0.6f + t * 0.06f);
                    }
                    // 降りてくる光の筋
                    if (t <= 22) {
                        spark(w, tip.clone().add(0, 5.5, 0), 3, 0.3, 0.05);
                    }
                }
                // 掴んだ瞬間
                if (t == 27) {
                    Location hand = base.clone().add(0, 1.0, 0);
                    spark(w, hand, 120, 1.0, 0.5);
                    w.spawnParticle(Particle.CLOUD, hand, 20, 0.5, 0.6, 0.5, 0.15);
                    w.playSound(base, Sound.ENTITY_LIGHTNING_THUNDER, 1f, 1.6f);
                    w.playSound(base, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1f, 0.8f);
                    s.formUntil = System.currentTimeMillis() + FORM_MS;
                    announce(name);
                }
                // 衝撃波と光の柱
                if (t >= 27 && t <= 40) {
                    double r = (t - 27) * 1.3;
                    for (int i = 0; i < 28; i++) {
                        double a = i * Math.PI * 2 / 28;
                        Location l = base.clone().add(Math.cos(a) * r, 0.12, Math.sin(a) * r);
                        if (i % 2 == 0) {
                            white(w, l);
                        } else {
                            gold(w, l);
                        }
                    }
                    if (t <= 34) {
                        for (double y = 0; y <= 40; y += 1.0) {
                            white(w, base.clone().add(0, y, 0));
                            if (((int) y) % 2 == 0) {
                                gold(w, base.clone().add(0.3, y, 0.3));
                                gold(w, base.clone().add(-0.3, y, -0.3));
                            }
                        }
                    }
                }
                if (t >= 42) {
                    s.transforming = false;
                    cancel();
                    return;
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    /** 先端(下)が tip の、縦向きの巨大な剣。つばと光の筋つき。 */
    private void drawGiantSword(World w, Location tip, Vector right, int t) {
        // 刃(先端から上へ5.5ブロック)
        for (double h = 0; h <= 5.5; h += 0.5) {
            double width = h < 0.8 ? h * 0.15 : 0.15;
            Location c = tip.clone().add(0, h, 0);
            white(w, c);
            if (h > 0.4) {
                gold(w, c.clone().add(right.clone().multiply(width)));
                gold(w, c.clone().subtract(right.clone().multiply(width)));
            }
        }
        // つば
        for (double x = -0.9; x <= 0.9; x += 0.3) {
            gold(w, tip.clone().add(0, 5.5, 0).add(right.clone().multiply(x)));
        }
        // 柄
        for (double h = 5.5; h <= 6.8; h += 0.4) {
            gold(w, tip.clone().add(0, h, 0));
        }
        // 剣のまわりの小さな光
        if (t % 2 == 0) {
            spark(w, tip.clone().add(0, 3, 0), 2, 0.4, 0.02);
        }
    }

    private void announce(String name) {
        String line = ChatColor.GOLD + "" + ChatColor.STRIKETHROUGH + "                                                ";
        Bukkit.broadcastMessage(line);
        Bukkit.broadcastMessage(ChatColor.YELLOW + "" + ChatColor.BOLD + "      ✦  L U M I N O S I T Y  ✦");
        Bukkit.broadcastMessage(ChatColor.WHITE + "   " + name + ChatColor.YELLOW + " " + ChatColor.ITALIC
                + "has been devoured by the Blinding Light.");
        Bukkit.broadcastMessage(line);
        for (Player all : Bukkit.getOnlinePlayers()) {
            all.sendTitle(ChatColor.YELLOW + "" + ChatColor.BOLD + "✦ LUMINOSITY ✦",
                    ChatColor.WHITE + name, 10, 60, 25);
            all.playSound(all.getLocation(), Sound.BLOCK_NOTE_CHIME, 1f, 1.2f);
        }
    }

    // =====================================================
    // 技1: ブラインディング・ウィットネス(円形斬り)
    // =====================================================
    private void skillCircle(final Player owner) {
        final Location c = owner.getLocation().clone();
        c.getWorld().playSound(c, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 0.6f);
        c.getWorld().playSound(c, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1f, 1.2f);
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || t > 12) {
                    cancel();
                    return;
                }
                World w = c.getWorld();
                double r = 1.0 + Math.min(t, 10) * (CIRCLE_RADIUS - 1.0) / 10.0;
                double[] heights = {0.25, 1.1, 2.0};
                for (int hI = 0; hI < heights.length; hI++) {
                    for (int i = 0; i < 36; i++) {
                        double a = i * Math.PI * 2 / 36 + hI * 0.15;
                        Location l = c.clone().add(Math.cos(a) * r, heights[hI], Math.sin(a) * r);
                        if (i % 2 == 0) {
                            white(w, l);
                        } else {
                            gold(w, l);
                        }
                    }
                }
                // 回転する剣筋(先頭の明るい弧)
                double lead = t * 0.9;
                for (int k = 0; k < 8; k++) {
                    double a = lead - k * 0.12;
                    spark(w, c.clone().add(Math.cos(a) * r, 0.7, Math.sin(a) * r), 1, 0.02, 0.0);
                }
                if (t == 2) {
                    for (LivingEntity e : enemiesNear(owner, c, CIRCLE_RADIUS)) {
                        hurt(owner, e, CIRCLE_DAMAGE);
                        Vector kb = e.getLocation().toVector().subtract(c.toVector()).setY(0);
                        if (kb.lengthSquared() > 1.0E-6) {
                            e.setVelocity(kb.normalize().multiply(1.1).setY(0.45));
                        }
                    }
                }
                spark(w, c.clone().add(Math.cos(lead) * r, 0.9, Math.sin(lead) * r), 6, 0.5, 0.15);
                if (t == 10) {
                    spark(w, c.clone().add(0, 0.8, 0), 120, 5.0, 0.35);
                    for (int k = 0; k < 4; k++) {
                        double aa = random.nextDouble() * Math.PI * 2;
                        double dd = 3 + random.nextDouble() * (CIRCLE_RADIUS - 4);
                        w.strikeLightningEffect(c.clone().add(Math.cos(aa) * dd, 0, Math.sin(aa) * dd));
                    }
                    w.playSound(c, Sound.ENTITY_LIGHTNING_THUNDER, 1f, 1.5f);
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // =====================================================
    // 技2: プリズム(光の雨)
    // =====================================================
    private static final double[][] PRISM_COLORS = {
            {1.0, 0.85, 0.85}, {1.0, 1.0, 0.85}, {0.85, 1.0, 0.85}, {0.85, 1.0, 1.0}, {0.85, 0.85, 1.0}, {1.0, 0.9, 1.0}};

    private void skillPrism(final Player owner) {
        owner.getWorld().playSound(owner.getLocation(), Sound.BLOCK_NOTE_CHIME, 1f, 2f);
        new BukkitRunnable() {
            int spawned = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || spawned >= PRISM_COUNT) {
                    cancel();
                    return;
                }
                for (int n = 0; n < 3 && spawned < PRISM_COUNT; n++) {
                    Location target;
                    List<LivingEntity> near = enemiesNear(owner, owner.getLocation(), 22);
                    if (!near.isEmpty() && random.nextInt(3) != 0) {
                        target = near.get(random.nextInt(near.size())).getLocation();
                    } else {
                        double a = random.nextDouble() * Math.PI * 2;
                        double d = 3 + random.nextDouble() * 13;
                        target = owner.getLocation().add(Math.cos(a) * d, 0, Math.sin(a) * d);
                    }
                    fallPrism(owner, target.clone(), spawned);
                    spawned++;
                }
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    private void fallPrism(final Player owner, final Location ground, final int idx) {
        final double[] col = PRISM_COLORS[idx % PRISM_COLORS.length];
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                World w = ground.getWorld();
                double y = 9.0 - t * 1.5;
                if (y <= 0) {
                    // 着弾
                    for (LivingEntity e : enemiesNear(owner, ground, PRISM_RADIUS)) {
                        hurt(owner, e, PRISM_DAMAGE);
                    }
                    for (int i = 0; i < 20; i++) {
                        double a = i * Math.PI * 2 / 20;
                        w.spawnParticle(Particle.REDSTONE, ground.clone().add(Math.cos(a) * PRISM_RADIUS * 0.8, 0.15,
                                Math.sin(a) * PRISM_RADIUS * 0.8), 0, col[0], col[1], col[2], 1.0);
                    }
                    spark(w, ground.clone().add(0, 0.5, 0), 30, 0.8, 0.3);
                    for (double yy = 0; yy <= 8; yy += 1.0) {
                        white(w, ground.clone().add(0, yy, 0));
                    }
                    w.playSound(ground, Sound.BLOCK_GLASS_BREAK, 0.8f, 1.6f);
                    cancel();
                    return;
                }
                // 水晶(ひし形)と尾
                Location c = ground.clone().add(0, y, 0);
                w.spawnParticle(Particle.REDSTONE, c, 0, col[0], col[1], col[2], 1.0);
                w.spawnParticle(Particle.REDSTONE, c.clone().add(0, 0.4, 0), 0, col[0], col[1], col[2], 1.0);
                w.spawnParticle(Particle.REDSTONE, c.clone().add(0, -0.4, 0), 0, col[0], col[1], col[2], 1.0);
                white(w, c.clone().add(0.25, 0, 0));
                white(w, c.clone().add(-0.25, 0, 0));
                white(w, c.clone().add(0, 0, 0.25));
                white(w, c.clone().add(0, 0, -0.25));
                gold(w, c.clone().add(0, 1.2, 0));
                // 着弾予告の輪
                if (t % 2 == 0) {
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4;
                        gold(w, ground.clone().add(Math.cos(a) * PRISM_RADIUS, 0.1, Math.sin(a) * PRISM_RADIUS));
                    }
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // =====================================================
    // 技3: ライトスピード(光の瞬間移動)
    // =====================================================
    private void skillBlink(Player owner) {
        World w = owner.getWorld();
        Location start = owner.getLocation().clone();
        Vector dir = owner.getEyeLocation().getDirection();
        dir.setY(Math.max(-0.2, Math.min(0.3, dir.getY())));
        dir.normalize();

        Location last = start.clone();
        Location probe = start.clone();
        for (double d = 0.5; d <= BLINK_DISTANCE; d += 0.5) {
            probe = start.clone().add(dir.clone().multiply(d));
            if (probe.getBlock().getType().isSolid() || probe.clone().add(0, 1, 0).getBlock().getType().isSolid()) {
                break;
            }
            last = probe.clone();
        }
        last.setYaw(start.getYaw());
        last.setPitch(start.getPitch());

        // 軌跡(白金色の光の帯)と、通り道の敵
        Set<LivingEntity> hit = new HashSet<LivingEntity>();
        double len = start.distance(last);
        Vector step = last.toVector().subtract(start.toVector());
        if (len > 0.01) {
            step.normalize();
        }
        for (double d = 0; d <= len; d += 0.5) {
            Location l = start.clone().add(step.clone().multiply(d)).add(0, 1.0, 0);
            white(w, l);
            gold(w, l.clone().add(0, 0.5, 0));
            gold(w, l.clone().add(0, -0.5, 0));
            if (((int) (d * 2)) % 4 == 0) {
                spark(w, l, 2, 0.15, 0.03);
                for (LivingEntity e : enemiesNear(owner, l, 2.8)) {
                    if (hit.add(e)) {
                        hurt(owner, e, BLINK_DAMAGE);
                    }
                }
            }
        }
        burst(start.clone().add(0, 1, 0), 60);
        w.playSound(start, Sound.ENTITY_ENDERMEN_TELEPORT, 1f, 2f);
        owner.teleport(last);
        burst(last.clone().add(0, 1, 0), 80);
        for (int i = 0; i < 16; i++) {
            double a = i * Math.PI * 2 / 16;
            white(w, last.clone().add(Math.cos(a) * 1.2, 0.2, Math.sin(a) * 1.2));
        }
        w.playSound(last, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1f, 1.8f);
    }

    // =====================================================
    // 技4: ブリリアンス(剣の叩きつけ + 光の柱)
    // =====================================================
    private void skillBrilliance(final Player owner) {
        final Vector f = flat(owner);
        final Vector right = new Vector(-f.getZ(), 0, f.getX());
        final Location impact = owner.getLocation().clone().add(f.clone().multiply(8.0));
        impact.setYaw(owner.getLocation().getYaw());
        owner.getWorld().playSound(owner.getLocation(), Sound.ENTITY_ENDERDRAGON_GROWL, 0.8f, 1.8f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || owner.isDead() || t > 38) {
                    cancel();
                    return;
                }
                World w = owner.getWorld();
                Location ol = owner.getLocation();
                if (t < 12) {
                    // 頭上に光が集まり、巨大な剣が形になる
                    Location tip = ol.clone().add(0, 2.8 + (12 - t) * 0.1, 0);
                    drawGiantSword(w, tip, right, t);
                    for (int i = 0; i < 3; i++) {
                        double a = random.nextDouble() * Math.PI * 2;
                        double r = 3.0 * (1.0 - t / 12.0) + 0.3;
                        gold(w, ol.clone().add(Math.cos(a) * r, 1 + random.nextDouble() * 3, Math.sin(a) * r));
                    }
                    if (t % 3 == 0) {
                        w.playSound(ol, Sound.BLOCK_NOTE_CHIME, 1f, 0.6f + t * 0.1f);
                    }
                } else if (t < 15) {
                    // 叩きつけ(剣が着弾点へ落ちる)
                    double k = (t - 12) / 3.0;
                    Location tip = impact.clone().add(0, 10 * (1.0 - k) + 0.2, 0);
                    drawGiantSword(w, tip, right, t);
                } else if (t == 15) {
                    for (LivingEntity e : enemiesNear(owner, impact, BRILLIANCE_RADIUS)) {
                        hurt(owner, e, BRILLIANCE_DAMAGE);
                        e.setVelocity(new Vector(0, 0.9, 0));
                    }
                    w.strikeLightningEffect(impact);
                    spark(w, impact.clone().add(0, 0.8, 0), 160, 3.0, 0.5);
                    for (int k = 0; k < 3; k++) {
                        double aa = random.nextDouble() * Math.PI * 2;
                        w.strikeLightningEffect(impact.clone().add(Math.cos(aa) * 5, 0, Math.sin(aa) * 5));
                    }
                    w.spawnParticle(Particle.CLOUD, impact.clone().add(0, 0.5, 0), 25, 1.0, 0.4, 1.0, 0.12);
                    w.playSound(impact, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1.4f);
                    w.playSound(impact, Sound.ENTITY_LIGHTNING_THUNDER, 1f, 1.8f);
                    w.playSound(impact, Sound.BLOCK_ANVIL_LAND, 1f, 1.2f);
                }
                if (t >= 15) {
                    // 光の柱(高さ22)
                    if (t <= 28) {
                        for (double y = 0; y <= 45; y += 1.0) {
                            white(w, impact.clone().add(0, y, 0));
                            for (int i = 0; i < 4; i++) {
                                double a = i * Math.PI / 2 + t * 0.5 + y * 0.3;
                                gold(w, impact.clone().add(Math.cos(a) * 2.2, y, Math.sin(a) * 2.2));
                            }
                        }
                    }
                    // 広がる衝撃波
                    double r = (t - 15) * 0.95;
                    for (int i = 0; i < 40; i++) {
                        double a = i * Math.PI * 2 / 40;
                        Location l = impact.clone().add(Math.cos(a) * r, 0.12, Math.sin(a) * r);
                        if (i % 2 == 0) {
                            white(w, l);
                        } else {
                            gold(w, l);
                        }
                    }
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // =====================================================
    // 技5: アナイアレイト(高速斬り・十字)
    // =====================================================
    private void skillSlash(final Player owner) {
        // 少し踏み込む
        Vector f = flat(owner);
        Location start = owner.getLocation();
        Location to = start.clone();
        for (double d = 0.5; d <= 3.0; d += 0.5) {
            Location probe = start.clone().add(f.clone().multiply(d));
            if (probe.getBlock().getType().isSolid() || probe.clone().add(0, 1, 0).getBlock().getType().isSolid()) {
                break;
            }
            to = probe;
        }
        to.setYaw(start.getYaw());
        to.setPitch(start.getPitch());
        owner.teleport(to);

        final Vector fwd = f;
        final Vector right = new Vector(-f.getZ(), 0, f.getX());
        new BukkitRunnable() {
            int n = 0;

            @Override
            public void run() {
                if (!owner.isOnline() || n >= 2) {
                    cancel();
                    return;
                }
                World w = owner.getWorld();
                Location c = owner.getLocation().add(fwd.clone().multiply(4.5)).add(0, 1.4, 0);
                // 交差する2本の大きな剣筋(2回目は少し傾ける)
                double tilt = n == 0 ? 0.0 : 0.5;
                for (int s = 0; s < 2; s++) {
                    double dir = s == 0 ? 1.0 : -1.0;
                    for (double u = -6.0; u <= 6.0; u += 0.4) {
                        Vector off = right.clone().multiply(u * dir * Math.cos(tilt))
                                .add(new Vector(0, u * 0.62 * (1 + tilt * 0.3), 0));
                        Location l = c.clone().add(off);
                        if (((int) Math.round(u * 10)) % 6 == 0) {
                            white(w, l);
                        } else {
                            gold(w, l);
                        }
                    }
                }
                spark(w, c, 70, 2.5, 0.4);
                for (LivingEntity e : enemiesNear(owner, c, 7.5)) {
                    hurt(owner, e, SLASH_DAMAGE);
                    e.setVelocity(fwd.clone().multiply(0.9).setY(0.25));
                }
                w.playSound(c, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 1.8f);
                w.playSound(c, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1f, 1.4f);
                n++;
            }
        }.runTaskTimer(plugin, 0L, 4L);
    }
}

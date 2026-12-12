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
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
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
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Sol's RNG の Luminosity (Transcendent / 1 in 1,200,000,000) の再現。
 *
 * 見た目: 背後の8枚の光の翼(大4枚=X字 / 小4枚=+字)が開閉し、光の輪で束ねられ、中心に炎をまとった核。
 *         胴の後ろに半透明のハロー、足元に二重の魔法陣と六芒星、白い輪郭(発光)、風。
 * 装備演出: 空に星 → 「WELL. YOU FINALLY REACHED ME.」… → 光の剣が降ってきて装備 → 衝撃波(アフターマス)。
 * 技(元のキー → こちらの操作):
 *   [E] Annihilate        → 右クリック
 *   [R] Brilliance        → スニーク + 右クリック
 *   [F] Blinding Witness  → 左クリック (F キーでも可。1.8系クライアントには F が無い)
 *   [T] Prism             → スニーク + 左クリック
 *   [Q] Lightspeed        → ドロップキー(Q)
 *   (キーが使えない環境向けに /luminosity use <技名> でも発動可)
 */
public class LuminositySkill implements CommandExecutor, Listener {

    // ---- 調整用 ----
    private static final double DMG_ANNIHILATE = 8.0;
    private static final double DMG_WITNESS = 14.0;
    private static final double DMG_PRISM = 10.0;
    private static final double DMG_BRILLIANCE = 24.0;   // 合計
    private static final int CD_ANNIHILATE = 40;          // tick
    private static final int CD_WITNESS = 100;
    private static final int CD_PRISM = 160;
    private static final int CD_LIGHTSPEED = 40;
    private static final int CD_BRILLIANCE = 300;
    private static final int WINDUP_ANNIHILATE = 14;      // 0.7s
    private static final int WINDUP_WITNESS = 50;         // 2.5s
    private static final int WINDUP_PRISM = 46;           // 2.3s
    private static final int WINDUP_BRILLIANCE = 86;      // 4.3s
    private static final double LIGHTSPEED_DISTANCE = 10.0;

    private static final String ITEM_NAME = ChatColor.WHITE + "" + ChatColor.BOLD + "[ Luminosity ]";

    private final JavaPlugin plugin;
    private final Random rnd = new Random();
    private final Set<UUID> active = new HashSet<UUID>();   // オーラ装備中
    private final Set<UUID> busy = new HashSet<UUID>();     // 演出・詠唱の最中
    private final Map<UUID, Map<String, Long>> cooldowns = new HashMap<UUID, Map<String, Long>>();
    private long tick = 0;

    public LuminositySkill(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        new BukkitRunnable() {
            @Override
            public void run() {
                tick += 3;
                for (UUID id : new HashSet<UUID>(active)) {
                    Player p = plugin.getServer().getPlayer(id);
                    if (p == null || !p.isOnline() || p.isDead()) {
                        continue;
                    }
                    drawAura(p, tick);
                    if (tick % 21 == 0) {
                        p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 60, 0, false, false), true);
                    }
                }
            }
        }.runTaskTimer(plugin, 3L, 3L);
    }

    public void cleanup() {
        for (UUID id : new HashSet<UUID>(active)) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) {
                p.removePotionEffect(PotionEffectType.GLOWING);
            }
        }
        for (UUID id : new HashSet<UUID>(busy)) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) {
                releaseLock(p);
            }
        }
        active.clear();
        busy.clear();
    }

    // =====================================================================
    // コマンド / アイテム
    // =====================================================================

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission("luminosity.use")) {
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return true;
        }
        String sub = args.length > 0 ? args[0].toLowerCase() : "";
        if (sub.equals("give")) {
            giveItem(p);
            return true;
        }
        if (sub.equals("off")) {
            unequip(p);
            return true;
        }
        if (sub.equals("use")) {
            if (args.length < 2) {
                p.sendMessage(ChatColor.GRAY + "/luminosity use <annihilate|brilliance|witness|prism|lightspeed>");
                return true;
            }
            cast(p, args[1].toLowerCase());
            return true;
        }
        // 引数なし / quick: 装備のトグル
        if (active.contains(p.getUniqueId())) {
            unequip(p);
            return true;
        }
        if (busy.contains(p.getUniqueId())) {
            return true;
        }
        giveItem(p);
        equip(p, !sub.equals("quick"));
        return true;
    }

    private void giveItem(Player p) {
        for (ItemStack it : p.getInventory().getContents()) {
            if (isItem(it)) {
                return;
            }
        }
        ItemStack it = new ItemStack(Material.END_ROD);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(ITEM_NAME);
        m.setLore(Arrays.asList(
                ChatColor.GRAY + "The Absolute Radiance",
                ChatColor.GRAY + "右クリック: Annihilate    スニーク+右クリック: Brilliance",
                ChatColor.GRAY + "左クリック(またはF): Blinding Witness",
                ChatColor.GRAY + "スニーク+左クリック(またはF): Prism",
                ChatColor.GRAY + "Qキー: Lightspeed"));
        m.addEnchant(Enchantment.DURABILITY, 1, true);
        m.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        it.setItemMeta(m);
        p.getInventory().addItem(it);
    }

    private boolean isItem(ItemStack it) {
        return it != null && it.getType() == Material.END_ROD && it.hasItemMeta()
                && ITEM_NAME.equals(it.getItemMeta().getDisplayName());
    }

    // =====================================================================
    // イベント
    // =====================================================================

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Action act = e.getAction();
        boolean right = act == Action.RIGHT_CLICK_AIR || act == Action.RIGHT_CLICK_BLOCK;
        boolean left = act == Action.LEFT_CLICK_AIR || act == Action.LEFT_CLICK_BLOCK;
        if (!right && !left) {
            return;
        }
        if (e.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player p = e.getPlayer();
        if (!isItem(p.getInventory().getItemInMainHand())) {
            return;
        }
        e.setCancelled(true);
        // 1.8 系クライアント(Eaglercraft)には F キーが無いので、左クリックにも割り当てる
        if (right) {
            cast(p, p.isSneaking() ? "brilliance" : "annihilate");
        } else {
            cast(p, p.isSneaking() ? "prism" : "witness");
        }
    }

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        // 交換前にメインハンドにあったアイテムは「オフハンドへ行く側」
        if (isItem(e.getOffHandItem()) || isItem(e.getMainHandItem())) {
            e.setCancelled(true);
            cast(p, p.isSneaking() ? "prism" : "witness");
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (isItem(e.getItemDrop().getItemStack())) {
            e.setCancelled(true);
            cast(e.getPlayer(), "lightspeed");
        }
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        if (isItem(e.getItemInHand())) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        active.remove(p.getUniqueId());
        busy.remove(p.getUniqueId());
        cooldowns.remove(p.getUniqueId());
        releaseLock(p);
        p.removePotionEffect(PotionEffectType.GLOWING);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (active.remove(p.getUniqueId())) {
            // 死亡時は光が弾けて消える
            Location l = p.getLocation().add(0, 1, 0);
            p.getWorld().spawnParticle(Particle.END_ROD, l, 120, 0.5, 0.8, 0.5, 0.35);
            p.getWorld().playSound(l, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1.5f, 0.8f);
            p.removePotionEffect(PotionEffectType.GLOWING);
        }
        busy.remove(p.getUniqueId());
    }

    // =====================================================================
    // 見た目の基本部品
    // =====================================================================

    private static Vector forwardOf(float yawDeg) {
        double y = Math.toRadians(yawDeg);
        return new Vector(-Math.sin(y), 0, Math.cos(y));
    }

    private static Vector rightOf(float yawDeg) {
        double y = Math.toRadians(yawDeg);
        return new Vector(-Math.cos(y), 0, -Math.sin(y));
    }

    /** 色つきの粒。REDSTONE は count=0 のとき offset が RGB(0〜1)になる。 */
    private static void dust(World w, Vector pos, double r, double g, double b) {
        w.spawnParticle(Particle.REDSTONE, pos.getX(), pos.getY(), pos.getZ(), 0,
                Math.max(0.004, r), Math.max(0.004, g), Math.max(0.004, b), 1.0);
    }

    private static void spark(World w, Particle type, Vector pos, int count, double spread, double speed) {
        w.spawnParticle(type, pos.getX(), pos.getY(), pos.getZ(), count, spread, spread, spread, speed);
    }

    /** center を中心に、u,v が張る平面上の円。 */
    private static void ring(World w, Vector c, Vector u, Vector v, double radius, int pts, double rot,
                             double r, double g, double b) {
        for (int i = 0; i < pts; i++) {
            double a = rot + i * (Math.PI * 2 / pts);
            Vector pos = c.clone().add(u.clone().multiply(Math.cos(a) * radius))
                    .add(v.clone().multiply(Math.sin(a) * radius));
            dust(w, pos, r, g, b);
        }
    }

    /** 星形(六芒星): 2つの正三角形。 */
    private static void hexagram(World w, Vector c, Vector u, Vector v, double radius, double rot,
                                 double r, double g, double b) {
        for (int tri = 0; tri < 2; tri++) {
            for (int e = 0; e < 3; e++) {
                double a1 = rot + tri * Math.PI / 3 + e * (Math.PI * 2 / 3);
                double a2 = a1 + Math.PI * 2 / 3;
                Vector p1 = c.clone().add(u.clone().multiply(Math.cos(a1) * radius)).add(v.clone().multiply(Math.sin(a1) * radius));
                Vector p2 = c.clone().add(u.clone().multiply(Math.cos(a2) * radius)).add(v.clone().multiply(Math.sin(a2) * radius));
                for (int k = 0; k < 4; k++) {
                    Vector pos = p1.clone().add(p2.clone().subtract(p1).multiply(k / 4.0));
                    dust(w, pos, r, g, b);
                }
            }
        }
    }

    private static void line(World w, Vector a, Vector b, double step, double r, double g, double bl) {
        Vector d = b.clone().subtract(a);
        double len = d.length();
        if (len < 0.01) {
            return;
        }
        d.normalize();
        for (double s = 0; s <= len; s += step) {
            dust(w, a.clone().add(d.clone().multiply(s)), r, g, bl);
        }
    }

    // =====================================================================
    // オーラ本体 (3tickごと)
    // =====================================================================

    private void drawAura(Player p, long t) {
        World w = p.getWorld();
        Location loc = p.getLocation();
        float yaw = loc.getYaw();
        Vector base = loc.toVector();
        Vector f = forwardOf(yaw);
        Vector b = f.clone().multiply(-1);
        Vector r = rightOf(yaw);
        Vector up = new Vector(0, 1, 0);

        double breathe = 0.5 + 0.5 * Math.sin(t * 0.06);   // 0〜1: 翼が開いたり閉じたり
        long frame = t / 3;

        // --- 背後の光の翼(8枚)・光の輪・核 ---
        Vector center = base.clone().add(new Vector(0, 1.35, 0)).add(b.clone().multiply(0.75));
        {
            // 大4枚 = X字(斜め) / 小4枚 = +字。それぞれ3枚の羽根を扇状に重ねる
            for (int i = 0; i < 8; i++) {
                boolean large = i < 4;
                double ang0 = large ? Math.toRadians(45 + 90 * i) : Math.toRadians(90 * (i - 4));
                double from = large ? 0.55 : 0.45;
                double baseLen = large ? 2.3 + 0.9 * breathe : 1.4 + 0.5 * (1 - breathe);
                Vector origin = center.clone().add(b.clone().multiply(0.12 * breathe));
                for (int fth = -1; fth <= 1; fth++) {
                    double ang = ang0 + fth * Math.toRadians(large ? 9 : 12);
                    double len = fth == 0 ? baseLen : baseLen * 0.72;
                    Vector dir = up.clone().multiply(Math.cos(ang)).add(r.clone().multiply(Math.sin(ang)));
                    Vector a0 = origin.clone().add(dir.clone().multiply(from));
                    Vector a1 = origin.clone().add(dir.clone().multiply(from + len));
                    line(w, a0, a1, 0.3, fth == 0 ? 1.0 : 0.7, fth == 0 ? 1.0 : 0.88, 1.0);
                    if (fth == 0) {
                        spark(w, Particle.END_ROD, a1, 1, 0, 0);
                    }
                }
                // 付け根の輝き
                if (frame % 4 == 0) {
                    spark(w, Particle.FIREWORKS_SPARK, origin.clone().add(up.clone().multiply(Math.cos(ang0) * from))
                            .add(r.clone().multiply(Math.sin(ang0) * from)), 1, 0.03, 0.02);
                }
            }
        }
        {
            // 束ねる光の輪(ビームのリング)と内側のSolの紋章風の輪
            ring(w, center, up, r, 1.05, 16, t * 0.05, 1.0, 1.0, 1.0);
            ring(w, center, up, r, 0.42, 8, -t * 0.09, 1.0, 0.85, 0.4);
            // 輪から外へ伸びるビーム
            for (int k = 0; k < 4; k++) {
                double a = t * 0.05 + k * Math.PI / 2;
                Vector dir = up.clone().multiply(Math.cos(a)).add(r.clone().multiply(Math.sin(a)));
                line(w, center.clone().add(dir.clone().multiply(1.05)), center.clone().add(dir.clone().multiply(1.6)),
                        0.3, 0.8, 0.9, 1.0);
            }
            // 炎をまとった核
            w.spawnParticle(Particle.FLAME, center.getX(), center.getY(), center.getZ(), 3, 0.06, 0.06, 0.06, 0.01);
            spark(w, Particle.END_ROD, center, 1, 0.05, 0);
        }

        // --- 胴の後ろのハロー(半透明の紋章) ---
        if (frame % 2 == 1) {
            Vector halo = base.clone().add(new Vector(0, 1.1, 0)).add(b.clone().multiply(0.35));
            ring(w, halo, up, r, 0.8, 12, -t * 0.03, 0.65, 0.85, 1.0);
        }

        // --- 足元の魔法陣(二重の輪と六芒星) ---
        if (frame % 2 == 0) {
            Vector g = base.clone().add(new Vector(0, 0.08, 0));
            Vector gx = new Vector(1, 0, 0);
            Vector gz = new Vector(0, 0, 1);
            ring(w, g, gx, gz, 2.1, 26, t * 0.02, 0.7, 0.88, 1.0);
            ring(w, g, gx, gz, 1.45, 18, -t * 0.03, 1.0, 1.0, 1.0);
            hexagram(w, g, gx, gz, 1.45, t * 0.03, 0.75, 0.9, 1.0);
            w.spawnParticle(Particle.SPELL_INSTANT, g.getX(), g.getY() + 0.1, g.getZ(), 4, 0.5, 0.05, 0.5, 0);
        }

        // --- 頭上の天使の輪(金) ---
        ring(w, base.clone().add(new Vector(0, 2.45, 0)), new Vector(1, 0, 0), new Vector(0, 0, 1), 0.38, 10, t * 0.08, 1.0, 0.85, 0.35);

        // --- 周回する光の剣(3本) ---
        for (int k = 0; k < 3; k++) {
            double a = t * 0.12 + k * Math.PI * 2 / 3;
            Vector c = base.clone().add(new Vector(Math.cos(a) * 1.25, 1.0 + 0.25 * Math.sin(t * 0.1 + k), Math.sin(a) * 1.25));
            line(w, c.clone().add(new Vector(0, -0.45, 0)), c.clone().add(new Vector(0, 0.45, 0)), 0.15, 1.0, 1.0, 1.0);
            spark(w, Particle.END_ROD, c.clone().add(new Vector(0, -0.5, 0)), 1, 0, 0);
        }

        // --- 数秒ごとに広がる衝撃の輪 ---
        long pulse = frame % 28;
        if (pulse < 8) {
            ring(w, base.clone().add(new Vector(0, 0.12, 0)), new Vector(1, 0, 0), new Vector(0, 0, 1),
                    1.0 + pulse * 0.45, 28, 0, 0.8, 0.93, 1.0);
        }

        // --- 立ちのぼる光の粒 ---
        for (int k = 0; k < 2; k++) {
            double a = rnd.nextDouble() * Math.PI * 2;
            double rad = 0.4 + rnd.nextDouble() * 1.5;
            w.spawnParticle(Particle.END_ROD, base.getX() + Math.cos(a) * rad, base.getY() + 0.1,
                    base.getZ() + Math.sin(a) * rad, 0, 0, 1, 0, 0.07 + rnd.nextDouble() * 0.05);
        }

        // --- 身にまとう風(らせん) ---
        for (int k = 0; k < 2; k++) {
            double a = t * 0.35 + k * Math.PI;
            double h = (t * 0.04 + k * 0.9) % 2.0;
            dust(w, base.clone().add(new Vector(Math.cos(a) * 0.85, h, Math.sin(a) * 0.85)), 0.9, 0.95, 1.0);
        }
    }

    // =====================================================================
    // 装備 / 解除
    // =====================================================================

    private void releaseLock(Player p) {
        p.removePotionEffect(PotionEffectType.SLOW);
        p.removePotionEffect(PotionEffectType.JUMP);
    }

    private void lock(Player p, int ticks, int slowLevel, boolean noJump) {
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW, ticks, slowLevel, false, false), true);
        if (noJump) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP, ticks, 128, false, false), true);
        }
    }

    private void unequip(Player p) {
        if (!active.remove(p.getUniqueId())) {
            p.sendMessage(ChatColor.GRAY + "Luminosity は装備されていません。");
            return;
        }
        p.removePotionEffect(PotionEffectType.GLOWING);
        Location l = p.getLocation().add(0, 1, 0);
        p.getWorld().spawnParticle(Particle.END_ROD, l, 60, 0.4, 0.8, 0.4, 0.15);
        p.getWorld().playSound(l, Sound.ENTITY_FIREWORK_TWINKLE, 1f, 1.2f);
        p.sendMessage(ChatColor.GRAY + "Luminosity を外しました。");
    }

    /** 光の剣(切っ先が下)を粒で描く。tip = 切っ先の位置。 */
    private void drawSword(World w, Vector tip, Vector right, double glow) {
        for (double s = 0; s <= 2.4; s += 0.2) {
            Vector pos = tip.clone().add(new Vector(0, s, 0));
            dust(w, pos, 1.0, 1.0, 1.0);
            if (((int) (s * 5)) % 3 == 0) {
                spark(w, Particle.END_ROD, pos, 1, 0.02, 0);
            }
        }
        Vector guard = tip.clone().add(new Vector(0, 2.4, 0));
        for (double s = -0.5; s <= 0.5; s += 0.17) {
            dust(w, guard.clone().add(right.clone().multiply(s)), 1.0, 0.9, 0.5);
        }
        for (double s = 0; s <= 0.7; s += 0.17) {
            dust(w, guard.clone().add(new Vector(0, 0.1 + s, 0)), 0.7, 0.85, 1.0);
        }
        spark(w, Particle.END_ROD, guard.clone().add(new Vector(0, 0.8, 0)), 1, 0.15 * glow, 0.01);
    }

    private void equip(final Player p, final boolean full) {
        final UUID id = p.getUniqueId();
        busy.add(id);
        lock(p, 200, 6, true);
        final World w = p.getWorld();
        if (full) {
            w.playSound(p.getLocation(), Sound.BLOCK_PORTAL_AMBIENT, 2f, 0.6f);
        }
        new BukkitRunnable() {
            int n = full ? 0 : 100;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    busy.remove(id);
                    cancel();
                    return;
                }
                Location loc = p.getLocation();
                Vector base = loc.toVector();
                Vector right = rightOf(loc.getYaw());
                Vector starPos = base.clone().add(new Vector(0, 7.5, 0));

                if (n == 0) {
                    p.sendTitle(ChatColor.WHITE + "" + ChatColor.BOLD + "THE ABSOLUTE RADIANCE",
                            ChatColor.GRAY + "神は自分の創造物を恥じていると叫んでいる", 10, 40, 15);
                } else if (n == 40) {
                    p.sendTitle("", ChatColor.WHITE + "" + ChatColor.BOLD + "WELL. YOU FINALLY REACHED ME.", 3, 22, 3);
                    w.playSound(loc, Sound.BLOCK_NOTE_CHIME, 2f, 0.5f);
                } else if (n == 62) {
                    p.sendTitle("", ChatColor.WHITE + "" + ChatColor.BOLD + "NOW, DON'T BE AFRAID OF THE DARK.", 3, 22, 3);
                    w.playSound(loc, Sound.BLOCK_NOTE_CHIME, 2f, 0.7f);
                } else if (n == 84) {
                    p.sendTitle("", ChatColor.WHITE + "" + ChatColor.BOLD + "AS LONG AS YOU'RE WITH ME...", 3, 14, 6);
                    w.playSound(loc, Sound.BLOCK_NOTE_CHIME, 2f, 1.0f);
                }

                // 星(収束する渦)
                if (n < 100) {
                    double grow = Math.min(1.0, n / 40.0);
                    spark(w, Particle.END_ROD, starPos, 2, 0.15 * grow, 0.02);
                    for (int k = 0; k < 4; k++) {
                        double a = n * 0.45 + k * Math.PI / 2;
                        double rad = 4.0 * (1 - Math.min(1.0, n / 98.0)) + 0.4;
                        double h = Math.sin(n * 0.2 + k) * 1.2;
                        dust(w, starPos.clone().add(new Vector(Math.cos(a) * rad, h, Math.sin(a) * rad)), 0.85, 0.92, 1.0);
                    }
                    // 周囲から降る光線(だんだん増える)
                    int beams = n / 14;
                    for (int k = 0; k < beams; k++) {
                        double a = rnd.nextDouble() * Math.PI * 2;
                        double rad = 1.5 + rnd.nextDouble() * 5.0;
                        Vector top = base.clone().add(new Vector(Math.cos(a) * rad, 0, Math.sin(a) * rad));
                        for (double y = 0; y < 8; y += 1.0) {
                            spark(w, Particle.END_ROD, top.clone().add(new Vector(0, y, 0)), 1, 0, 0);
                        }
                    }
                }

                // 剣: 空に浮かび、手を下ろすと落ちてくる
                if (n >= 36 && n < 112) {
                    double y;
                    if (n < 100) {
                        y = 6.5 + Math.sin(n * 0.15) * 0.25;
                    } else {
                        double k = (n - 100) / 12.0;
                        y = 6.5 + (1.0 - 6.5) * (k * k);
                    }
                    drawSword(w, base.clone().add(new Vector(0, y, 0)), right, 1.0);
                }

                // 光の爆発
                if (n == 100) {
                    w.playSound(loc, Sound.ENTITY_LIGHTNING_THUNDER, 3f, 1.6f);
                    spark(w, Particle.END_ROD, base.clone().add(new Vector(0, 6.5, 0)), 80, 0.5, 0.25);
                }

                // 装備: 剣が体に入る
                if (n == 112) {
                    active.add(id);
                    w.playSound(loc, Sound.BLOCK_END_GATEWAY_SPAWN, 3f, 1.4f);
                    w.playSound(loc, Sound.ENTITY_FIREWORK_LARGE_BLAST, 3f, 0.7f);
                    spark(w, Particle.END_ROD, base.clone().add(new Vector(0, 1.2, 0)), 200, 0.4, 0.5);
                    spark(w, Particle.FIREWORKS_SPARK, base.clone().add(new Vector(0, 1.2, 0)), 80, 0.4, 0.4);
                    p.sendMessage(ChatColor.WHITE + "" + ChatColor.BOLD + "Luminosity - The Absolute Radiance -");
                    p.sendMessage(ChatColor.GRAY + "右クリック Annihilate / Shift+右クリック Brilliance / 左クリック Blinding Witness / Shift+左クリック Prism / Q Lightspeed");
                    if (full) {
                        plugin.getServer().broadcastMessage(ChatColor.AQUA + "[Global]: " + ChatColor.WHITE
                                + "The Blinding Light has devoured " + ChatColor.AQUA + p.getName());
                    }
                }

                // アフターマス: 淡い青の衝撃波と、マップ中に漂う粒
                if (n >= 112 && n < 150) {
                    int k = n - 112;
                    double r1 = 1.0 + k * 0.28;
                    double r2 = 0.5 + k * 0.2;
                    Vector g = base.clone().add(new Vector(0, 0.15, 0));
                    Vector gx = new Vector(1, 0, 0);
                    Vector gz = new Vector(0, 0, 1);
                    ring(w, g, gx, gz, r1, 40, 0, 0.7, 0.9, 1.0);
                    ring(w, g, gx, gz, r2, 28, 0, 0.85, 0.95, 1.0);
                    for (int i = 0; i < 6; i++) {
                        double a = rnd.nextDouble() * Math.PI * 2;
                        double rad = rnd.nextDouble() * 14;
                        spark(w, Particle.END_ROD, base.clone().add(new Vector(Math.cos(a) * rad, rnd.nextDouble() * 5, Math.sin(a) * rad)), 1, 0, 0);
                    }
                }

                if (n >= 150) {
                    busy.remove(id);
                    releaseLock(p);
                    cancel();
                    return;
                }
                n++;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    // =====================================================================
    // 技
    // =====================================================================

    private boolean ready(Player p, String skill, int cdTicks) {
        Map<String, Long> m = cooldowns.get(p.getUniqueId());
        if (m == null) {
            m = new HashMap<String, Long>();
            cooldowns.put(p.getUniqueId(), m);
        }
        long now = System.currentTimeMillis();
        Long until = m.get(skill);
        if (until != null && until > now) {
            double sec = (until - now) / 1000.0;
            p.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                    new net.md_5.bungee.api.chat.TextComponent(ChatColor.GRAY + skill + " あと " + String.format("%.1f", sec) + " 秒"));
            return false;
        }
        m.put(skill, now + cdTicks * 50L);
        return true;
    }

    private void cast(Player p, String skill) {
        if (!active.contains(p.getUniqueId())) {
            p.sendMessage(ChatColor.GRAY + "先に /luminosity で Luminosity を装備してください。");
            return;
        }
        if (busy.contains(p.getUniqueId())) {
            return;
        }
        if (skill.equals("annihilate")) {
            if (ready(p, "Annihilate", CD_ANNIHILATE)) {
                annihilate(p);
            }
        } else if (skill.equals("brilliance")) {
            if (ready(p, "Brilliance", CD_BRILLIANCE)) {
                brilliance(p);
            }
        } else if (skill.equals("witness")) {
            if (ready(p, "Blinding Witness", CD_WITNESS)) {
                blindingWitness(p);
            }
        } else if (skill.equals("prism")) {
            if (ready(p, "Prism", CD_PRISM)) {
                prism(p);
            }
        } else if (skill.equals("lightspeed")) {
            if (ready(p, "Lightspeed", CD_LIGHTSPEED)) {
                lightspeed(p);
            }
        } else {
            p.sendMessage(ChatColor.GRAY + "技名: annihilate / brilliance / witness / prism / lightspeed");
        }
    }

    private boolean canHit(Player caster, Entity e) {
        if (e == caster || !(e instanceof LivingEntity) || e instanceof ArmorStand) {
            return false;
        }
        if (e instanceof Player) {
            GameMode gm = ((Player) e).getGameMode();
            return gm != GameMode.CREATIVE && gm != GameMode.SPECTATOR;
        }
        return true;
    }

    private void finish(final Player p, final int afterTicks) {
        new BukkitRunnable() {
            @Override
            public void run() {
                busy.remove(p.getUniqueId());
                releaseLock(p);
            }
        }.runTaskLater(plugin, afterTicks);
    }

    // ---- [E] Annihilate: 槍で目の前を素早く斬る ----
    private void annihilate(final Player p) {
        final UUID id = p.getUniqueId();
        busy.add(id);
        lock(p, WINDUP_ANNIHILATE + 10, 2, false);
        final World w = p.getWorld();
        w.playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_KNOCKBACK, 1f, 1.6f);
        new BukkitRunnable() {
            int n = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    busy.remove(id);
                    cancel();
                    return;
                }
                Location eye = p.getEyeLocation();
                Vector f = forwardOf(eye.getYaw());
                Vector r = rightOf(eye.getYaw());
                Vector base = p.getLocation().toVector().add(new Vector(0, 1.1, 0));
                if (n < WINDUP_ANNIHILATE) {
                    // 槍を構える(右後ろに光が集まる)
                    Vector tip = base.clone().add(r.clone().multiply(-0.5)).add(f.clone().multiply(-0.4));
                    line(w, tip, tip.clone().add(f.clone().multiply(1.6)).add(new Vector(0, 0.2, 0)), 0.25, 0.9, 0.95, 1.0);
                    spark(w, Particle.END_ROD, tip, 1, 0.05, 0);
                } else {
                    int k = n - WINDUP_ANNIHILATE;     // 0..3 : 斜めに薙ぎ払う
                    if (k == 0) {
                        w.playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.5f, 0.8f);
                        w.playSound(p.getLocation(), Sound.ENTITY_FIREWORK_LARGE_BLAST, 1f, 1.8f);
                        for (Entity e : w.getNearbyEntities(p.getLocation(), 5, 3, 5)) {
                            if (!canHit(p, e)) {
                                continue;
                            }
                            Vector to = e.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
                            if (to.lengthSquared() < 0.01 || to.clone().normalize().dot(f) > 0.35) {
                                ((LivingEntity) e).damage(DMG_ANNIHILATE, p);
                                e.setVelocity(f.clone().multiply(0.7).setY(0.25));
                            }
                        }
                    }
                    double from = -70 + k * 35, to = from + 35;
                    for (double a = from; a <= to; a += 7) {
                        double rad = Math.toRadians(a);
                        Vector dir = f.clone().multiply(Math.cos(rad)).add(r.clone().multiply(-Math.sin(rad)));
                        for (double d = 1.2; d <= 4.8; d += 0.6) {
                            Vector pos = base.clone().add(dir.clone().multiply(d)).add(new Vector(0, (a - from) * 0.01 - 0.1, 0));
                            dust(w, pos, 1.0, 1.0, 1.0);
                            if (d > 4.0) {
                                spark(w, Particle.END_ROD, pos, 1, 0, 0);
                            }
                        }
                    }
                    if (k >= 3) {
                        finish(p, 4);
                        cancel();
                        return;
                    }
                }
                n++;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    // ---- [F] Blinding Witness: 槍を剣に変え、自分を中心に円形に斬る ----
    private void blindingWitness(final Player p) {
        final UUID id = p.getUniqueId();
        busy.add(id);
        lock(p, WINDUP_WITNESS + 14, 4, false);
        final World w = p.getWorld();
        w.playSound(p.getLocation(), Sound.ENTITY_ILLUSION_ILLAGER_PREPARE_MIRROR, 2f, 1.2f);
        new BukkitRunnable() {
            int n = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    busy.remove(id);
                    cancel();
                    return;
                }
                Vector base = p.getLocation().toVector();
                Vector gx = new Vector(1, 0, 0);
                Vector gz = new Vector(0, 0, 1);
                Vector waist = base.clone().add(new Vector(0, 1.0, 0));
                if (n < WINDUP_WITNESS) {
                    double k = n / (double) WINDUP_WITNESS;
                    // 光が自分に収束し、足元の陣が輝く
                    ring(w, base.clone().add(new Vector(0, 0.1, 0)), gx, gz, 6.0 * (1 - k) + 0.8, 30, n * 0.2, 0.8, 0.92, 1.0);
                    ring(w, base.clone().add(new Vector(0, 0.1, 0)), gx, gz, 2.2, 20, -n * 0.1, 1.0, 1.0, 1.0);
                    for (int i = 0; i < 3; i++) {
                        double a = rnd.nextDouble() * Math.PI * 2;
                        double rad = 3 + rnd.nextDouble() * 3;
                        w.spawnParticle(Particle.END_ROD, base.getX() + Math.cos(a) * rad, base.getY() + 0.3 + rnd.nextDouble() * 1.5,
                                base.getZ() + Math.sin(a) * rad, 0, -Math.cos(a), 0, -Math.sin(a), 0.25);
                    }
                    if (n % 10 == 0) {
                        w.playSound(p.getLocation(), Sound.BLOCK_NOTE_CHIME, 1.5f, 0.6f + (float) k * 1.2f);
                    }
                    // 構えた剣(頭上)
                    Vector r = rightOf(p.getLocation().getYaw());
                    Vector hand = waist.clone().add(r.clone().multiply(0.6));
                    line(w, hand, hand.clone().add(new Vector(0, 1.6 + k, 0)), 0.2, 1.0, 1.0, 1.0);
                } else {
                    int k = n - WINDUP_WITNESS;        // 0..6: 円が広がる
                    if (k == 0) {
                        w.playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2f, 0.6f);
                        w.playSound(p.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 1.2f, 1.6f);
                        for (Entity e : w.getNearbyEntities(p.getLocation(), 6.5, 3, 6.5)) {
                            if (canHit(p, e)) {
                                ((LivingEntity) e).damage(DMG_WITNESS, p);
                                Vector away = e.getLocation().toVector().subtract(base).setY(0);
                                if (away.lengthSquared() > 0.01) {
                                    e.setVelocity(away.normalize().multiply(1.1).setY(0.4));
                                }
                            }
                        }
                    }
                    double rad = 0.8 + k * 0.9;
                    ring(w, waist, gx, gz, rad, 48, k * 0.3, 1.0, 1.0, 1.0);
                    ring(w, waist.clone().add(new Vector(0, 0.25, 0)), gx, gz, rad * 0.97, 40, 0, 0.7, 0.88, 1.0);
                    for (int i = 0; i < 16; i++) {
                        double a = i * Math.PI / 8 + k;
                        spark(w, Particle.END_ROD, waist.clone().add(new Vector(Math.cos(a) * rad, 0, Math.sin(a) * rad)), 1, 0, 0);
                    }
                    if (k >= 6) {
                        finish(p, 2);
                        cancel();
                        return;
                    }
                }
                n++;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    // ---- [T] Prism: 槍を掲げ、周囲にプリズムを降らせる ----
    private void prism(final Player p) {
        final UUID id = p.getUniqueId();
        busy.add(id);
        lock(p, WINDUP_PRISM + 50, 3, false);
        final World w = p.getWorld();
        w.playSound(p.getLocation(), Sound.ENTITY_ILLUSION_ILLAGER_PREPARE_MIRROR, 2f, 1.6f);
        new BukkitRunnable() {
            int n = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    busy.remove(id);
                    cancel();
                    return;
                }
                Vector base = p.getLocation().toVector();
                if (n < WINDUP_PRISM) {
                    // 槍を高く掲げる
                    Vector top = base.clone().add(new Vector(0, 2.2, 0));
                    line(w, base.clone().add(new Vector(0, 1.0, 0)), top.clone().add(new Vector(0, 1.2, 0)), 0.25, 1.0, 1.0, 1.0);
                    spark(w, Particle.END_ROD, top.clone().add(new Vector(0, 1.2, 0)), 2, 0.2, 0.02);
                    ring(w, top.clone().add(new Vector(0, 1.4, 0)), new Vector(1, 0, 0), new Vector(0, 0, 1),
                            0.8 + 0.5 * Math.sin(n * 0.3), 12, n * 0.3, 0.7, 0.9, 1.0);
                } else if (n == WINDUP_PRISM) {
                    // 降らせ始める
                    final int count = 14;
                    for (int i = 0; i < count; i++) {
                        final int delay = i * 2;
                        double a = rnd.nextDouble() * Math.PI * 2;
                        double rad = 2.0 + rnd.nextDouble() * 7.0;
                        final Location target = p.getLocation().add(Math.cos(a) * rad, 0, Math.sin(a) * rad);
                        dropPrism(p, target, delay);
                    }
                    finish(p, 38);
                    cancel();
                    return;
                }
                n++;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private void dropPrism(final Player caster, final Location target, int delayTicks) {
        final World w = target.getWorld();
        // 地面の高さ
        Location ground = target.clone();
        ground.setY(w.getHighestBlockYAt(target) + 0.1);
        if (Math.abs(ground.getY() - target.getY()) > 6) {
            ground.setY(target.getY() + 0.1);
        }
        final Vector g = ground.toVector();
        new BukkitRunnable() {
            int n = 0;

            @Override
            public void run() {
                // 予告の輪(10tick)→ 落下(4tick)→ 着弾
                if (n < 10) {
                    ring(w, g, new Vector(1, 0, 0), new Vector(0, 0, 1), 1.9 * (1 - n / 12.0) + 0.3, 14, n * 0.3, 0.7, 0.9, 1.0);
                } else if (n < 14) {
                    double k = (n - 10) / 4.0;
                    double y = 12 * (1 - k);
                    Vector c = g.clone().add(new Vector(0, y + 1.0, 0));
                    // プリズム(縦長のひし形)
                    Vector[] pts = new Vector[]{
                        c.clone().add(new Vector(0, 1.0, 0)), c.clone().add(new Vector(0.4, 0, 0)),
                        c.clone().add(new Vector(0, -1.0, 0)), c.clone().add(new Vector(-0.4, 0, 0)),
                        c.clone().add(new Vector(0, 0, 0.4)), c.clone().add(new Vector(0, 0, -0.4))};
                    line(w, pts[0], pts[1], 0.2, 0.85, 0.95, 1.0);
                    line(w, pts[1], pts[2], 0.2, 0.85, 0.95, 1.0);
                    line(w, pts[2], pts[3], 0.2, 0.85, 0.95, 1.0);
                    line(w, pts[3], pts[0], 0.2, 0.85, 0.95, 1.0);
                    line(w, pts[0], pts[4], 0.2, 1.0, 1.0, 1.0);
                    line(w, pts[4], pts[2], 0.2, 1.0, 1.0, 1.0);
                    line(w, pts[2], pts[5], 0.2, 1.0, 1.0, 1.0);
                    line(w, pts[5], pts[0], 0.2, 1.0, 1.0, 1.0);
                    // 尾
                    for (double yy = c.getY() + 1; yy < c.getY() + 6; yy += 1.0) {
                        spark(w, Particle.END_ROD, new Vector(g.getX(), yy, g.getZ()), 1, 0.05, 0);
                    }
                } else {
                    w.playSound(target, Sound.BLOCK_GLASS_BREAK, 1.5f, 1.3f);
                    w.playSound(target, Sound.ENTITY_FIREWORK_LARGE_BLAST, 1f, 1.5f);
                    spark(w, Particle.END_ROD, g.clone().add(new Vector(0, 0.6, 0)), 40, 0.5, 0.25);
                    spark(w, Particle.FIREWORKS_SPARK, g.clone().add(new Vector(0, 0.4, 0)), 20, 0.3, 0.2);
                    ring(w, g.clone().add(new Vector(0, 0.2, 0)), new Vector(1, 0, 0), new Vector(0, 0, 1), 2.0, 20, 0, 1.0, 1.0, 1.0);
                    for (Entity e : w.getNearbyEntities(ground, 2.2, 2.5, 2.2)) {
                        if (canHit(caster, e)) {
                            ((LivingEntity) e).damage(DMG_PRISM, caster);
                            e.setVelocity(new Vector(0, 0.5, 0));
                        }
                    }
                    cancel();
                    return;
                }
                n++;
            }
        }.runTaskTimer(plugin, 1L + delayTicks, 1L);
    }

    // ---- [Q] Lightspeed: 消えて、進行方向に現れる ----
    private void lightspeed(Player p) {
        World w = p.getWorld();
        Location start = p.getLocation();
        Vector dir = start.getDirection().clone();
        if (dir.lengthSquared() < 0.01) {
            return;
        }
        dir.normalize();
        Location last = start.clone();
        for (double d = 0.5; d <= LIGHTSPEED_DISTANCE; d += 0.5) {
            Location test = start.clone().add(dir.clone().multiply(d));
            Block feet = test.getBlock();
            Block head = test.clone().add(0, 1, 0).getBlock();
            if (feet.getType().isSolid() || head.getType().isSolid()) {
                break;
            }
            last = test;
        }
        // 軌跡の光
        Vector a = start.toVector().add(new Vector(0, 1, 0));
        Vector b = last.toVector().add(new Vector(0, 1, 0));
        line(w, a, b, 0.4, 1.0, 1.0, 1.0);
        line(w, a.clone().add(new Vector(0, 0.4, 0)), b.clone().add(new Vector(0, 0.4, 0)), 0.5, 0.7, 0.9, 1.0);
        spark(w, Particle.END_ROD, a, 40, 0.3, 0.2);
        w.playSound(start, Sound.ENTITY_ENDERMEN_TELEPORT, 1.2f, 1.8f);
        last.setYaw(start.getYaw());
        last.setPitch(start.getPitch());
        p.teleport(last);
        p.setFallDistance(0);
        spark(w, Particle.END_ROD, b, 40, 0.3, 0.2);
        spark(w, Particle.FIREWORKS_SPARK, b, 15, 0.2, 0.15);
        w.playSound(last, Sound.ENTITY_FIREWORK_TWINKLE, 1.2f, 1.4f);
    }

    // ---- [R] Brilliance: 槍を叩きつけ、前方に光の柱を立てる ----
    private void brilliance(final Player p) {
        final UUID id = p.getUniqueId();
        busy.add(id);
        lock(p, WINDUP_BRILLIANCE + 40, 6, true);
        final World w = p.getWorld();
        w.playSound(p.getLocation(), Sound.BLOCK_PORTAL_AMBIENT, 3f, 0.5f);
        new BukkitRunnable() {
            int n = 0;
            Vector pillar = null;
            Location pillarLoc = null;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    busy.remove(id);
                    cancel();
                    return;
                }
                Location loc = p.getLocation();
                Vector base = loc.toVector();
                Vector gx = new Vector(1, 0, 0);
                Vector gz = new Vector(0, 0, 1);
                if (n < WINDUP_BRILLIANCE) {
                    double k = n / (double) WINDUP_BRILLIANCE;
                    // 足元の紋章が輝き、大きくなる
                    double rad = 2.1 + 3.0 * k;
                    Vector g = base.clone().add(new Vector(0, 0.1, 0));
                    ring(w, g, gx, gz, rad, 36, n * 0.05, 1.0, 1.0, 1.0);
                    ring(w, g, gx, gz, rad * 0.65, 26, -n * 0.07, 0.7, 0.9, 1.0);
                    hexagram(w, g, gx, gz, rad * 0.65, n * 0.05, 0.85, 0.95, 1.0);
                    // 槍を掲げて光を溜める
                    Vector top = base.clone().add(new Vector(0, 3.0, 0));
                    line(w, base.clone().add(new Vector(0, 1.0, 0)), top, 0.25, 1.0, 1.0, 1.0);
                    for (int i = 0; i < 4; i++) {
                        double a = rnd.nextDouble() * Math.PI * 2;
                        double rr = rad * rnd.nextDouble();
                        w.spawnParticle(Particle.END_ROD, base.getX() + Math.cos(a) * rr, base.getY() + 0.1,
                                base.getZ() + Math.sin(a) * rr, 0, 0, 1, 0, 0.1 + 0.2 * k);
                    }
                    spark(w, Particle.END_ROD, top, 1 + (int) (k * 4), 0.2 + 0.3 * k, 0.03);
                    if (n % 12 == 0) {
                        w.playSound(loc, Sound.BLOCK_NOTE_CHIME, 2f, 0.5f + (float) k * 1.4f);
                    }
                } else {
                    int k = n - WINDUP_BRILLIANCE;
                    if (k == 0) {
                        // 叩きつけ: 目の前に光の柱
                        Vector f = forwardOf(loc.getYaw());
                        pillarLoc = loc.clone().add(f.clone().multiply(6));
                        pillarLoc.setY(w.getHighestBlockYAt(pillarLoc) > 0 && Math.abs(w.getHighestBlockYAt(pillarLoc) - loc.getY()) < 8
                                ? w.getHighestBlockYAt(pillarLoc) : loc.getY());
                        pillar = pillarLoc.toVector();
                        w.playSound(pillarLoc, Sound.ENTITY_LIGHTNING_THUNDER, 4f, 1.4f);
                        w.playSound(pillarLoc, Sound.BLOCK_END_GATEWAY_SPAWN, 4f, 1.8f);
                        w.playSound(pillarLoc, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.8f);
                        spark(w, Particle.EXPLOSION_LARGE, pillar.clone().add(new Vector(0, 0.5, 0)), 3, 1.5, 0);
                        spark(w, Particle.END_ROD, pillar.clone().add(new Vector(0, 1, 0)), 200, 1.2, 0.5);
                    }
                    if (pillar != null) {
                        // 柱(縦に伸びる光)
                        for (double y = 0; y < 40; y += 1.5) {
                            for (int i = 0; i < 8; i++) {
                                double a = i * Math.PI / 4 + k * 0.4;
                                double rad = 2.6 - Math.min(1.5, k * 0.04);
                                Vector pos = pillar.clone().add(new Vector(Math.cos(a) * rad, y, Math.sin(a) * rad));
                                dust(w, pos, 1.0, 1.0, 1.0);
                            }
                            w.spawnParticle(Particle.END_ROD, pillar.getX(), pillar.getY() + y, pillar.getZ(), 1, 1.2, 0, 1.2, 0.02);
                        }
                        ring(w, pillar.clone().add(new Vector(0, 0.15, 0)), gx, gz, 3.4 + k * 0.2, 36, 0, 0.7, 0.9, 1.0);
                        // 4回に分けてダメージ(合計 DMG_BRILLIANCE)
                        if (k % 5 == 0 && k < 20) {
                            for (Entity e : w.getNearbyEntities(pillarLoc.clone().add(0, 8, 0), 3.8, 12, 3.8)) {
                                if (canHit(p, e)) {
                                    ((LivingEntity) e).damage(DMG_BRILLIANCE / 4.0, p);
                                    e.setVelocity(new Vector(0, 0.6, 0));
                                }
                            }
                        }
                    }
                    if (k >= 30) {
                        busy.remove(id);
                        releaseLock(p);
                        cancel();
                        return;
                    }
                }
                n++;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }
}

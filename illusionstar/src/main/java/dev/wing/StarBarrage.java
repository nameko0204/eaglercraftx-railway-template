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
    private static final int MAX_AGE = 100;            // 星の寿命(tick)
    private static final int LAUNCH_TICKS = 8;         // 上に昇って散る時間(追尾前)
    private static final double TURN_START = 0.14D;    // 追尾の曲がりやすさ(初期)
    private static final double TURN_MAX = 0.35D;      // 追尾の曲がりやすさ(最大)
    private static final double SPEED_MAX = 1.0D;      // 星の最高速度(ブロック/tick)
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

            double turn = Math.min(TURN_MAX, TURN_START + (age - LAUNCH_TICKS) * 0.01D);
            Vector next = dir.clone().multiply(1.0D - turn).add(aim.multiply(turn));
            if (next.lengthSquared() < 1.0E-6D) {
                next = aim;
            }
            dir = next.normalize();

            double speed = Math.min(SPEED_MAX, 0.5D + (age - LAUNCH_TICKS) * 0.04D);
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
            for (int i = 0; i < 3; i++) {
                Location l = pos.clone().add(
                        (random.nextDouble() - 0.5D) * 0.25D,
                        (random.nextDouble() - 0.5D) * 0.25D,
                        (random.nextDouble() - 0.5D) * 0.25D);
                w.spawnParticle(Particle.REDSTONE, l, 0, 0.2D, 0.5D, 1.0D, 1.0D);
            }
            w.spawnParticle(Particle.FIREWORKS_SPARK, pos, 1, 0, 0, 0, 0);
        }

        private void hit() {
            World w = pos.getWorld();
            target.damage(DAMAGE, owner);
            w.spawnParticle(Particle.FIREWORKS_SPARK, pos, 12, 0.3D, 0.3D, 0.3D, 0.05D);
            w.playSound(pos, Sound.ENTITY_FIREWORK_BLAST, 1.0f, 1.4f);
        }

        private void fizzle() {
            pos.getWorld().spawnParticle(Particle.FIREWORKS_SPARK, pos, 6, 0.2D, 0.2D, 0.2D, 0.02D);
        }
    }
}

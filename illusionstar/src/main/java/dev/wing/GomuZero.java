package dev.wing;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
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
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * ゴム・零式。
 * 持っている人にゲージがつき、攻撃すると溜まる。満タンで右クリックすると発動。
 * 1) 球を前に飛ばす 2) 当たった相手はその場で固まる
 * 3) 発動者が背後へ回り、0.5ブロック前後を10回高速で往復 4) 音声 5) ハート9個分のダメージ
 * 6) 発動者は攻撃弱体(最大)を受ける。
 */
public class GomuZero implements CommandExecutor, Listener {

    // ---- 調整用 ----
    private static final int GAUGE_MAX = 100;            // ゲージの最大値
    private static final int GAUGE_PER_HIT = 10;         // 攻撃1回で溜まる量
    private static final double BALL_SPEED = 1.2;        // 球の速さ(ブロック/tick)
    private static final double BALL_RANGE = 30.0;       // 球の射程
    private static final double BALL_HIT_RADIUS = 1.3;   // 球の当たり判定
    private static final int FREEZE_MAX_TICKS = 100;     // 固まる最長時間(安全装置)
    private static final double BEHIND_DISTANCE = 1.5;   // 背後に回る距離
    private static final double SHAKE = 0.5;             // 前後に動かす幅
    private static final int SHAKE_COUNT = 10;           // 往復回数
    private static final int SHAKE_STEP_TICKS = 1;       // 1回の前/後ろにかける tick
    private static final double DAMAGE = 18.0;           // ハート9個分
    private static final int WEAK_LEVEL = 9;             // 攻撃弱体のレベル(amplifier)。大きいほど弱い
    private static final int WEAK_TICKS = 20 * 15;       // 攻撃弱体の時間
    private static final String VOICE_SOUND = "gomu.zero"; // 後で届く音声(リソースパックの sounds.json に登録)
    private static final String KILL_MESSAGE = "%s はゴム・零式で吹き飛ばされた！"; // 倒したときの表示

    private static final String ITEM_NAME = ChatColor.RED + "ゴム・零式";

    private final JavaPlugin plugin;
    private final Map<UUID, Integer> gauge = new HashMap<UUID, Integer>();
    private final Set<UUID> busy = new HashSet<UUID>();   // 技の最中の発動者

    public GomuZero(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    // ---- /gomu ----
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        Player p = (Player) sender;
        p.getInventory().addItem(createItem());
        p.sendMessage(ChatColor.RED + "ゴム・零式を受け取りました。持って攻撃するとゲージが溜まり、満タンで右クリックで発動します。");
        return true;
    }

    private ItemStack createItem() {
        ItemStack it = new ItemStack(Material.SLIME_BALL);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(ITEM_NAME);
        m.setLore(Arrays.asList(ChatColor.GRAY + "攻撃でゲージが溜まる", ChatColor.GRAY + "満タンで右クリック"));
        m.addEnchant(Enchantment.DURABILITY, 1, true);
        m.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        it.setItemMeta(m);
        return it;
    }

    private boolean isItem(ItemStack it) {
        return it != null && it.getType() == Material.SLIME_BALL && it.hasItemMeta()
                && ITEM_NAME.equals(it.getItemMeta().getDisplayName());
    }

    // ---- ゲージ ----
    @EventHandler
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player)) {
            return;
        }
        Player p = (Player) e.getDamager();
        if (!isItem(p.getInventory().getItemInMainHand()) || busy.contains(p.getUniqueId())) {
            return;
        }
        int g = Math.min(GAUGE_MAX, get(p) + GAUGE_PER_HIT);
        gauge.put(p.getUniqueId(), g);
        showGauge(p, g);
        if (g >= GAUGE_MAX) {
            p.sendMessage(ChatColor.RED + "ゲージ満タン！右クリックで発動");
            p.playSound(p.getLocation(), Sound.BLOCK_NOTE_PLING, 1f, 2f);
        }
    }

    private int get(Player p) {
        Integer g = gauge.get(p.getUniqueId());
        return g == null ? 0 : g;
    }

    /** 経験値バーをゲージとして使う。 */
    private void showGauge(Player p, int g) {
        p.setExp(Math.max(0f, Math.min(0.999f, g / (float) GAUGE_MAX)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        busy.remove(e.getPlayer().getUniqueId());
    }

    // ---- 発動 ----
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
        if (get(p) < GAUGE_MAX) {
            p.sendMessage(ChatColor.GRAY + "ゲージ " + get(p) + "/" + GAUGE_MAX);
            return;
        }
        gauge.put(p.getUniqueId(), 0);
        p.setExp(0f);
        busy.add(p.getUniqueId());
        launchBall(p);
    }

    /** 1) 球を前へ。 */
    private void launchBall(final Player owner) {
        final Vector dir = owner.getEyeLocation().getDirection().normalize();
        final Location pos = owner.getEyeLocation().add(dir.clone().multiply(1.0));
        owner.getWorld().playSound(owner.getLocation(), Sound.ENTITY_SLIME_JUMP, 1f, 0.6f);
        new BukkitRunnable() {
            double travelled = 0;

            @Override
            public void run() {
                if (!owner.isOnline()) {
                    finish(owner);
                    cancel();
                    return;
                }
                pos.add(dir.clone().multiply(BALL_SPEED));
                travelled += BALL_SPEED;
                pos.getWorld().spawnParticle(org.bukkit.Particle.SLIME, pos, 6, 0.2, 0.2, 0.2, 0);
                LivingEntity hit = null;
                for (Entity en : pos.getWorld().getNearbyEntities(pos, BALL_HIT_RADIUS, BALL_HIT_RADIUS, BALL_HIT_RADIUS)) {
                    if (en instanceof LivingEntity && !en.equals(owner) && !en.isDead()) {
                        hit = (LivingEntity) en;
                        break;
                    }
                }
                if (hit != null) {
                    cancel();
                    freezeAndStrike(owner, hit);
                } else if (travelled > BALL_RANGE || pos.getBlock().getType().isSolid()) {
                    cancel();
                    finish(owner);
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void finish(Player owner) {
        busy.remove(owner.getUniqueId());
    }

    /** 2)〜6) 固める → 背後 → 前後 → 音声 → ダメージ → 弱体。 */
    private void freezeAndStrike(final Player owner, final LivingEntity target) {
        final Location frozen = target.getLocation().clone();
        final boolean[] frozenOn = {true};

        // 固める(その場に固定)
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!frozenOn[0] || target.isDead() || t++ > FREEZE_MAX_TICKS) {
                    cancel();
                    return;
                }
                Location l = target.getLocation();
                frozen.setYaw(l.getYaw());
                frozen.setPitch(l.getPitch());
                target.setVelocity(new Vector(0, 0, 0));
                target.teleport(frozen);
            }
        }.runTaskTimer(plugin, 0L, 1L);

        // 発動者を背後へ
        Vector facing = frozen.getDirection().setY(0);
        if (facing.lengthSquared() < 1.0E-6) {
            facing = new Vector(0, 0, 1);
        }
        final Vector fwd = facing.normalize();
        final Location behind = frozen.clone().subtract(fwd.clone().multiply(BEHIND_DISTANCE));
        behind.setYaw(frozen.getYaw());
        behind.setPitch(0f);
        owner.teleport(behind);
        owner.getWorld().playSound(behind, Sound.ENTITY_ENDERMEN_TELEPORT, 1f, 1.5f);

        // 前後 SHAKE_COUNT 回
        new BukkitRunnable() {
            int step = 0; // 偶数=前へ、奇数=戻る

            @Override
            public void run() {
                if (!owner.isOnline() || target.isDead()) {
                    frozenOn[0] = false;
                    finish(owner);
                    cancel();
                    return;
                }
                if (step >= SHAKE_COUNT * 2) {
                    cancel();
                    strike(owner, target, frozenOn);
                    return;
                }
                Location l = behind.clone();
                if (step % 2 == 0) {
                    l.add(fwd.clone().multiply(SHAKE));
                }
                owner.teleport(l);
                owner.getWorld().playSound(l, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.5f, 1.4f);
                step++;
            }
        }.runTaskTimer(plugin, 0L, SHAKE_STEP_TICKS);
    }

    private void strike(Player owner, LivingEntity target, boolean[] frozenOn) {
        Location at = target.getLocation();
        // 音声(後で届く音声を VOICE_SOUND で鳴らす)
        for (Player near : at.getWorld().getPlayers()) {
            if (near.getLocation().distanceSquared(at) < 40 * 40) {
                near.playSound(near.getLocation(), VOICE_SOUND, 1f, 1f);
            }
        }
        at.getWorld().playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 1f, 1.2f);

        frozenOn[0] = false;
        final boolean wasPlayer = target instanceof Player;
        final String name = target instanceof Player ? ((Player) target).getName() : String.valueOf(target.getName());
        target.damage(DAMAGE, owner);
        if (wasPlayer && (target.isDead() || target.getHealth() <= 0)) {
            plugin.getServer().broadcastMessage(ChatColor.RED + String.format(KILL_MESSAGE, name));
        }

        // 発動者は攻撃弱体を最大に
        owner.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, WEAK_TICKS, WEAK_LEVEL, false, true), true);
        finish(owner);
    }
}

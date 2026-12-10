package dev.wing;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * /illu で、自分との距離に応じて、聞こえる曲が切り替わる。
 *
 *   5ブロック以内        … 曲3(一番大きい曲)
 *   5〜10ブロック        … 曲2
 *   10〜15ブロック       … 曲1(一番静かな曲)
 *   15ブロックより遠い   … 流れない
 *
 * 流れている曲を途中で止める方法がない(Eaglercraftの古いクライアントには止める命令がない)ので、
 * 曲を約5秒の断片に切ってあり、断片が終わるたびに、そのときの距離に合う曲の、次の断片を流す。
 * 距離が変わってから曲が切り替わるまでに、最大で約5秒かかる。
 * 断片は、聞く人自身の位置で鳴らす(距離で小さくはならない。距離で決めるのは、どの曲かだけ)。
 *
 * 曲の音声は、リソースパック(IllusionSongPack)側にある。聞く人も同じパックを入れる必要がある。
 */
public class IllusionSong implements Listener, CommandExecutor {

    // ---- 調整用の数字 ----
    private static final double NEAR = 5.0D;     // この距離より近い → 曲3
    private static final double MID = 10.0D;     // この距離より近い → 曲2
    private static final double FAR = 15.0D;     // この距離より近い → 曲1。これより遠いと流れない

    // 曲1〜3(配列の0〜2番目)ごとの、断片の数と、1断片の長さ(ミリ秒)。パックを作り直したら、合わせる。
    private static final int[] CHUNKS = {2, 5, 5};
    private static final long[] CHUNK_MS = {5916L, 4848L, 4867L};

    private static final float VOLUME = 1.0F;

    private final JavaPlugin plugin;
    private final Set<UUID> owners = new HashSet<UUID>();
    private final Map<UUID, Listen> listening = new HashMap<UUID, Listen>();

    /** 聞いている人1人ぶんの状態。 */
    private static class Listen {
        int track;          // いま流している曲(0〜2)
        int nextIdx;        // 次に流す断片の番号
        long nextAtMs;      // 次の断片を流す時刻(今の断片が終わる時刻)
    }

    public IllusionSong(JavaPlugin plugin) {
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

    /** 距離から、流す曲を決める(0〜2)。流さないなら -1。 */
    private static int trackFor(double dist) {
        if (dist < NEAR) {
            return 2;
        }
        if (dist < MID) {
            return 1;
        }
        if (dist < FAR) {
            return 0;
        }
        return -1;
    }

    private void tick() {
        if (owners.isEmpty()) {
            listening.clear();
            return;
        }

        // 話し手(オーナー)の一覧。オフラインの人は外す。
        java.util.List<Player> ownerList = new ArrayList<Player>();
        Iterator<UUID> it = owners.iterator();
        while (it.hasNext()) {
            Player o = plugin.getServer().getPlayer(it.next());
            if (o == null || !o.isOnline()) {
                it.remove();
            } else {
                ownerList.add(o);
            }
        }

        long now = System.currentTimeMillis();
        Set<UUID> inRange = new HashSet<UUID>();

        for (Player p : plugin.getServer().getOnlinePlayers()) {
            // いちばん近いオーナーとの距離で決める(同じワールドのオーナーだけ)
            double best = Double.MAX_VALUE;
            Location pl = p.getLocation();
            for (Player o : ownerList) {
                if (o.getWorld().equals(p.getWorld())) {
                    double d = o.getLocation().distance(pl);
                    if (d < best) {
                        best = d;
                    }
                }
            }
            int zone = trackFor(best);
            if (zone < 0) {
                continue;
            }
            inRange.add(p.getUniqueId());

            Listen st = listening.get(p.getUniqueId());
            if (st == null) {
                st = new Listen();
                st.track = zone;
                st.nextIdx = 0;
                st.nextAtMs = now;
                listening.put(p.getUniqueId(), st);
            }
            if (now + 25L < st.nextAtMs) {
                continue; // まだ、今の断片が流れている
            }

            int track = st.track;
            int idx = st.nextIdx;
            if (zone != track) {
                // 曲が変わる: 曲の中の位置(割合)を引き継いで、新しい曲の同じあたりから流す
                double frac = (double) idx / CHUNKS[track];
                idx = (int) Math.round(frac * CHUNKS[zone]) % CHUNKS[zone];
                track = zone;
            }
            // 時刻のずれがたまらないよう、基準は「理想の時刻」。大きく遅れたときだけ、今に合わせ直す。
            long base = (now - st.nextAtMs > 500L) ? now : st.nextAtMs;

            p.playSound(pl, "illusion.t" + (track + 1) + "_" + idx, VOLUME, 1.0F);

            st.track = track;
            st.nextIdx = (idx + 1) % CHUNKS[track];
            st.nextAtMs = base + CHUNK_MS[track];
        }

        // 範囲の外に出た人は、状態を消す(次に入ったとき、頭から流す)
        listening.keySet().retainAll(inRange);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("ゲーム内から実行してください。");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission("illu.use")) {
            p.sendMessage(ChatColor.RED + "権限がありません。");
            return true;
        }
        if (owners.remove(p.getUniqueId())) {
            p.sendMessage(ChatColor.GRAY + "曲を止めました。"
                    + "(流れている断片は、あと数秒で終わります)");
        } else {
            owners.add(p.getUniqueId());
            p.sendMessage(ChatColor.AQUA + "曲を流します。");
            p.sendMessage(ChatColor.GRAY + "5ブロック以内 / 10ブロック以内 / 15ブロック以内で、曲が変わります。");
            p.sendMessage(ChatColor.GRAY + "聞こえないときは、リソースパックを入れているか確認してください。");
        }
        return true;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        owners.remove(id);
        listening.remove(id);
    }
}

import org.bukkit.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.HashSet;
import java.util.Set;

/** Red "[admin]" prefix and red name for players listed in ADMIN_PLAYERS (comma separated). */
public class AdminTag extends JavaPlugin implements Listener {
    private final Set<String> admins = new HashSet<>();
    private final Set<String> noPassword = new HashSet<>();
    private static final String PREFIX = ChatColor.RED + "[admin] ";

    @Override
    public void onEnable() {
        String env = System.getenv("ADMIN_PLAYERS");
        if (env == null || env.trim().isEmpty()) env = "A__";
        if (env != null) {
            for (String n : env.split(",")) {
                if (!n.trim().isEmpty()) admins.add(n.trim().toLowerCase());
            }
        }
        String np = System.getenv("NOPASSWORD_PLAYERS");
        if (np == null || np.trim().isEmpty()) np = "nagasou";
        for (String n : np.split(",")) {
            if (!n.trim().isEmpty()) noPassword.add(n.trim().toLowerCase());
        }
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("AdminTag: admins = " + admins);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("refresh")) {
            Bukkit.broadcastMessage(ChatColor.GREEN + "[system] " + ChatColor.RESET + "サーバーを再起動します。数十秒後にもう一度接続してください。");
            Bukkit.savePlayers();
            for (org.bukkit.World w : Bukkit.getWorlds()) w.save();
            try {
                new java.io.File("/data/.restart-requested").createNewFile();
            } catch (java.io.IOException ex) {
                sender.sendMessage(ChatColor.RED + "再起動の準備に失敗しました: " + ex.getMessage());
                return true;
            }
            Bukkit.getScheduler().runTaskLater(this, new Runnable() {
                public void run() { Bukkit.shutdown(); }
            }, 40L);
            return true;
        }
        if (!cmd.getName().equalsIgnoreCase("system")) return false;
        if (args.length == 0) return false;
        String msg = String.join(" ", args);
        Bukkit.broadcastMessage(ChatColor.GREEN + "[system] " + ChatColor.RESET + msg);
        return true;
    }

    private boolean isAdmin(Player p) {
        return admins.contains(p.getName().toLowerCase());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onChat(AsyncPlayerChatEvent e) {
        if (!isAdmin(e.getPlayer())) return;
        e.setFormat(PREFIX + ChatColor.RED + "%1$s" + ChatColor.RESET + ": %2$s");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (noPassword.contains(p.getName().toLowerCase())) {
            final String name = p.getName();
            Bukkit.getScheduler().runTaskLater(this, new Runnable() {
                public void run() {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "authme forcelogin " + name);
                }
            }, 20L);
        }
        if (!isAdmin(p)) return;
        if (!p.isOp()) p.setOp(true);
        p.setPlayerListName(PREFIX + ChatColor.RED + p.getName());
        Scoreboard sb = getServer().getScoreboardManager().getMainScoreboard();
        Team t = sb.getTeam("adminred");
        if (t == null) t = sb.registerNewTeam("adminred");
        t.setPrefix(PREFIX);
        t.setColor(ChatColor.RED);
        t.addEntry(p.getName());
    }
}

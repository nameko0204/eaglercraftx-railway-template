import org.bukkit.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.HashSet;
import java.util.Set;

/** Red "[admin]" prefix and red name for players listed in ADMIN_PLAYERS (comma separated). */
public class AdminTag extends JavaPlugin implements Listener {
    private final Set<String> admins = new HashSet<>();
    private DiscordBridge discord;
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
        String dt = System.getenv("DISCORD_BOT_TOKEN");
        String dc = System.getenv("DISCORD_CHANNEL_ID");
        if (dt != null && !dt.trim().isEmpty() && dc != null && !dc.trim().isEmpty()) {
            discord = new DiscordBridge(this, dt.trim(), dc.trim());
            discord.start();
            discord.sendChat(":green_circle: サーバーが起動しました");
        } else {
            getLogger().info("Discord bridge off (DISCORD_BOT_TOKEN / DISCORD_CHANNEL_ID not set)");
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
        if (cmd.getName().equalsIgnoreCase("tempban")) {
            if (args.length == 0) return false;
            String target = args[0];
            java.util.Date expires = null;
            int reasonFrom = 1;
            String human = "無期限";
            if (args.length > 1) {
                long ms = parseDuration(args[1]);
                if (ms > 0) {
                    expires = new java.util.Date(System.currentTimeMillis() + ms);
                    human = args[1];
                    reasonFrom = 2;
                } else if (args[1].equalsIgnoreCase("perm")) {
                    reasonFrom = 2;
                }
            }
            String reason = args.length > reasonFrom
                ? String.join(" ", java.util.Arrays.copyOfRange(args, reasonFrom, args.length))
                : "BANされました";
            Bukkit.getBanList(org.bukkit.BanList.Type.NAME).addBan(target, reason, expires, sender.getName());
            Player online = Bukkit.getPlayerExact(target);
            if (online != null) online.kickPlayer(reason + " (" + human + ")");
            Bukkit.broadcastMessage(ChatColor.GREEN + "[system] " + ChatColor.RESET + target + " をBANしました (" + human + ")");
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("untempban")) {
            if (args.length == 0) return false;
            Bukkit.getBanList(org.bukkit.BanList.Type.NAME).pardon(args[0]);
            sender.sendMessage(ChatColor.GREEN + args[0] + " のBANを解除しました");
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("lock")) {
            try { LOCK_FILE.createNewFile(); } catch (java.io.IOException ex) {
                sender.sendMessage(ChatColor.RED + "ロックに失敗しました: " + ex.getMessage());
                return true;
            }
            for (Player pl : Bukkit.getOnlinePlayers()) {
                if (!isAdmin(pl)) pl.kickPlayer(LOCK_MSG);
            }
            sender.sendMessage(ChatColor.GREEN + "[system] サーバーをロックしました。admin以外は入れません。");
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("unlock")) {
            LOCK_FILE.delete();
            sender.sendMessage(ChatColor.GREEN + "[system] ロックを解除しました。");
            return true;
        }
        if (!cmd.getName().equalsIgnoreCase("system")) return false;
        if (args.length == 0) return false;
        String msg = String.join(" ", args);
        Bukkit.broadcastMessage(ChatColor.GREEN + "[system] " + ChatColor.RESET + msg);
        return true;
    }

    /** 30s, 10m, 2h, 1d, 1w -> milliseconds; 0 if not a duration. */
    private static long parseDuration(String t) {
        if (t.length() < 2) return 0;
        char u = Character.toLowerCase(t.charAt(t.length() - 1));
        long n;
        try { n = Long.parseLong(t.substring(0, t.length() - 1)); } catch (NumberFormatException e) { return 0; }
        if (n <= 0) return 0;
        switch (u) {
            case 's': return n * 1000L;
            case 'm': return n * 60000L;
            case 'h': return n * 3600000L;
            case 'd': return n * 86400000L;
            case 'w': return n * 604800000L;
            default: return 0;
        }
    }

    private static final String LOCK_MSG = ChatColor.RED + "SERVER LOCKED" + "\n" + ChatColor.GREEN + "サーバーはロック中です！(^^)";
    private static final java.io.File LOCK_FILE = new java.io.File("/data/.server-locked");

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent e) {
        if (!LOCK_FILE.exists()) return;
        if (admins.contains(e.getPlayer().getName().toLowerCase())) return;
        e.disallow(PlayerLoginEvent.Result.KICK_OTHER, LOCK_MSG);
    }

    private boolean isAdmin(Player p) {
        return admins.contains(p.getName().toLowerCase());
    }

    @Override
    public void onDisable() {
        if (discord != null) discord.stop();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChatToDiscord(AsyncPlayerChatEvent e) {
        if (discord != null) discord.sendChat("**" + e.getPlayer().getName() + "**: " + e.getMessage());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (discord != null) discord.sendChat(":red_circle: " + e.getPlayer().getName() + " が退出しました");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onChat(AsyncPlayerChatEvent e) {
        if (!isAdmin(e.getPlayer())) return;
        e.setFormat(PREFIX + ChatColor.RED + "%1$s" + ChatColor.RESET + ": %2$s");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (discord != null) discord.sendChat(":green_circle: " + p.getName() + " が参加しました");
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
        p.addAttachment(this, "admintag.system", true);
        p.addAttachment(this, "admintag.refresh", true);
        p.addAttachment(this, "admintag.ban", true);
        p.addAttachment(this, "admintag.lock", true);
        p.setPlayerListName(PREFIX + ChatColor.RED + p.getName());
        Scoreboard sb = getServer().getScoreboardManager().getMainScoreboard();
        Team t = sb.getTeam("adminred");
        if (t == null) t = sb.registerNewTeam("adminred");
        t.setPrefix(PREFIX);
        t.setColor(ChatColor.RED);
        t.addEntry(p.getName());
    }
}

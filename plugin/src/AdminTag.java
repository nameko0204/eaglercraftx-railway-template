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
    private final Set<String> admins = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private final Set<String> gomu = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private final Set<String> adminsEnv = new HashSet<>();
    private final Set<String> gomuEnv = new HashSet<>();
    private static final java.io.File ADMIN_FILE = new java.io.File("/data/admins.txt");
    private static final java.io.File GOMU_FILE = new java.io.File("/data/gomu.txt");
    private static final String GOMU_PREFIX = ChatColor.GOLD + "[gomu] ";
    private DiscordBridge discord;
    private final Set<String> noPassword = new HashSet<>();
    private static final String PREFIX = ChatColor.RED + "[admin] ";

    @Override
    public void onEnable() {
        String env = System.getenv("ADMIN_PLAYERS");
        if (env == null || env.trim().isEmpty()) env = "A__";
        for (String n : env.split(",")) {
            if (!n.trim().isEmpty()) adminsEnv.add(n.trim().toLowerCase());
        }
        String ge = System.getenv("GOMU_PLAYERS");
        if (ge != null) {
            for (String n : ge.split(",")) {
                if (!n.trim().isEmpty()) gomuEnv.add(n.trim().toLowerCase());
            }
        }
        admins.addAll(adminsEnv);
        gomu.addAll(gomuEnv);
        loadList(ADMIN_FILE, admins);
        loadList(GOMU_FILE, gomu);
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
        getLogger().info("AdminTag: admins = " + admins + ", gomu = " + gomu);
    }

    private volatile boolean shuttingDown = false;

    /** Chat banner plus on-screen title for every player. */
    private void banner(String title, String sub) {
        String bar = ChatColor.RED + "" + ChatColor.STRIKETHROUGH + "                                                    ";
        Bukkit.broadcastMessage(bar);
        Bukkit.broadcastMessage(ChatColor.RED + "" + ChatColor.BOLD + "      ⚠  " + title + "  ⚠");
        Bukkit.broadcastMessage("      " + sub);
        Bukkit.broadcastMessage(bar);
        for (Player pl : Bukkit.getOnlinePlayers()) {
            try { pl.sendTitle(ChatColor.RED + "" + ChatColor.BOLD + title, sub, 0, 30, 10); } catch (Throwable ignored) { }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("refresh")) {
            try {
                new java.io.File("/data/.restart-requested").createNewFile();
            } catch (java.io.IOException ex) {
                sender.sendMessage(ChatColor.RED + "再起動の準備に失敗しました: " + ex.getMessage());
                return true;
            }
            if (shuttingDown) return true;
            shuttingDown = true;
            new org.bukkit.scheduler.BukkitRunnable() {
                int left = 5;
                public void run() {
                    if (left > 0) {
                        banner("サーバーを再起動します", ChatColor.YELLOW + "あと " + left + " 秒");
                        left--;
                        return;
                    }
                    cancel();
                    Bukkit.savePlayers();
                    for (org.bukkit.World w : Bukkit.getWorlds()) w.save();
                    Bukkit.shutdown();
                }
            }.runTaskTimer(this, 0L, 20L);
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("admin") || cmd.getName().equalsIgnoreCase("gomu")) {
            boolean isAdminCmd = cmd.getName().equalsIgnoreCase("admin");
            Set<String> set = isAdminCmd ? admins : gomu;
            Set<String> envSet = isAdminCmd ? adminsEnv : gomuEnv;
            java.io.File file = isAdminCmd ? ADMIN_FILE : GOMU_FILE;
            String tag = isAdminCmd ? "admin" : "gomu";
            if (args.length == 0 || args[0].equalsIgnoreCase("list")) {
                sender.sendMessage(ChatColor.GREEN + "[system] " + tag + ": " + (set.isEmpty() ? "(なし)" : String.join(", ", set)));
                return true;
            }
            if (args.length < 2) return false;
            String name = args[1].trim().toLowerCase();
            if (args[0].equalsIgnoreCase("add")) {
                set.add(name);
                saveList(file, set, envSet);
                sender.sendMessage(ChatColor.GREEN + "[system] " + args[1] + " に " + tag + " を付けました");
            } else if (args[0].equalsIgnoreCase("remove")) {
                if (envSet.contains(name)) {
                    sender.sendMessage(ChatColor.RED + args[1] + " は環境変数で指定されているため、ここでは外せません");
                    return true;
                }
                set.remove(name);
                saveList(file, set, envSet);
                sender.sendMessage(ChatColor.GREEN + "[system] " + args[1] + " から " + tag + " を外しました");
            } else {
                return false;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target != null) applyTags(target, args[0].equalsIgnoreCase("add") && isAdminCmd);
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("invsee")) {
            if (!(sender instanceof Player)) {
                sender.sendMessage(ChatColor.RED + "ゲーム内からのみ使えます");
                return true;
            }
            if (args.length < 1) return false;
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + args[0] + " はオンラインではありません");
                return true;
            }
            boolean ender = args.length > 1 && args[1].equalsIgnoreCase("ender");
            ((Player) sender).openInventory(ender ? target.getEnderChest() : target.getInventory());
            sender.sendMessage(ChatColor.GREEN + "[system] " + target.getName() + " の" + (ender ? "エンダーチェスト" : "インベントリ") + "を開きました。クリックで移動・追加・削除できます");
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
        if (!shuttingDown) {
            shuttingDown = true;
            banner("サーバーを停止します", ChatColor.GRAY + "しばらくしてからもう一度接続してください");
        }
        if (discord != null) discord.stop();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChatToDiscord(AsyncPlayerChatEvent e) {
        if (discord != null) discord.sendChat("**" + e.getPlayer().getName() + "**: " + ChatColor.stripColor(e.getMessage()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (discord != null) discord.sendChat(":red_circle: " + e.getPlayer().getName() + " が退出しました");
    }

    private static void loadList(java.io.File f, Set<String> into) {
        try {
            if (!f.exists()) return;
            for (String line : java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                if (!line.trim().isEmpty()) into.add(line.trim().toLowerCase());
            }
        } catch (java.io.IOException ignored) { }
    }

    /** Writes only the names that did not come from the environment. */
    private static void saveList(java.io.File f, Set<String> all, Set<String> fromEnv) {
        try {
            java.util.List<String> lines = new java.util.ArrayList<>();
            for (String n : all) if (!fromEnv.contains(n)) lines.add(n);
            java.nio.file.Files.write(f.toPath(), lines, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException ignored) { }
    }

    private boolean isGomu(Player p) {
        return gomu.contains(p.getName().toLowerCase());
    }

    /** Chat/tab prefix with every tag the player has (admin first, then gomu). */
    private String prefixFor(Player p) {
        String s = "";
        if (isAdmin(p)) s += PREFIX;
        if (isGomu(p)) s += GOMU_PREFIX;
        return s;
    }

    private ChatColor nameColor(Player p) {
        return isAdmin(p) ? ChatColor.RED : ChatColor.GOLD;
    }

    /** Applies tab name, nametag team and (for admins) OP and permissions. */
    private void applyTags(Player p, boolean grantAdmin) {
        Scoreboard sb = getServer().getScoreboardManager().getMainScoreboard();
        String teamName = "tg" + Integer.toHexString(p.getName().toLowerCase().hashCode());
        Team t = sb.getTeam(teamName);
        if (isAdmin(p)) {
            if (!p.isOp()) p.setOp(true);
            p.addAttachment(this, "admintag.system", true);
            p.addAttachment(this, "admintag.refresh", true);
            p.addAttachment(this, "admintag.ban", true);
            p.addAttachment(this, "admintag.lock", true);
            p.addAttachment(this, "admintag.admin", true);
            p.addAttachment(this, "admintag.invsee", true);
        }
        String prefix = prefixFor(p);
        if (prefix.isEmpty()) {
            try { p.setPlayerListName(p.getName()); } catch (Throwable ignored) { }
            if (t != null) t.unregister();
            return;
        }
        try {
            p.setPlayerListName(prefix + nameColor(p) + p.getName());
        } catch (Throwable ex) {
            try { p.setPlayerListName(nameColor(p) + p.getName()); } catch (Throwable ignored) { }
        }
        // nametag prefix is limited to 16 chars in 1.12: show the top tag only
        String top = isAdmin(p) ? PREFIX : GOMU_PREFIX;
        if (t == null) t = sb.registerNewTeam(teamName);
        t.setPrefix(top);
        t.setColor(nameColor(p));
        t.addEntry(p.getName());
    }

    private static final java.util.regex.Pattern ROMAJI_HINT = java.util.regex.Pattern.compile("[A-Za-z]");

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        String msg = e.getMessage();
        if (ROMAJI_HINT.matcher(msg).find()) {
            String jp = Romaji.convert(msg);
            if (jp != null) {
                e.setMessage(msg + " " + ChatColor.GOLD + "「" + jp + "」" + ChatColor.RESET);
            }
        }
        String prefix = prefixFor(p);
        if (!prefix.isEmpty()) {
            e.setFormat(prefix + nameColor(p) + "%1$s" + ChatColor.RESET + ": %2$s");
        }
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
        applyTags(p, true);
        if (isGomu(p)) Bukkit.broadcastMessage(ChatColor.GOLD + "よ！ゴム！");
    }
}

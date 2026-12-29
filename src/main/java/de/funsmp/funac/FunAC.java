package de.funsmp.funac;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Deque;
import java.util.Locale;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class FunAC extends JavaPlugin implements Listener {
    private final Map<UUID, Integer> violations = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPlace = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<Long>> clickSamples = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> moveSamples = new ConcurrentHashMap<>();
    private final Map<UUID, Location> lastSafe = new ConcurrentHashMap<>();
    private String prefix;
    private AuditStorage storage;
    private RegionProtection regionProtection;
    private final Map<UUID, TpaRequest> tpaRequests = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> outgoingTpa = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tpaCooldowns = new ConcurrentHashMap<>();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZoneId.systemDefault());

    @Override public void onEnable() {
        saveDefaultConfig();
        saveResource("messages.yml", false);
        loadMessages();
        try { storage = new AuditStorage(getDataFolder().toPath()); }
        catch (Exception ex) { getLogger().severe("Audit-Datenbank konnte nicht geöffnet werden: " + ex.getMessage()); getServer().getPluginManager().disablePlugin(this); return; }
        for (Player online : Bukkit.getOnlinePlayers()) {
            try { storage.recordJoin(online); }
            catch (SQLException ex) { getLogger().warning("Online-Spieler konnte nicht initial gespeichert werden: " + ex.getMessage()); }
        }
        regionProtection = new RegionProtection(this);
        Bukkit.getPluginManager().registerEvents(regionProtection, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("FunAC aktiviert. Es werden keine automatischen Strafen ausgeführt.");
    }

    @Override public void onDisable() { if (storage != null) try { storage.close(); } catch (SQLException ex) { getLogger().warning("Datenbankfehler beim Schließen: " + ex.getMessage()); } }

    private void loadMessages() {
        var cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                new java.io.File(getDataFolder(), "messages.yml"));
        prefix = cfg.getString("prefix", "<white>Fun</white><aqua>AC</aqua> <dark_gray>»</dark_gray> <white>");
    }

    private String msg(String key) {
        var cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                new java.io.File(getDataFolder(), "messages.yml"));
        return org.bukkit.ChatColor.translateAlternateColorCodes('&',
                cfg.getString(key, key).replaceAll("<[^>]+>", ""));
    }

    private boolean bedrock(Player p) {
        if (!getConfig().getBoolean("general.bedrock-detection.enabled", true)) return false;
        // Floodgate API is optional at runtime. UUID prefix detection is intentionally not used.
        try {
            Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            return (boolean) api.getMethod("isFloodgatePlayer", UUID.class).invoke(instance, p.getUniqueId());
        } catch (ReflectiveOperationException | LinkageError ignored) { return false; }
    }

    private boolean exempt(Player p, String check) {
        if (p.hasPermission("funac.bypass") || p.isInsideVehicle() || p.isGliding() || p.isSwimming()
                || p.isFlying() || p.getAllowFlight() || p.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || p.getGameMode() == org.bukkit.GameMode.CREATIVE) return true;
        if (bedrock(p)) {
            if (check.equals("movement") && getConfig().getBoolean("general.bedrock-detection.exempt-from-movement-checks", true)) return true;
            if (check.equals("reach") && getConfig().getBoolean("general.bedrock-detection.exempt-from-reach-check", true)) return true;
        }
        return false;
    }

    @EventHandler public void onMove(PlayerMoveEvent e) {
        Player p=e.getPlayer();
        if (!getConfig().getBoolean("checks.movement.enabled", true) || exempt(p,"movement")) return;
        if (e.getTo()==null || e.getFrom().getWorld()!=e.getTo().getWorld()
                || e.getFrom().distanceSquared(e.getTo())==0) return;
        if (p.getNoDamageTicks()>0 || p.getVelocity().length()>1.25) { lastSafe.put(p.getUniqueId(),e.getTo().clone()); return; }
        Vector delta=e.getTo().toVector().subtract(e.getFrom().toVector());
        double horizontal=Math.sqrt(delta.getX()*delta.getX()+delta.getZ()*delta.getZ());
        double vertical=Math.abs(delta.getY());
        int samples=moveSamples.merge(p.getUniqueId(),1,Integer::sum);
        if (samples < getConfig().getInt("checks.movement.minimum-samples",4)) return;
        if (horizontal>getConfig().getDouble("checks.movement.max-horizontal-speed",.92)
                || vertical>getConfig().getDouble("checks.movement.max-vertical-speed",1.65)) {
            int vl=addViolation(p,"Movement");
            if (vl>=getConfig().getInt("checks.movement.violation-threshold",5)
                    && getConfig().getBoolean("checks.movement.setback",false)) {
                Location safe=lastSafe.get(p.getUniqueId());
                if (safe!=null && safe.getWorld()==p.getWorld()) p.teleport(safe);
            }
        } else {
            violations.compute(p.getUniqueId(),(id,v)->v==null?0:Math.max(0,v-1));
            lastSafe.put(p.getUniqueId(),e.getTo().clone());
        }
    }

    @EventHandler public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof Player target)
                || !getConfig().getBoolean("checks.reach.enabled",true) || exempt(p,"reach")) return;
        double distance=p.getEyeLocation().distance(target.getBoundingBox().getCenter().toLocation(target.getWorld()));
        if (distance>getConfig().getDouble("checks.reach.max-distance",3.65)) {
            int vl=addViolation(p,"Reach");
            if(vl>=getConfig().getInt("checks.reach.violation-threshold",3)) alert(p,"Reach",vl);
        }
    }

    @EventHandler public void onPlace(BlockPlaceEvent e) {
        Player p=e.getPlayer();
        if(!getConfig().getBoolean("checks.fast-place.enabled",true)||p.hasPermission("funac.bypass")) return;
        long now=System.currentTimeMillis(), previous=lastPlace.getOrDefault(p.getUniqueId(),0L);
        lastPlace.put(p.getUniqueId(),now);
        if(previous==0) return;
        long interval=now-previous;
        if(interval<getConfig().getLong("checks.fast-place.minimum-interval-ms",75)) {
             int vl=violations.merge(p.getUniqueId(),1,Integer::sum);
            if(vl>=getConfig().getInt("checks.fast-place.violation-threshold",8)) alert(p,"FastPlace",vl);
        }
    }

    private int addViolation(Player p,String check) {
        int vl=violations.merge(p.getUniqueId(),1,Integer::sum);
        if(vl>=getConfig().getInt("checks."+check.toLowerCase()+".violation-threshold",5)) alert(p,check,vl);
        return vl;
    }

    private void alert(Player p,String check,int vl) {
        long now=System.currentTimeMillis();
        String key=p.getUniqueId()+":"+check;
        Long prev=lastAlert.put(key,now);
        if(prev!=null && now-prev<getConfig().getLong("alerts.cooldown-ms",2500)) return;
        String line=prefix+"<yellow>"+p.getName()+"</yellow> <gray>möglicher Verstoß: <aqua>"+check+"</aqua> <gray>(VL "+vl+", Ping "+p.getPing()+"ms, Welt "+p.getWorld().getName()+")";
        if(getConfig().getBoolean("general.alerts",true)) {
            var component=net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(line);
            Bukkit.getOnlinePlayers().stream().filter(x->x.hasPermission("funac.alerts")||x.hasPermission("funac.admin")).forEach(x->x.sendMessage(component));
        }
        if(getConfig().getBoolean("general.log-to-console",true)) getLogger().warning(p.getName()+" möglicher Verstoß: "+check+" (VL "+vl+")");
    }
    private final Map<String,Long> lastAlert=new ConcurrentHashMap<>();

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        UUID id=e.getPlayer().getUniqueId(); violations.remove(id); lastPlace.remove(id);
        clickSamples.remove(id); moveSamples.remove(id); lastSafe.remove(id);
        cancelTpaFor(id);
        tpaCooldowns.remove(id);
    }

    private record TpaRequest(UUID requester, long createdAt, BukkitTask expiryTask) {}

    private boolean tpaEnabled() {
        return getConfig().getBoolean("tpa.enabled", true);
    }

    private void sendTpaMessage(Player player, String message) {
        player.sendMessage("§fFun§bAC §8» §f" + message);
    }

    private void cancelTpaFor(UUID playerId) {
        UUID targetId = outgoingTpa.remove(playerId);
        if (targetId != null) {
            TpaRequest request = tpaRequests.get(targetId);
            if (request != null && request.requester().equals(playerId)) {
                tpaRequests.remove(targetId, request);
                request.expiryTask().cancel();
                Player target = Bukkit.getPlayer(targetId);
                if (target != null) sendTpaMessage(target, "Die Teleport-Anfrage wurde abgebrochen, da der Spieler offline gegangen ist.");
            }
        }
        TpaRequest incoming = tpaRequests.remove(playerId);
        if (incoming != null) {
            incoming.expiryTask().cancel();
            outgoingTpa.remove(incoming.requester(), playerId);
            Player requester = Bukkit.getPlayer(incoming.requester());
            if (requester != null) sendTpaMessage(requester, "Deine Teleport-Anfrage wurde abgebrochen, da der Empfänger offline gegangen ist.");
        }
    }

    private boolean handleTpa(CommandSender sender, Command command, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cDieser Befehl kann nur von Spielern verwendet werden.");
            return true;
        }
        if (!tpaEnabled()) {
            sendTpaMessage(player, "Teleport-Anfragen sind derzeit deaktiviert.");
            return true;
        }
        String name = command.getName().toLowerCase(Locale.ROOT);
        UUID id = player.getUniqueId();
        if (name.equals("tpa")) {
            if (args.length != 1) {
                sendTpaMessage(player, "Verwendung: /tpa <Spieler>");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sendTpaMessage(player, "Dieser Spieler ist nicht online.");
                return true;
            }
            if (target.equals(player)) {
                sendTpaMessage(player, "Du kannst keine Anfrage an dich selbst senden.");
                return true;
            }
            long now = System.currentTimeMillis();
            long cooldown = getConfig().getLong("tpa.cooldown-seconds", 5) * 1000L;
            long last = tpaCooldowns.getOrDefault(id, 0L);
            if (now - last < cooldown) {
                long remaining = Math.max(1, (cooldown - (now - last) + 999) / 1000);
                sendTpaMessage(player, "Bitte warte noch " + remaining + " Sekunden.");
                return true;
            }
            cancelOutgoingTpa(id);
            TpaRequest old = tpaRequests.remove(target.getUniqueId());
            if (old != null) {
                old.expiryTask().cancel();
                outgoingTpa.remove(old.requester(), target.getUniqueId());
                Player oldRequester = Bukkit.getPlayer(old.requester());
                if (oldRequester != null) sendTpaMessage(oldRequester, "Deine Anfrage wurde durch eine neue Anfrage ersetzt.");
            }
            long timeout = Math.max(5, getConfig().getLong("tpa.timeout-seconds", 60));
            BukkitTask task = Bukkit.getScheduler().runTaskLater(this, () -> {
                TpaRequest request = tpaRequests.get(target.getUniqueId());
                if (request != null && request.requester().equals(id)) {
                    tpaRequests.remove(target.getUniqueId(), request);
                    outgoingTpa.remove(id, target.getUniqueId());
                    Player requester = Bukkit.getPlayer(id);
                    if (requester != null) sendTpaMessage(requester, "Deine Teleport-Anfrage an " + target.getName() + " ist abgelaufen.");
                    Player recipient = Bukkit.getPlayer(target.getUniqueId());
                    if (recipient != null) sendTpaMessage(recipient, "Die Teleport-Anfrage von " + player.getName() + " ist abgelaufen.");
                }
            }, timeout * 20L);
            tpaRequests.put(target.getUniqueId(), new TpaRequest(id, now, task));
            outgoingTpa.put(id, target.getUniqueId());
            tpaCooldowns.put(id, now);
            sendTpaMessage(player, "Teleport-Anfrage an " + target.getName() + " gesendet.");
            sendTpaMessage(target, player.getName() + " möchte sich zu dir teleportieren. Nutze §a/tpaccept§f oder §c/tpdeny§f. Ablauf in " + timeout + " Sekunden.");
            return true;
        }
        if (name.equals("tpaccept") || name.equals("tpdeny")) {
            if (args.length > 1) {
                sendTpaMessage(player, "Verwendung: /" + name);
                return true;
            }
            TpaRequest request = tpaRequests.remove(id);
            if (request == null) {
                sendTpaMessage(player, "Du hast keine offene Teleport-Anfrage.");
                return true;
            }
            request.expiryTask().cancel();
            outgoingTpa.remove(request.requester(), id);
            Player requester = Bukkit.getPlayer(request.requester());
            if (requester == null) {
                sendTpaMessage(player, "Der anfragende Spieler ist nicht mehr online.");
                return true;
            }
            if (name.equals("tpdeny")) {
                sendTpaMessage(player, "Teleport-Anfrage von " + requester.getName() + " abgelehnt.");
                sendTpaMessage(requester, player.getName() + " hat deine Teleport-Anfrage abgelehnt.");
                return true;
            }
            if (requester.teleport(player.getLocation())) {
                sendTpaMessage(player, "Teleport-Anfrage von " + requester.getName() + " angenommen.");
                sendTpaMessage(requester, "Du wurdest zu " + player.getName() + " teleportiert.");
            } else {
                sendTpaMessage(player, "Teleportation fehlgeschlagen.");
                sendTpaMessage(requester, "Teleportation fehlgeschlagen.");
            }
            return true;
        }
        if (name.equals("tpcancel")) {
            if (args.length != 0) {
                sendTpaMessage(player, "Verwendung: /tpcancel");
                return true;
            }
            UUID targetId = outgoingTpa.remove(id);
            if (targetId == null) {
                sendTpaMessage(player, "Du hast keine offene Teleport-Anfrage.");
                return true;
            }
            TpaRequest request = tpaRequests.get(targetId);
            if (request != null && request.requester().equals(id)) {
                tpaRequests.remove(targetId, request);
                request.expiryTask().cancel();
                Player target = Bukkit.getPlayer(targetId);
                if (target != null) sendTpaMessage(target, player.getName() + " hat die Teleport-Anfrage zurückgezogen.");
            }
            sendTpaMessage(player, "Teleport-Anfrage zurückgezogen.");
            return true;
        }
        return false;
    }

    private void cancelOutgoingTpa(UUID requesterId) {
        UUID targetId = outgoingTpa.remove(requesterId);
        if (targetId == null) return;
        TpaRequest request = tpaRequests.get(targetId);
        if (request != null && request.requester().equals(requesterId)) {
            tpaRequests.remove(targetId, request);
            request.expiryTask().cancel();
        }
    }
    @EventHandler public void onJoin(PlayerJoinEvent e) { moveSamples.put(e.getPlayer().getUniqueId(),0); try { storage.recordJoin(e.getPlayer()); } catch (SQLException ex) { getLogger().warning("Spielerlogin konnte nicht gespeichert werden: " + ex.getMessage()); } }

    @EventHandler public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!getConfig().getBoolean("command-history.enabled", true)) return;
        String raw=e.getMessage().trim(); if (raw.length()>256) return;
        String root=raw.substring(1).split("\\s+",2)[0].toLowerCase(Locale.ROOT);
        if (getConfig().getStringList("command-history.ignored-commands").stream().map(x->x.toLowerCase(Locale.ROOT)).anyMatch(root::equals)) return;
        try { storage.recordCommand(e.getPlayer(),raw); } catch(SQLException ex) { getLogger().warning("Command konnte nicht protokolliert werden: "+ex.getMessage()); }
    }

    private void playerInfo(CommandSender sender,String name) {
        try {
            var accounts=storage.linkedAccounts(name);
            if(accounts.isEmpty()) { sender.sendMessage("§cKeine gespeicherte IP-Zuordnung für "+name+"."); return; }
            sender.sendMessage("§bFun§3AC §8» §fAccount-Verbindungen für §b"+name+"§f:");
            int shown=0;
            for (var account : accounts) {
                if (account.name().equalsIgnoreCase(name)) continue;
                String accountName = account.name();
                boolean banned = Bukkit.getBanList(org.bukkit.BanList.Type.NAME).isBanned(accountName);
                boolean suspicious = getConfig().getStringList("player-info.suspicious-accounts").stream()
                        .anyMatch(entry -> entry.equalsIgnoreCase(accountName));
                String color = banned ? "§c" : suspicious ? "§e" : "§7";
                String status = banned ? "§c[GE BANNT]" : suspicious ? "§e[VERDÄCHTIG]" : "§7[NORMAL]";
                sender.sendMessage(color + "- " + accountName + " " + status
                        + " §8(zuletzt: " + TIME.format(Instant.ofEpochMilli(account.lastSeen())) + ")");
                shown++;
            }
            if(shown==0) sender.sendMessage("§7Keine weiteren Accounts mit derselben gespeicherten IP gefunden.");
            sender.sendMessage("§cRot = gebannt §8| §eGelb = manuell als verdächtig markiert §8| §7Grau = normal");
            sender.sendMessage("§8IP-Adressen werden weder angezeigt noch im Klartext gespeichert.");
        } catch(SQLException ex) { sender.sendMessage("§cSpielerdaten konnten nicht geladen werden."); getLogger().warning(ex.getMessage()); }
    }

    private void commandHistory(CommandSender sender,String name,int page) {
        if(page<1) { sender.sendMessage("§cSeite muss mindestens 1 sein."); return; }
        try {
            int total=storage.commandCount(name), pages=Math.max(1,(int)Math.ceil(total/10.0));
            if(total==0) { sender.sendMessage("§cKeine Command-Historie für "+name+" gefunden."); return; }
            if(page>pages) { sender.sendMessage("§cSeite nicht vorhanden. Seiten: 1-"+pages); return; }
            sender.sendMessage("§bFun§3AC §8» §fCommand-Historie §b"+name+" §7(Seite "+page+"/"+pages+")");
            for(var entry:storage.commands(name,page)) sender.sendMessage("§8["+TIME.format(Instant.ofEpochMilli(entry.timestamp()))+"] §f"+entry.command());
            sender.sendMessage("§7Einträge: "+total+" | Nächste: /commandhistory "+name+" "+Math.min(pages,page+1)+(page>1?" | Vorherige: /commandhistory "+name+" "+(page-1):""));
        } catch(SQLException ex) { sender.sendMessage("§cCommand-Historie konnte nicht geladen werden."); getLogger().warning(ex.getMessage()); }
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if (command.getName().equalsIgnoreCase("tpa") || command.getName().equalsIgnoreCase("tpaccept")
                || command.getName().equalsIgnoreCase("tpdeny") || command.getName().equalsIgnoreCase("tpcancel")) {
            return handleTpa(sender, command, args);
        }
        if (command.getName().equalsIgnoreCase("protect") || command.getName().equalsIgnoreCase("setwall")) {
            if (!sender.hasPermission("funac.admin")) {
                sender.sendMessage("§cDazu hast du keine Berechtigung.");
                return true;
            }
            if (!(sender instanceof Player player)) {
                sender.sendMessage("§cDieser Befehl kann nur ingame verwendet werden.");
                return true;
            }
            if (args.length != 2) {
                sender.sendMessage("§7Verwendung: /" + command.getName() + " <x,y,z> <x,y,z>");
                return true;
            }
            try {
                Location first = RegionProtection.parseCoordinate(player, args[0]);
                Location second = RegionProtection.parseCoordinate(player, args[1]);
                if (command.getName().equalsIgnoreCase("protect")) {
                    regionProtection.addProtection(first, second);
                    sender.sendMessage("§aSchutzbereich gespeichert. Abbau, Platzieren und Schaden sind dort gesperrt; Türen bleiben benutzbar, Falltüren nicht.");
                } else {
                    regionProtection.addWall(first, second);
                    sender.sendMessage("§aUnsichtbare Wand gespeichert. Spieler können den markierten Bereich nicht betreten.");
                }
            } catch (IllegalArgumentException ex) {
                sender.sendMessage("§c" + ex.getMessage());
            } catch (java.io.IOException ex) {
                sender.sendMessage("§cRegion konnte nicht gespeichert werden.");
                getLogger().warning("Region konnte nicht gespeichert werden: " + ex.getMessage());
            }
            return true;
        }
        if(command.getName().equalsIgnoreCase("playerinfo")) {
            if(!sender.hasPermission("funac.playerinfo")) { sender.sendMessage("§cDazu hast du keine Berechtigung."); return true; }
            if(args.length!=1) { sender.sendMessage("§7Verwendung: /playerinfo <Name>"); return true; }
            playerInfo(sender,args[0]); return true;
        }
        if(command.getName().equalsIgnoreCase("commandhistory")) {
            if(!sender.hasPermission("funac.commandhistory")) { sender.sendMessage("§cDazu hast du keine Berechtigung."); return true; }
            if(args.length<1 || args.length>2) { sender.sendMessage("§7Verwendung: /commandhistory <Name> [Seite]"); return true; }
            int page=1; if(args.length==2) try { page=Integer.parseInt(args[1]); } catch(NumberFormatException ex) { sender.sendMessage("§cSeite muss eine Zahl sein."); return true; }
            commandHistory(sender,args[0],page); return true;
        }
        if(!command.getName().equalsIgnoreCase("funac")) return false;
        if(!sender.hasPermission("funac.admin")) { sender.sendMessage("§cDazu hast du keine Berechtigung."); return true; }
        if(args.length==1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig(); loadMessages(); sender.sendMessage("§aFunAC-Konfiguration neu geladen."); return true;
        }
        if(args.length==1 && args[0].equalsIgnoreCase("status")) {
            sender.sendMessage("§bFunAC aktiv §7| Alerts: "+getConfig().getBoolean("general.alerts")+" | Auto-Punishments: aus"); return true;
        }
        sender.sendMessage("§7Verwendung: /funac [reload|status]"); return true;
    }
}

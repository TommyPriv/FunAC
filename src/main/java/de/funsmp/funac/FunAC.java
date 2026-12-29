package de.funsmp.funac;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.Deque;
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

    @Override public void onEnable() {
        saveDefaultConfig();
        saveResource("messages.yml", false);
        loadMessages();
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("FunAC aktiviert. Es werden keine automatischen Strafen ausgeführt.");
    }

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
            int vl=addViolation(p,"FastPlace");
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
        String line=prefix+ "§e"+p.getName()+" §7möglicher Verstoß: §b"+check+" §7(VL "+vl+", Ping "+p.getPing()+"ms, Welt "+p.getWorld().getName()+")";
        if(getConfig().getBoolean("general.alerts",true))
            Bukkit.getOnlinePlayers().stream().filter(x->x.hasPermission("funac.alerts")||x.hasPermission("funac.admin")).forEach(x->x.sendMessage(line));
        if(getConfig().getBoolean("general.log-to-console",true)) getLogger().warning(ChatColor.stripColor(line));
    }
    private final Map<String,Long> lastAlert=new ConcurrentHashMap<>();

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        UUID id=e.getPlayer().getUniqueId(); violations.remove(id); lastPlace.remove(id);
        clickSamples.remove(id); moveSamples.remove(id); lastSafe.remove(id);
    }
    @EventHandler public void onJoin(PlayerJoinEvent e) { moveSamples.put(e.getPlayer().getUniqueId(),0); }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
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

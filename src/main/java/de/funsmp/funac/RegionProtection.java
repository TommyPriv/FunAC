package de.funsmp.funac;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.block.Action;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RegionProtection implements Listener {
    private record Region(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        boolean contains(Location location) {
            return location.getWorld() != null && location.getWorld().getName().equals(world)
                    && location.getBlockX() >= minX && location.getBlockX() <= maxX
                    && location.getBlockY() >= minY && location.getBlockY() <= maxY
                    && location.getBlockZ() >= minZ && location.getBlockZ() <= maxZ;
        }
    }

    private final FunAC plugin;
    private final File file;
    private final List<Region> protectedRegions = new ArrayList<>();
    private final List<Region> walls = new ArrayList<>();

    public RegionProtection(FunAC plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "regions.yml");
        load();
    }

    public void addProtection(Location first, Location second) throws IOException {
        protectedRegions.add(create(first, second));
        save();
    }

    public void addWall(Location first, Location second) throws IOException {
        walls.add(create(first, second));
        save();
    }

    private Region create(Location a, Location b) {
        if (a.getWorld() == null || b.getWorld() == null || !a.getWorld().equals(b.getWorld())) {
            throw new IllegalArgumentException("Beide Koordinaten müssen in derselben Welt liegen.");
        }
        return new Region(a.getWorld().getName(),
                Math.min(a.getBlockX(), b.getBlockX()), Math.min(a.getBlockY(), b.getBlockY()),
                Math.min(a.getBlockZ(), b.getBlockZ()), Math.max(a.getBlockX(), b.getBlockX()),
                Math.max(a.getBlockY(), b.getBlockY()), Math.max(a.getBlockZ(), b.getBlockZ()));
    }

    private boolean protectedAt(Location location) {
        return protectedRegions.stream().anyMatch(region -> region.contains(location));
    }

    private boolean wallAt(Location location) {
        return walls.stream().anyMatch(region -> region.contains(location));
    }

    private boolean bypass(Player player) {
        return player.hasPermission("funac.protection.bypass") || player.hasPermission("funac.admin");
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!bypass(event.getPlayer()) && protectedAt(event.getBlock().getLocation())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§cDieser Bereich ist geschützt.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!bypass(event.getPlayer()) && protectedAt(event.getBlock().getLocation())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§cIn diesem Bereich darfst du nichts platzieren.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplosion(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> protectedAt(block.getLocation()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplosion(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> protectedAt(block.getLocation()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && protectedAt(player.getLocation()) && !bypass(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null
                || bypass(event.getPlayer()) || !protectedAt(event.getClickedBlock().getLocation())) return;
        Block block = event.getClickedBlock();
        if (block.getBlockData() instanceof TrapDoor) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§cFalltüren können in diesem Bereich nicht benutzt werden.");
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onWallMove(PlayerMoveEvent event) {
        if (event.getTo() == null || bypass(event.getPlayer())
                || event.getFrom().getWorld() != event.getTo().getWorld()) return;
        if (!wallAt(event.getFrom()) && wallAt(event.getTo())) {
            var attempted = event.getTo().toVector().subtract(event.getFrom().toVector());
            event.setTo(event.getFrom().clone());
            // The move is cancelled at the boundary and the player receives a small push backwards.
            if (attempted.lengthSquared() > 0.0001) {
                event.getPlayer().setVelocity(attempted.normalize().multiply(-0.25));
            }
        }
    }

    private void load() {
        protectedRegions.clear();
        walls.clear();
        if (!file.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        readList(yaml.getMapList("protected"), protectedRegions);
        readList(yaml.getMapList("walls"), walls);
    }

    private void readList(List<java.util.Map<?, ?>> entries, List<Region> destination) {
        for (var entry : entries) {
            try {
                destination.add(new Region(String.valueOf(entry.get("world")),
                        number(entry, "minX"), number(entry, "minY"), number(entry, "minZ"),
                        number(entry, "maxX"), number(entry, "maxY"), number(entry, "maxZ")));
            } catch (RuntimeException ignored) {
                plugin.getLogger().warning("Ungültiger Eintrag in regions.yml wurde übersprungen.");
            }
        }
    }

    private int number(java.util.Map<?, ?> map, String key) {
        return Integer.parseInt(String.valueOf(map.get(key)));
    }

    private void save() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("protected", toMaps(protectedRegions));
        yaml.set("walls", toMaps(walls));
        yaml.save(file);
    }

    private List<java.util.Map<String, Object>> toMaps(List<Region> regions) {
        List<java.util.Map<String, Object>> result = new ArrayList<>();
        for (Region region : regions) {
            java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("world", region.world());
            map.put("minX", region.minX()); map.put("minY", region.minY()); map.put("minZ", region.minZ());
            map.put("maxX", region.maxX()); map.put("maxY", region.maxY()); map.put("maxZ", region.maxZ());
            result.add(map);
        }
        return result;
    }

    public static Location parseCoordinate(Player player, String input) {
        String[] parts = input.split(",");
        if (parts.length != 3) throw new IllegalArgumentException("Koordinatenformat: x,y,z (z. B. 100,64,-20)");
        try {
            return new Location(player.getWorld(), Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Koordinaten müssen ganze Zahlen sein (x,y,z).");
        }
    }
}

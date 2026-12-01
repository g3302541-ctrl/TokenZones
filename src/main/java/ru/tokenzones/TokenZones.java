package ru.tokenzones;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

public final class TokenZones extends JavaPlugin implements Listener, TabExecutor {

    // ====================== Типы и структуры ======================

    enum ZType { PUMPKIN, COOP, RANGE, BERRY, FISHING, GRAVE, BOSS, PARKOUR, NONE }

    static final class Zone {
        final int id;
        final String world;
        final int minX, minY, minZ, maxX, maxY, maxZ;
        ZType type = ZType.NONE;
        boolean hasStart;
        double sx, sy, sz;
        float syaw, spitch;
        boolean hasFinish;
        int fx, fy, fz;

        Zone(int id, String world, int ax, int ay, int az, int bx, int by, int bz) {
            this.id = id;
            this.world = world;
            this.minX = Math.min(ax, bx);
            this.minY = Math.min(ay, by);
            this.minZ = Math.min(az, bz);
            this.maxX = Math.max(ax, bx);
            this.maxY = Math.max(ay, by);
            this.maxZ = Math.max(az, bz);
        }

        boolean contains(Location l) {
            return l.getWorld() != null
                    && l.getWorld().getName().equals(world)
                    && l.getBlockX() >= minX && l.getBlockX() <= maxX
                    && l.getBlockY() >= minY && l.getBlockY() <= maxY
                    && l.getBlockZ() >= minZ && l.getBlockZ() <= maxZ;
        }
    }

    static final class Combo {
        int count;
        long last;
    }

    // ====================== Поля ======================

    private static final Set<Material> PUMPKIN_BLOCKS = Set.of(Material.PUMPKIN, Material.MELON, Material.JACK_O_LANTERN);
    private static final Set<Material> GRAVE_BLOCKS = Set.of(Material.SOUL_SAND);
    private static final Set<Material> BERRY_BLOCKS = Set.of(Material.SWEET_BERRY_BUSH);

    private final Map<Integer, Zone> zones = new TreeMap<>();
    private final Map<UUID, Location> pos1 = new HashMap<>();
    private final Map<UUID, Location> pos2 = new HashMap<>();
    private final Map<UUID, Combo> combos = new HashMap<>();
    private final Map<String, Long> targetCooldown = new HashMap<>();
    private final Map<Location, BlockData> pending = new HashMap<>();
    private final Random rnd = new Random();
    private final Map<UUID, Map<UUID, Double>> bossDamage = new HashMap<>();
    private final Map<Integer, Long> nextBossSpawn = new HashMap<>();
    private final Map<UUID, Long> runStart = new HashMap<>();
    private final Set<UUID> parkourBusy = new HashSet<>();

    private NamespacedKey tokenKey;
    private NamespacedKey chickenKey;
    private NamespacedKey goldKey;
    private NamespacedKey bossKey;
    private File dataFile;

    // ====================== Жизненный цикл ======================

    @Override
    public void onEnable() {
        saveDefaultConfig();
        tokenKey = new NamespacedKey(this, "token_zone");
        chickenKey = new NamespacedKey(this, "coop_chicken");
        goldKey = new NamespacedKey(this, "golden");
        bossKey = new NamespacedKey(this, "boss");
        dataFile = new File(getDataFolder(), "zones.yml");
        loadZones();

        getServer().getPluginManager().registerEvents(this, this);
        for (String name : List.of("tokenzone", "tokens")) {
            if (getCommand(name) != null) {
                getCommand(name).setExecutor(this);
                getCommand(name).setTabCompleter(this);
            }
        }

        long interval = Math.max(10L, getConfig().getLong("balance.coop-spawn-interval-ticks", 40L));
        Bukkit.getScheduler().runTaskTimer(this, this::tickCoops, 40L, interval);
        Bukkit.getScheduler().runTaskTimer(this, this::tickBosses, 100L, 100L);
        Bukkit.getScheduler().runTaskLater(this, this::refreshBossChunks, 20L);
        getLogger().info("TokenZones включён. Локаций загружено: " + zones.size());
    }

    @Override
    public void onDisable() {
        // Вернуть все сломанные блоки, чтобы они не пропали насовсем
        for (Map.Entry<Location, BlockData> en : new HashMap<>(pending).entrySet()) {
            Block b = en.getKey().getBlock();
            if (b.getType().isAir()) {
                b.setBlockData(en.getValue(), false);
            }
        }
        pending.clear();
    }

    // ====================== Утилиты ======================

    private Component txt(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s).decoration(TextDecoration.ITALIC, false);
    }

    private void msg(CommandSender to, String s) {
        to.sendMessage(txt("&8[&6Токены&8] &f" + s));
    }

    private ConfigurationSection zoneCfg(int id) {
        ConfigurationSection s = getConfig().getConfigurationSection("zones." + id);
        return s != null ? s : new MemoryConfiguration();
    }

    private ZType parseType(int id) {
        try {
            return ZType.valueOf(zoneCfg(id).getString("type", "NONE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ZType.NONE;
        }
    }

    private int amt(double v) {
        double mult = getConfig().getDouble("balance.token-multiplier", 1.0);
        return Math.max(1, (int) Math.round(v * mult));
    }

    private Zone zoneAt(Location l) {
        for (Zone z : zones.values()) {
            if (z.type != ZType.NONE && z.contains(l)) {
                return z;
            }
        }
        return null;
    }

    private boolean isBuilder(Player p) {
        return p.hasPermission("tokenzones.admin") && p.getGameMode() == GameMode.CREATIVE;
    }

    private boolean hasTool(Player p, String... suffixes) {
        String n = p.getInventory().getItemInMainHand().getType().name();
        for (String suf : suffixes) {
            if (n.endsWith(suf)) {
                return true;
            }
        }
        return false;
    }

    private Integer parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private Set<Material> graveBlocks(ConfigurationSection s) {
        List<String> names = s.getStringList("blocks");
        if (names.isEmpty()) {
            return GRAVE_BLOCKS;
        }
        Set<Material> out = new HashSet<>();
        for (String n : names) {
            Material mm = Material.matchMaterial(n);
            if (mm != null) {
                out.add(mm);
            }
        }
        return out;
    }

    // ====================== Сохранение локаций ======================

    private void loadZones() {
        zones.clear();
        if (!dataFile.exists()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection root = y.getConfigurationSection("zones");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            Integer id = parseInt(key);
            ConfigurationSection s = root.getConfigurationSection(key);
            if (id == null || s == null) {
                continue;
            }
            Zone z = new Zone(id, s.getString("world", "world"),
                    s.getInt("x1"), s.getInt("y1"), s.getInt("z1"),
                    s.getInt("x2"), s.getInt("y2"), s.getInt("z2"));
            z.type = parseType(id);
            if (s.contains("start.x")) {
                z.hasStart = true;
                z.sx = s.getDouble("start.x");
                z.sy = s.getDouble("start.y");
                z.sz = s.getDouble("start.z");
                z.syaw = (float) s.getDouble("start.yaw");
                z.spitch = (float) s.getDouble("start.pitch");
            }
            if (s.contains("finish.x")) {
                z.hasFinish = true;
                z.fx = s.getInt("finish.x");
                z.fy = s.getInt("finish.y");
                z.fz = s.getInt("finish.z");
            }
            zones.put(id, z);
        }
    }

    private void saveZones() {
        YamlConfiguration y = new YamlConfiguration();
        for (Zone z : zones.values()) {
            String p = "zones." + z.id + ".";
            y.set(p + "world", z.world);
            y.set(p + "x1", z.minX);
            y.set(p + "y1", z.minY);
            y.set(p + "z1", z.minZ);
            y.set(p + "x2", z.maxX);
            y.set(p + "y2", z.maxY);
            y.set(p + "z2", z.maxZ);
            if (z.hasStart) {
                y.set(p + "start.x", z.sx);
                y.set(p + "start.y", z.sy);
                y.set(p + "start.z", z.sz);
                y.set(p + "start.yaw", z.syaw);
                y.set(p + "start.pitch", z.spitch);
            }
            if (z.hasFinish) {
                y.set(p + "finish.x", z.fx);
                y.set(p + "finish.y", z.fy);
                y.set(p + "finish.z", z.fz);
            }
        }
        try {
            getDataFolder().mkdirs();
            y.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Не удалось сохранить zones.yml: " + ex.getMessage());
        }
    }

    // ====================== Токены ======================

    private ItemStack token(int zone, int amount) {
        ConfigurationSection s = zoneCfg(zone);
        Material m = Material.matchMaterial(s.getString("token-material", "ORANGE_DYE"));
        if (m == null) {
            m = Material.ORANGE_DYE;
        }
        ItemStack it = new ItemStack(m, Math.max(1, Math.min(amount, 64)));
        ItemMeta meta = it.getItemMeta();
        meta.displayName(txt(s.getString("token-name", "&6Токен " + zone + "-й локации")));
        meta.lore(List.of(
                txt("&7Валюта локации: &f" + s.getString("name", "Локация " + zone))));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(tokenKey, PersistentDataType.INTEGER, zone);
        it.setItemMeta(meta);
        return it;
    }

    private boolean isToken(ItemStack it, int zone) {
        if (it == null || !it.hasItemMeta()) {
            return false;
        }
        Integer z = it.getItemMeta().getPersistentDataContainer().get(tokenKey, PersistentDataType.INTEGER);
        return z != null && z == zone;
    }

    private int countTokens(Player p, int zone) {
        int n = 0;
        for (ItemStack it : p.getInventory().getContents()) {
            if (isToken(it, zone)) {
                n += it.getAmount();
            }
        }
        return n;
    }

    private void removeTokens(Player p, int zone, int amount) {
        int left = amount;
        ItemStack[] contents = p.getInventory().getContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack it = contents[i];
            if (isToken(it, zone)) {
                int take = Math.min(left, it.getAmount());
                it.setAmount(it.getAmount() - take);
                if (it.getAmount() <= 0) {
                    p.getInventory().setItem(i, null);
                }
                left -= take;
            }
        }
    }

    private void giveTokens(Player p, int zone, int amount, String extra) {
        int remaining = amount;
        while (remaining > 0) {
            int part = Math.min(remaining, 64);
            Map<Integer, ItemStack> leftovers = p.getInventory().addItem(token(zone, part));
            for (ItemStack it : leftovers.values()) {
                p.getWorld().dropItem(p.getLocation(), it);
            }
            remaining -= part;
        }
        String name = zoneCfg(zone).getString("token-name", "Токен " + zone + "-й локации");
        p.sendActionBar(txt("&e+" + amount + " " + name + (extra == null ? "" : extra)));
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.4f, 1.5f);
    }

    // ====================== Ломание блоков и восстановление ======================

    private void harvest(Block b, long ticks) {
        BlockData data = b.getBlockData().clone();
        if (b.getType() == Material.SWEET_BERRY_BUSH && data instanceof Ageable a) {
            a.setAge(a.getMaximumAge());
        }
        Location loc = b.getLocation();
        b.getWorld().spawnParticle(Particle.BLOCK, loc.clone().add(0.5, 0.5, 0.5), 15, 0.25, 0.25, 0.25,
                b.getBlockData());
        b.setType(Material.AIR, false);
        pending.put(loc, data);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            BlockData d = pending.remove(loc);
            if (d == null) {
                return;
            }
            Block bb = loc.getBlock();
            if (bb.getType().isAir()) {
                bb.setBlockData(d, false);
            }
        }, Math.max(1L, ticks));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        Zone z = zoneAt(b.getLocation());
        if (z == null) {
            return;
        }
        Player p = e.getPlayer();
        if (isBuilder(p)) {
            return;
        }
        e.setCancelled(true);

        Material m = b.getType();
        ConfigurationSection s = zoneCfg(z.id);
        long respawn = s.getLong("respawn-ticks", 20L);

        switch (z.type) {
            case PUMPKIN -> {
                if (!PUMPKIN_BLOCKS.contains(m)) {
                    return;
                }
                if (!hasTool(p, "_AXE")) {
                    p.sendActionBar(txt("&cНужен топор"));
                    return;
                }
                int amount = m == Material.JACK_O_LANTERN
                        ? amt(s.getDouble("jack-reward", 5))
                        : amt(s.getDouble("reward", 1));
                harvest(b, respawn);
                giveTokens(p, z.id, amount, m == Material.JACK_O_LANTERN ? " &6(светильник Джека!)" : null);
            }
            case BERRY -> {
                if (m != Material.SWEET_BERRY_BUSH) {
                    return;
                }
                harvest(b, respawn);
                giveTokens(p, z.id, amt(s.getDouble("reward", 1)), null);
            }
            case GRAVE -> {
                if (!graveBlocks(s).contains(m)) {
                    return;
                }
                if (!hasTool(p, "_SHOVEL")) {
                    p.sendActionBar(txt("&cНужна лопата"));
                    return;
                }
                harvest(b, respawn);
                giveTokens(p, z.id, amt(s.getDouble("reward", 1)), null);
            }
            default -> {
                // в остальных локациях блоки просто защищены
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (zoneAt(e.getBlock().getLocation()) != null && !isBuilder(e.getPlayer())) {
            e.setCancelled(true);
        }
    }

    // ====================== Курятник ======================

    private void tickCoops() {
        for (Zone z : zones.values()) {
            if (z.type != ZType.COOP) {
                continue;
            }
            World w = Bukkit.getWorld(z.world);
            if (w == null) {
                continue;
            }
            Location center = new Location(w, (z.minX + z.maxX) / 2.0, (z.minY + z.maxY) / 2.0,
                    (z.minZ + z.maxZ) / 2.0);
            if (!w.isChunkLoaded(center.getBlockX() >> 4, center.getBlockZ() >> 4)) {
                continue;
            }
            if (w.getNearbyPlayers(center, zoneCfg(z.id).getDouble("player-radius", 32)).isEmpty()) {
                continue;
            }
            ConfigurationSection s = zoneCfg(z.id);
            int max = s.getInt("max-chickens", 10);
            int count = 0;
            for (Chicken ch : w.getEntitiesByClass(Chicken.class)) {
                if (ch.getPersistentDataContainer().has(chickenKey, PersistentDataType.INTEGER)
                        && z.contains(ch.getLocation())) {
                    count++;
                }
            }
            int toSpawn = Math.min(max - count, s.getInt("spawn-per-cycle", 1));
            for (int i = 0; i < toSpawn; i++) {
                spawnChicken(z, w, s);
            }
        }
    }

    private void spawnChicken(Zone z, World w, ConfigurationSection s) {
        for (int attempt = 0; attempt < 15; attempt++) {
            int x = z.minX + rnd.nextInt(z.maxX - z.minX + 1);
            int zz = z.minZ + rnd.nextInt(z.maxZ - z.minZ + 1);
            for (int y = z.minY - 1; y <= z.maxY - 2; y++) {
                Block floor = w.getBlockAt(x, y, zz);
                Block a1 = w.getBlockAt(x, y + 1, zz);
                Block a2 = w.getBlockAt(x, y + 2, zz);
                if (floor.getType().isSolid() && a1.isPassable() && a2.isPassable() && !a1.isLiquid()) {
                    boolean golden = rnd.nextDouble() < s.getDouble("golden-chance", 0.03);
                    Location loc = new Location(w, x + 0.5, y + 1, zz + 0.5);
                    final int zoneId = z.id;
                    w.spawn(loc, Chicken.class, ch -> {
                        ch.setAdult();
                        ch.setAgeLock(true);
                        ch.setRemoveWhenFarAway(false);
                        ch.getPersistentDataContainer().set(chickenKey, PersistentDataType.INTEGER, zoneId);
                        if (golden) {
                            ch.getPersistentDataContainer().set(goldKey, PersistentDataType.BYTE, (byte) 1);
                            ch.customName(txt("&6Золотой цыплёнок"));
                            ch.setCustomNameVisible(true);
                            ch.setGlowing(true);
                        }
                    });
                    return;
                }
            }
        }
    }

    @EventHandler
    public void onChickenEgg(EntityDropItemEvent e) {
        if (e.getEntity() instanceof Chicken ch
                && ch.getPersistentDataContainer().has(chickenKey, PersistentDataType.INTEGER)) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onChickenDeath(EntityDeathEvent e) {
        LivingEntity le = e.getEntity();
        if (!(le instanceof Chicken)) {
            return;
        }
        Integer zid = le.getPersistentDataContainer().get(chickenKey, PersistentDataType.INTEGER);
        if (zid == null) {
            return;
        }
        e.getDrops().clear();
        e.setDroppedExp(0);
        Player p = le.getKiller();
        if (p == null) {
            return;
        }
        if (!hasTool(p, "_SWORD")) {
            p.sendActionBar(txt("&cНужен меч, чтобы получить токены"));
            return;
        }
        ConfigurationSection s = zoneCfg(zid);
        Combo cb = combos.computeIfAbsent(p.getUniqueId(), k -> new Combo());
        long now = System.currentTimeMillis();
        if (now - cb.last <= s.getLong("combo-window-ms", 3000L)) {
            cb.count++;
        } else {
            cb.count = 1;
        }
        cb.last = now;
        double mult = Math.min(s.getDouble("combo-max", 2.5),
                1.0 + s.getDouble("combo-step", 0.1) * (cb.count - 1));
        boolean golden = le.getPersistentDataContainer().has(goldKey, PersistentDataType.BYTE);
        double base = golden ? s.getDouble("golden-reward", 15) : s.getDouble("reward", 2);
        int amount = amt(base * mult);
        StringBuilder extra = new StringBuilder();
        if (golden) {
            extra.append(" &6(Золотой цыплёнок!)");
        }
        if (cb.count > 1) {
            extra.append(String.format(Locale.US, " &7(комбо x%.1f)", mult));
        }
        giveTokens(p, zid, amount, extra.toString());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        combos.remove(e.getPlayer().getUniqueId());
        runStart.remove(e.getPlayer().getUniqueId());
        parkourBusy.remove(e.getPlayer().getUniqueId());
    }

    // ====================== Тир ======================

    @EventHandler
    public void onProjectileHit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof AbstractArrow arrow)) {
            return;
        }
        Block hit = e.getHitBlock();
        if (hit == null || hit.getType() != Material.TARGET) {
            return;
        }
        if (!(arrow.getShooter() instanceof Player p)) {
            return;
        }
        Zone z = zoneAt(hit.getLocation());
        if (z == null || z.type != ZType.RANGE) {
            return;
        }
        ConfigurationSection s = zoneCfg(z.id);
        String key = hit.getWorld().getName() + ":" + hit.getX() + ":" + hit.getY() + ":" + hit.getZ();
        long now = System.currentTimeMillis();
        Long until = targetCooldown.get(key);
        arrow.remove();
        double minDist = s.getDouble("min-distance", 10);
        if (p.getWorld().equals(hit.getWorld())
                && p.getLocation().distance(hit.getLocation().add(0.5, 0.5, 0.5)) < minDist) {
            p.sendActionBar(txt("&cОтойди дальше: нужно минимум " + (int) minDist + " м"));
            return;
        }
        if (until != null && now < until) {
            p.sendActionBar(txt("&7Мишень ещё восстанавливается..."));
            return;
        }
        targetCooldown.put(key, now + (long) (s.getDouble("target-cooldown-sec", 3) * 1000));

        Location center = hit.getLocation().add(0.5, 0.5, 0.5);
        Vector rel = arrow.getLocation().toVector().subtract(center.toVector());
        BlockFace f = e.getHitBlockFace();
        double off;
        if (f == BlockFace.UP || f == BlockFace.DOWN) {
            off = Math.hypot(rel.getX(), rel.getZ());
        } else if (f == BlockFace.NORTH || f == BlockFace.SOUTH) {
            off = Math.hypot(rel.getX(), rel.getY());
        } else if (f == BlockFace.EAST || f == BlockFace.WEST) {
            off = Math.hypot(rel.getY(), rel.getZ());
        } else {
            off = rel.length();
        }
        boolean bullseye = off <= s.getDouble("bullseye-radius", 0.15);
        double dist = p.getLocation().distance(center);
        double value = s.getDouble("reward", 1) * (1.0 + dist / s.getDouble("distance-divisor", 12));
        if (bullseye) {
            value *= s.getDouble("bullseye-multiplier", 3);
        }
        hit.getWorld().spawnParticle(Particle.CRIT, center, 10, 0.3, 0.3, 0.3, 0.1);
        giveTokens(p, z.id, amt(value),
                (bullseye ? " &c(ЯБЛОЧКО!)" : "") + String.format(Locale.US, " &7(%.0f м)", dist));
    }

    // ====================== Рыбалка ======================

    @EventHandler
    public void onFish(PlayerFishEvent e) {
        Player p = e.getPlayer();
        Zone z = zoneAt(p.getLocation());
        if (z == null || z.type != ZType.FISHING) {
            return;
        }
        ConfigurationSection s = zoneCfg(z.id);
        switch (e.getState()) {
            case FISHING -> {
                FishHook h = e.getHook();
                int min = s.getInt("min-wait-ticks", 15);
                int max = Math.max(min + 1, s.getInt("max-wait-ticks", 40));
                h.setMinWaitTime(min);
                h.setMaxWaitTime(max);
            }
            case CAUGHT_FISH -> {
                if (!(e.getCaught() instanceof Item item)) {
                    return;
                }
                boolean gold = rnd.nextDouble() < s.getDouble("golden-chance", 0.04);
                double base = s.getDouble("reward", 3);
                if (gold) {
                    base *= s.getDouble("golden-multiplier", 10);
                }
                int amount = Math.min(64, amt(base));
                item.setItemStack(token(z.id, amount));
                e.setExpToDrop(0);
                p.sendActionBar(txt(gold ? "&6Золотая рыбка! &e+" + amount + " токенов" : "&e+" + amount + " токенов"));
                if (gold) {
                    p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.5f);
                }
            }
            default -> {
            }
        }
    }

    // ====================== Паркур ======================

    private void sendToStart(Player p, Zone z) {
        UUID id = p.getUniqueId();
        if (!parkourBusy.add(id)) {
            return;
        }
        Bukkit.getScheduler().runTask(this, () -> {
            World w = Bukkit.getWorld(z.world);
            if (w != null && p.isOnline()) {
                p.teleport(new Location(w, z.sx, z.sy, z.sz, z.syaw, z.spitch));
                p.setFallDistance(0f);
                p.setVelocity(new Vector(0, 0, 0));
                runStart.put(id, System.currentTimeMillis());
            }
            parkourBusy.remove(id);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onParkourMove(PlayerMoveEvent e) {
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null || to.getWorld() == null) {
            return;
        }
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY()
                && from.getBlockZ() == to.getBlockZ()) {
            return;
        }
        Player p = e.getPlayer();
        boolean exempt = p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR
                || p.isFlying();
        for (Zone z : zones.values()) {
            if (z.type != ZType.PARKOUR || !to.getWorld().getName().equals(z.world)) {
                continue;
            }
            int x = to.getBlockX();
            int y = to.getBlockY();
            int zz = to.getBlockZ();
            if (x < z.minX || x > z.maxX || zz < z.minZ || zz > z.maxZ) {
                runStart.remove(p.getUniqueId());
                continue;
            }
            boolean atFinish = z.hasFinish && z.fx == x && z.fz == zz && y >= z.fy && y <= z.fy + 2;
            if (exempt) {
                if (atFinish) {
                    p.sendActionBar(txt("&7Финиш. В креативе и в полёте токены не выдаются"));
                }
                return;
            }
            if (y < z.minY) {
                if (z.hasStart && y >= z.minY - 64) {
                    sendToStart(p, z); // упал — на старт
                }
                return;
            }
            long now = System.currentTimeMillis();
            runStart.putIfAbsent(p.getUniqueId(), now);
            if (atFinish && !parkourBusy.contains(p.getUniqueId())) {
                ConfigurationSection s = zoneCfg(z.id);
                long minMs = (long) (s.getDouble("min-time-seconds", 5) * 1000);
                long elapsed = now - runStart.getOrDefault(p.getUniqueId(), now);
                if (elapsed < minMs) {
                    p.sendActionBar(txt("&cСлишком быстро, пройди паркур с самого начала"));
                } else {
                    giveTokens(p, z.id, amt(s.getDouble("reward", 15)), " &7(финиш!)");
                }
                if (z.hasStart) {
                    sendToStart(p, z);
                } else {
                    runStart.put(p.getUniqueId(), now);
                }
            }
            return;
        }
    }

    private Zone parkourZone(CommandSender sender, String[] args) {
        Integer id = args.length > 1 ? parseInt(args[1]) : null;
        Zone z = id == null ? null : zones.get(id);
        if (z == null || z.type != ZType.PARKOUR) {
            msg(sender, "&cНужна созданная зона типа PARKOUR: /tz " + args[0] + " <номер>");
            return null;
        }
        return z;
    }

    // ====================== Босс ======================

    private Location findSpot(World w, Zone z, int x, int zz) {
        for (int y = z.minY - 1; y <= z.maxY - 2; y++) {
            Block floor = w.getBlockAt(x, y, zz);
            Block a1 = w.getBlockAt(x, y + 1, zz);
            Block a2 = w.getBlockAt(x, y + 2, zz);
            if (floor.getType().isSolid() && a1.isPassable() && a2.isPassable() && !a1.isLiquid()) {
                return new Location(w, x + 0.5, y + 1, zz + 0.5);
            }
        }
        return null;
    }

    private LivingEntity findBoss(Zone z, World w) {
        LivingEntity found = null;
        for (LivingEntity le : w.getLivingEntities()) {
            Integer id = le.getPersistentDataContainer().get(bossKey, PersistentDataType.INTEGER);
            if (id == null || id != z.id || le.isDead()) {
                continue;
            }
            if (found == null) {
                found = le;
            } else {
                le.remove(); // лишний босс — убираем, должен быть только один
            }
        }
        return found;
    }

    private void refreshBossChunks() {
        for (World w : Bukkit.getWorlds()) {
            w.removePluginChunkTickets(this);
        }
        for (Zone z : zones.values()) {
            if (z.type != ZType.BOSS) {
                continue;
            }
            World w = Bukkit.getWorld(z.world);
            if (w == null) {
                continue;
            }
            int chunks = ((z.maxX >> 4) - (z.minX >> 4) + 1) * ((z.maxZ >> 4) - (z.minZ >> 4) + 1);
            if (chunks > 36) {
                getLogger().warning("Арена босса (локация " + z.id + ") занимает " + chunks
                        + " чанков, все они будут всегда загружены. Лучше сделать арену меньше.");
            }
            for (int cx = z.minX >> 4; cx <= z.maxX >> 4; cx++) {
                for (int cz = z.minZ >> 4; cz <= z.maxZ >> 4; cz++) {
                    w.addPluginChunkTicket(cx, cz, this);
                }
            }
        }
    }

    private void tickBosses() {
        long now = System.currentTimeMillis();
        for (Zone z : zones.values()) {
            if (z.type != ZType.BOSS) {
                continue;
            }
            World w = Bukkit.getWorld(z.world);
            if (w == null) {
                continue;
            }
            LivingEntity boss = findBoss(z, w);
            if (boss != null && !z.contains(boss.getLocation())) {
                Location back = findSpot(w, z, (z.minX + z.maxX) / 2, (z.minZ + z.maxZ) / 2);
                if (back != null) {
                    boss.teleport(back);
                }
            }
            long interval = (long) (zoneCfg(z.id).getDouble("spawn-interval-minutes", 30) * 60_000L);
            Long next = nextBossSpawn.get(z.id);
            if (next == null) {
                nextBossSpawn.put(z.id, now + interval);
                continue;
            }
            if (now < next) {
                continue;
            }
            nextBossSpawn.put(z.id, now + interval);
            if (boss != null) {
                continue; // старый босс ещё жив — новый не спавним
            }
            if (!spawnBoss(z)) {
                nextBossSpawn.put(z.id, now + 60_000L); // повтор через минуту
            }
        }
    }

    private boolean spawnBoss(Zone z) {
        World w = Bukkit.getWorld(z.world);
        if (w == null) {
            return false;
        }
        ConfigurationSection s = zoneCfg(z.id);
        EntityType et;
        try {
            et = EntityType.valueOf(s.getString("entity", "WITHER_SKELETON").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            et = EntityType.WITHER_SKELETON;
        }
        Location loc = findSpot(w, z, (z.minX + z.maxX) / 2, (z.minZ + z.maxZ) / 2);
        for (int i = 0; loc == null && i < 20; i++) {
            loc = findSpot(w, z, z.minX + rnd.nextInt(z.maxX - z.minX + 1), z.minZ + rnd.nextInt(z.maxZ - z.minZ + 1));
        }
        if (loc == null) {
            getLogger().warning("Не нашлось места для босса в локации " + z.id + " (нужен пол и 2 блока воздуха).");
            return false;
        }
        Entity ent = w.spawnEntity(loc, et);
        if (!(ent instanceof LivingEntity le)) {
            ent.remove();
            return false;
        }
        String name = s.getString("boss-name", "Босс");
        le.customName(txt("&c" + name));
        le.setCustomNameVisible(true);
        le.setRemoveWhenFarAway(false);
        le.setPersistent(true);
        le.getPersistentDataContainer().set(bossKey, PersistentDataType.INTEGER, z.id);
        double hp = Math.max(1, s.getDouble("health", 1000));
        AttributeInstance attr = le.getAttribute(Attribute.MAX_HEALTH);
        if (attr != null) {
            try {
                attr.setBaseValue(hp);
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Серверу не нравится столько здоровья. Подними лимит в spigot.yml (attribute.maxHealth.max).");
            }
            le.setHealth(Math.min(attr.getValue(), hp));
        }
        Bukkit.broadcast(txt("&8[&6Токены&8] &cБосс &f" + name + " &cпоявился: " + s.getString("name", "локация " + z.id)));
        return true;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBossDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof LivingEntity boss)
                || !boss.getPersistentDataContainer().has(bossKey, PersistentDataType.INTEGER)) {
            return;
        }
        Player damager = null;
        if (e.getDamager() instanceof Player pl) {
            damager = pl;
        } else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player shooter) {
            damager = shooter;
        }
        if (damager == null) {
            return;
        }
        double dmg = Math.min(e.getFinalDamage(), boss.getHealth());
        bossDamage.computeIfAbsent(boss.getUniqueId(), k -> new HashMap<>())
                .merge(damager.getUniqueId(), dmg, Double::sum);
    }

    @EventHandler
    public void onBossDeath(EntityDeathEvent e) {
        LivingEntity le = e.getEntity();
        Integer zid = le.getPersistentDataContainer().get(bossKey, PersistentDataType.INTEGER);
        if (zid == null) {
            return;
        }
        e.getDrops().clear();
        e.setDroppedExp(0);
        Map<UUID, Double> dmg = bossDamage.remove(le.getUniqueId());
        ConfigurationSection s = zoneCfg(zid);
        Bukkit.broadcast(txt("&8[&6Токены&8] &cБосс &f" + s.getString("boss-name", "Босс") + " &cубит!"));
        if (dmg == null) {
            return;
        }
        List<Map.Entry<Player, Double>> online = new ArrayList<>();
        double sum = 0;
        for (Map.Entry<UUID, Double> en : dmg.entrySet()) {
            Player pl = Bukkit.getPlayer(en.getKey());
            if (pl != null) {
                online.add(Map.entry(pl, en.getValue()));
                sum += en.getValue();
            }
        }
        if (online.isEmpty() || sum <= 0) {
            return;
        }
        online.sort((x, y) -> Double.compare(y.getValue(), x.getValue()));
        int total = Math.max(1, s.getInt("reward-stacks", 4)) * 64;
        int[] shares = new int[online.size()];
        int given = 0;
        for (int i = 0; i < shares.length; i++) {
            shares[i] = (int) Math.floor(total * (online.get(i).getValue() / sum));
            given += shares[i];
        }
        shares[0] += total - given; // остаток от округления — тому, кто нанёс больше всех
        for (int i = 0; i < shares.length; i++) {
            if (shares[i] > 0) {
                giveTokens(online.get(i).getKey(), zid, shares[i], " &7(награда за босса)");
            }
        }
    }

    // ====================== Команды ======================

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        switch (cmd.getName().toLowerCase(Locale.ROOT)) {
            case "tokens":
                return cmdTokens(sender);
            case "tokenzone":
                return cmdZone(sender, args);
            default:
                return false;
        }
    }

    private boolean cmdTokens(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Только для игроков.");
            return true;
        }
        ConfigurationSection root = getConfig().getConfigurationSection("zones");
        boolean any = false;
        if (root != null) {
            for (String key : root.getKeys(false)) {
                Integer id = parseInt(key);
                if (id == null) {
                    continue;
                }
                int n = countTokens(p, id);
                if (n > 0) {
                    any = true;
                    p.sendMessage(txt("&7" + root.getString(key + ".name", "Локация " + id) + ": &e" + n));
                }
            }
        }
        if (!any) {
            msg(p, "У тебя пока нет токенов.");
        }
        return true;
    }

    private boolean cmdZone(CommandSender sender, String[] args) {
        Player p = sender instanceof Player pl ? pl : null;
        if (args.length == 0) {
            msg(sender, "/tz pos1 | pos2 | create <1-9> | delete <1-9> | list | give <игрок> <локация> <кол-во> | setstart <номер> | setfinish <номер> | check <номер> | boss <номер> | reload");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "pos1" -> {
                if (p == null) {
                    sender.sendMessage("Только для игроков.");
                    return true;
                }
                pos1.put(p.getUniqueId(), p.getLocation().getBlock().getLocation());
                msg(p, "Точка 1 установлена.");
            }
            case "pos2" -> {
                if (p == null) {
                    sender.sendMessage("Только для игроков.");
                    return true;
                }
                pos2.put(p.getUniqueId(), p.getLocation().getBlock().getLocation());
                msg(p, "Точка 2 установлена.");
            }
            case "create" -> {
                if (p == null) {
                    sender.sendMessage("Только для игроков.");
                    return true;
                }
                Integer id = args.length > 1 ? parseInt(args[1]) : null;
                if (id == null || id < 1 || id > 9) {
                    msg(p, "&cУкажи номер локации 1-9.");
                    return true;
                }
                if (!getConfig().isConfigurationSection("zones." + id)) {
                    msg(p, "&cЛокации " + id + " нет в config.yml.");
                    return true;
                }
                Location a = pos1.get(p.getUniqueId());
                Location b = pos2.get(p.getUniqueId());
                if (a == null || b == null || a.getWorld() == null || !a.getWorld().equals(b.getWorld())) {
                    msg(p, "&cСначала поставь /tz pos1 и /tz pos2 в одном мире.");
                    return true;
                }
                Zone z = new Zone(id, a.getWorld().getName(), a.getBlockX(), a.getBlockY(), a.getBlockZ(),
                        b.getBlockX(), b.getBlockY(), b.getBlockZ());
                z.type = parseType(id);
                zones.put(id, z);
                saveZones();
                refreshBossChunks();
                msg(p, "&aЛокация " + id + " создана. Тип: &e" + z.type
                        + (z.type == ZType.NONE ? " &c(тип NONE — локация пока ничего не делает)" : "")
                        + (z.type == ZType.PARKOUR ? " &7Теперь: /tz setstart " + id + " и /tz setfinish " + id : ""));
            }
            case "delete" -> {
                Integer id = args.length > 1 ? parseInt(args[1]) : null;
                if (id == null || zones.remove(id) == null) {
                    msg(sender, "&cТакой локации нет.");
                    return true;
                }
                saveZones();
                refreshBossChunks();
                msg(sender, "Локация " + id + " удалена.");
            }
            case "list" -> {
                if (zones.isEmpty()) {
                    msg(sender, "Локаций нет.");
                }
                for (Zone z : zones.values()) {
                    sender.sendMessage(txt("&7#" + z.id + " &f" + z.type + " &8[" + z.world + "] "
                            + z.minX + "," + z.minY + "," + z.minZ + " -> " + z.maxX + "," + z.maxY + "," + z.maxZ));
                }
            }
            case "give" -> {
                if (args.length < 4) {
                    msg(sender, "&c/tz give <игрок> <локация> <кол-во>");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                Integer id = parseInt(args[2]);
                Integer n = parseInt(args[3]);
                if (target == null || id == null || n == null || n < 1) {
                    msg(sender, "&cНеверные аргументы.");
                    return true;
                }
                giveTokens(target, id, n, null);
                msg(sender, "Выдано " + n + " токенов локации " + id + " игроку " + target.getName());
            }
            case "setstart" -> {
                Zone z = parkourZone(sender, args);
                if (z == null) {
                    return true;
                }
                if (p == null) {
                    sender.sendMessage("Только для игроков.");
                    return true;
                }
                Location l = p.getLocation();
                z.hasStart = true;
                z.sx = l.getX();
                z.sy = l.getY();
                z.sz = l.getZ();
                z.syaw = l.getYaw();
                z.spitch = l.getPitch();
                saveZones();
                msg(p, "Старт паркура установлен (с твоим направлением взгляда).");
            }
            case "setfinish" -> {
                Zone z = parkourZone(sender, args);
                if (z == null) {
                    return true;
                }
                if (p == null) {
                    sender.sendMessage("Только для игроков.");
                    return true;
                }
                Block fb = p.getLocation().getBlock();
                if (fb.getType().isAir()) {
                    fb = fb.getRelative(BlockFace.DOWN);
                }
                z.hasFinish = true;
                z.fx = fb.getX();
                z.fy = fb.getY();
                z.fz = fb.getZ();
                saveZones();
                msg(p, "Финиш установлен на блоке: &e" + fb.getType() + " &7(" + fb.getX() + " " + fb.getY() + " "
                        + fb.getZ() + ")");
                if (fb.getX() < z.minX || fb.getX() > z.maxX || fb.getZ() < z.minZ || fb.getZ() > z.maxZ) {
                    msg(p, "&cВнимание: финиш вне зоны по горизонтали, расширь зону.");
                }
            }
            case "check" -> {
                Integer id = args.length > 1 ? parseInt(args[1]) : null;
                Zone z = id == null ? null : zones.get(id);
                if (z == null) {
                    msg(sender, "&cТакой локации нет: /tz check <номер>");
                    return true;
                }
                sender.sendMessage(txt("&7Зона " + z.id + ": тип &f" + z.type + "&7, мир &f" + z.world));
                sender.sendMessage(txt("&7Границы: &f" + z.minX + "," + z.minY + "," + z.minZ + " -> "
                        + z.maxX + "," + z.maxY + "," + z.maxZ));
                if (z.type == ZType.PARKOUR) {
                    sender.sendMessage(txt("&7Старт: " + (z.hasStart ? "&aесть" : "&cне задан")));
                    sender.sendMessage(txt("&7Финиш: " + (z.hasFinish
                            ? "&a" + z.fx + " " + z.fy + " " + z.fz : "&cне задан")));
                }
                if (p != null) {
                    Location l = p.getLocation();
                    sender.sendMessage(txt("&7Ты стоишь на: &f" + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ()
                            + "&7, в зоне: " + (z.contains(l) ? "&aда" : "&cнет")));
                }
            }
            case "boss" -> {
                Integer id = args.length > 1 ? parseInt(args[1]) : null;
                Zone z = id == null ? null : zones.get(id);
                if (z == null || z.type != ZType.BOSS) {
                    msg(sender, "&cНужна созданная зона типа BOSS: /tz boss <номер>");
                    return true;
                }
                World bw = Bukkit.getWorld(z.world);
                if (bw != null && findBoss(z, bw) != null) {
                    msg(sender, "&cБосс уже существует, второй не заспавнится.");
                    return true;
                }
                msg(sender, spawnBoss(z) ? "Босс заспавнен." : "&cНе удалось заспавнить босса (см. консоль).");
            }
            case "reload" -> {
                reloadConfig();
                for (Zone z : zones.values()) {
                    z.type = parseType(z.id);
                }
                refreshBossChunks();
                msg(sender, "Конфиг перезагружен.");
            }
            default -> msg(sender, "&cНеизвестная подкоманда.");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (cmd.getName().equalsIgnoreCase("tokenzone") && args.length == 1) {
            List<String> out = new ArrayList<>();
            for (String s : List.of("pos1", "pos2", "create", "delete", "list", "give", "setstart", "setfinish", "check", "boss", "reload")) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) {
                    out.add(s);
                }
            }
            return out;
        }
        return List.of();
    }
}

/*
 * AntiXag - Anti X-Ray protection for Paper/Spigot servers.
 * Copyright (C) 2026 Madoez Vn, BakiCode, Alexander Vn
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package vn.madoez.antixag;

import vn.madoez.antixag.command.AntiXagCommand;
import vn.madoez.antixag.config.AntiXagConfig;
import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.Camouflage;
import vn.madoez.antixag.engine.MsptThrottle;
import vn.madoez.antixag.gui.AntiXagGui;
import vn.madoez.antixag.lang.Messages;
import vn.madoez.antixag.listener.BlockChangeAdapter;
import vn.madoez.antixag.listener.BlockListener;
import vn.madoez.antixag.listener.ChunkPacketListener;
import vn.madoez.antixag.listener.DigGuardListener;
import vn.madoez.antixag.listener.MultiBlockChangeAdapter;
import vn.madoez.antixag.listener.TileEntityAdapter;
import vn.madoez.antixag.protocol.BlockStateRegistry;
import vn.madoez.antixag.protocol.ChunkBorderCache;
import vn.madoez.antixag.protocol.ChunkObfuscator;
import vn.madoez.antixag.protocol.HiddenStorageTracker;
import vn.madoez.antixag.protocol.PacketEventsLifecycle;
import vn.madoez.antixag.protocol.PlayerContextCache;
import vn.madoez.antixag.protocol.ServerVersion;
import vn.madoez.antixag.util.BlockPos;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Main entrypoint for AntiXag v2026.2.0 (PacketEvents 2.x, Paper/Purpur 1.21.x).
 *
 * <p>Uses the external PacketEvents plugin strictly via
 * {@link PacketEventsLifecycle} without ever invoking
 * {@code PacketEvents.setAPI()}, {@code load()}, {@code init()}, or
 * {@code terminate()}.</p>
 */
public final class AntiXagPlugin extends JavaPlugin {

    private static final int MAX_PLACED_CHUNKS_PER_WORLD = 4096;
    private static final int MAX_PLACED_PER_CHUNK = 512;

    private final AntiXagConfig config = new AntiXagConfig();
    private final PacketEventsLifecycle packetEvents = new PacketEventsLifecycle();
    private final PlayerContextCache playerContexts = new PlayerContextCache();
    private final ChunkBorderCache borderCache = new ChunkBorderCache();
    private final HiddenStorageTracker storageTracker = new HiddenStorageTracker();
    private final MsptThrottle msptThrottle = new MsptThrottle(true, 42.0, 36.0, 3);

    private final AtomicLong chunksProcessed = new AtomicLong();
    private final AtomicLong chunksSkipped = new AtomicLong();
    private final AtomicLong oresHidden = new AtomicLong();
    private final AtomicLong fakeOresPlaced = new AtomicLong();
    private final AtomicLong totalObfuscationNanos = new AtomicLong();
    private final long sessionSalt = new SecureRandom().nextLong();

    // Rolling 1-second chunk throughput telemetry
    private final AtomicLong chunksInCurrentWindow = new AtomicLong();
    private volatile double recentChunksPerSecond = 0.0;
    private volatile long lastRateSampleNanos = System.nanoTime();

    /** World UUID -> ChunkKey -> placed BlockPos set (O(1) lookup per chunk). */
    private final Map<UUID, Map<Long, Set<BlockPos>>> playerPlacedBlocks = new ConcurrentHashMap<>();

    private ServerVersion serverVersion = ServerVersion.V1_21_5;
    private ServerVersion.ChunkWireFormat wireFormat = ServerVersion.ChunkWireFormat.V1_21_5;
    private Messages messages;
    private BlockStateRegistry registry;
    private ChunkObfuscator obfuscator;
    private ChunkPacketListener chunkListener;
    private BlockChangeAdapter blockChangeAdapter;
    private MultiBlockChangeAdapter multiBlockChangeAdapter;
    private TileEntityAdapter tileEntityAdapter;
    private DigGuardListener digGuardListener;
    private BlockListener blockListener;
    private AntiXagGui gui;
    private BukkitTask cleanupTask;
    private BukkitTask monitorTask;
    private BukkitTask proximityTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getConfig().options().copyDefaults(true);
        saveResourceIfMissing("messages/en.yml");
        saveResourceIfMissing("messages/vi.yml");

        serverVersion = ServerVersion.detect();
        wireFormat = serverVersion.wireFormat();

        loadConfiguration();

        messages = new Messages(this);
        messages.load(config.language());

        AntiXagCommand.registerPermissions(this);

        // External PacketEvents lifecycle guard (never calls setAPI/load/init/terminate).
        if (!packetEvents.isReady()) {
            getLogger().severe("PacketEvents is missing or not initialized ("
                    + packetEvents.statusSummary() + "). AntiXag cannot start.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        try {
            registry = BlockStateRegistry.create(packetEvents);
        } catch (RuntimeException exception) {
            getLogger().severe("Failed to build PacketEvents block state lookup table: "
                    + exception.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        obfuscator = new ChunkObfuscator(registry, new Random(), sessionSalt, wireFormat);
        prewarmWorldLookupTables();

        chunkListener = new ChunkPacketListener(this, obfuscator);
        blockChangeAdapter = new BlockChangeAdapter(this, registry);
        multiBlockChangeAdapter = new MultiBlockChangeAdapter(this);
        tileEntityAdapter = new TileEntityAdapter(this);
        digGuardListener = new DigGuardListener(this);

        playerContexts.warmOnlinePlayers();
        registerPacketListeners();

        blockListener = new BlockListener(this);
        getServer().getPluginManager().registerEvents(blockListener, this);

        gui = new AntiXagGui(this);
        getServer().getPluginManager().registerEvents(gui, this);

        registerCommand();
        scheduleBackgroundTasks();

        logStartupReport();
    }

    @Override
    public void onDisable() {
        cancelTasks();
        packetEvents.unregisterAll();
        getServer().getScheduler().cancelTasks(this);
        playerPlacedBlocks.clear();
        playerContexts.clear();
        borderCache.clearAll();
        storageTracker.clearAll();
        Camouflage.clearCaches();
        if (obfuscator != null) {
            obfuscator.clearCaches();
        }
        if (digGuardListener != null) {
            digGuardListener.clearAll();
        }
        getLogger().info("AntiXag disabled cleanly (PacketEvents listeners unregistered).");
    }

    private void registerPacketListeners() {
        packetEvents.unregisterAll();
        if (!packetEvents.isReady()) {
            return;
        }
        packetEvents.register(chunkListener);
        packetEvents.register(blockChangeAdapter);
        packetEvents.register(multiBlockChangeAdapter);
        packetEvents.register(tileEntityAdapter);
        packetEvents.register(digGuardListener);
    }

    private void prewarmWorldLookupTables() {
        if (obfuscator == null || Bukkit.getServer() == null) {
            return;
        }
        for (World world : Bukkit.getWorlds()) {
            WorldSettings ws = config.settingsFor(world);
            if (ws != null && ws.enabled()) {
                obfuscator.lookupTable(ws, world.getEnvironment());
            }
        }
    }

    private void logStartupReport() {
        List<String> worldModes = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            WorldSettings ws = config.settingsFor(world);
            if (ws == null) {
                worldModes.add(world.getName() + "=EXCLUDED");
            } else {
                String tag = ws.enabled() ? ws.engineMode().name() : "OFF";
                if (ws.storageHidingEnabled()) {
                    tag += "+STORAGE";
                }
                worldModes.add(world.getName() + "=" + tag);
            }
        }
        String worldsLine = worldModes.isEmpty() ? "none" : String.join(", ", worldModes);
        String vniacStatus = isVniacPresent() ? "detected" : "absent";
        String report = String.format(Locale.ROOT,
                "AntiXag v%s enabled | Paper %s | Java %s | PacketEvents %s | States: %d | MSPT throttle: %s (%.1fms) | VNIAC: %s | Worlds: [%s]",
                getPluginMeta().getVersion(),
                Bukkit.getMinecraftVersion(),
                System.getProperty("java.version"),
                packetEvents.statusSummary(),
                registry.registrySize(),
                config.msptThrottleEnabled() ? "ON" : "OFF",
                config.msptThresholdMs(),
                vniacStatus,
                worldsLine);
        getLogger().info(report);
    }

    private void registerCommand() {
        PluginCommand command = getCommand("antixag");
        if (command == null) {
            getLogger().warning("Command 'antixag' is missing from plugin.yml.");
            return;
        }
        AntiXagCommand executor = new AntiXagCommand(this, messages);
        command.setExecutor(executor);
        command.setTabCompleter(executor);
    }

    private void loadConfiguration() {
        reloadConfig();
        getConfig().options().copyDefaults(true);
        config.load(getConfig(), getLogger());
        msptThrottle.configure(
                config.msptThrottleEnabled(),
                config.msptThresholdMs(),
                config.msptRecoverMs(),
                config.msptRecoverySamples());
    }

    private void cancelTasks() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        if (monitorTask != null) {
            monitorTask.cancel();
            monitorTask = null;
        }
        if (proximityTask != null) {
            proximityTask.cancel();
            proximityTask = null;
        }
    }

    private void scheduleBackgroundTasks() {
        cancelTasks();

        // 1-second MSPT throttle + chunks/sec sampler (main thread).
        lastRateSampleNanos = System.nanoTime();
        chunksInCurrentWindow.set(0);
        monitorTask = getServer().getScheduler().runTaskTimer(this, () -> {
            long now = System.nanoTime();
            long elapsedNanos = Math.max(1L, now - lastRateSampleNanos);
            lastRateSampleNanos = now;
            long count = chunksInCurrentWindow.getAndSet(0);
            recentChunksPerSecond = (count * 1_000_000_000.0) / elapsedNanos;

            double mspt = readServerMspt();
            boolean changed = msptThrottle.sample(mspt);
            if (changed) {
                getLogger().info(String.format(Locale.ROOT,
                        "MSPT throttle state changed to %s (MSPT=%.2fms, threshold=%.1fms).",
                        msptThrottle.statusLabel(), mspt, msptThrottle.thresholdMs()));
            }
        }, 20L, 20L);

        // 0.5-second main-thread proximity storage/LOS reveal scan (no-op when 0 tracked).
        proximityTask = getServer().getScheduler().runTaskTimer(this, () -> {
            if (blockChangeAdapter != null) {
                blockChangeAdapter.tickProximityStorageReveal();
            }
        }, 10L, 10L);

        int intervalSeconds = config.autosaveSeconds();
        if (intervalSeconds > 0) {
            long periodTicks = intervalSeconds * 20L;
            cleanupTask = getServer().getScheduler().runTaskTimer(this, () -> {
                if (blockChangeAdapter != null) {
                    int purged = blockChangeAdapter.purgeExpired();
                    if (purged > 0 && config.debug()) {
                        debug("Purged " + purged + " expired reveal entries.");
                    }
                }
                playerContexts.warmOnlinePlayers();
            }, periodTicks, periodTicks);
        }
    }

    private static double readServerMspt() {
        try {
            return Bukkit.getAverageTickTime();
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /**
     * Reloads configuration, language files, lookup tables, and packet listeners
     * cleanly while preserving active player reveal state.
     */
    public void reloadEverything() {
        loadConfiguration();
        Camouflage.clearCaches();
        if (messages != null) {
            messages.load(config.language());
        }
        if (registry != null && packetEvents.isReady()) {
            packetEvents.unregisterAll();
            obfuscator = new ChunkObfuscator(registry, new Random(), sessionSalt, wireFormat);
            prewarmWorldLookupTables();
            chunkListener = new ChunkPacketListener(this, obfuscator);
            if (blockChangeAdapter == null) {
                blockChangeAdapter = new BlockChangeAdapter(this, registry);
            }
            multiBlockChangeAdapter = new MultiBlockChangeAdapter(this);
            tileEntityAdapter = new TileEntityAdapter(this);
            digGuardListener = new DigGuardListener(this);

            playerContexts.warmOnlinePlayers();
            registerPacketListeners();

            if (blockListener != null) {
                HandlerList.unregisterAll(blockListener);
            }
            blockListener = new BlockListener(this);
            getServer().getPluginManager().registerEvents(blockListener, this);
        }
        scheduleBackgroundTasks();
    }

    private void saveResourceIfMissing(String path) {
        if (new java.io.File(getDataFolder(), path).exists()) {
            return;
        }
        try {
            saveResource(path, false);
        } catch (IllegalArgumentException exception) {
            getLogger().warning("Unable to save " + path + ": " + exception.getMessage());
        }
    }

    // ---- Cache & accessors ----

    public void clearPlayerCaches(UUID playerId) {
        if (playerId == null) {
            return;
        }
        playerContexts.remove(playerId);
        if (blockChangeAdapter != null) {
            blockChangeAdapter.clearPlayer(playerId);
        }
        if (digGuardListener != null) {
            digGuardListener.clearPlayer(playerId);
        }
    }

    public AntiXagConfig config() {
        return config;
    }

    public Messages messages() {
        return messages;
    }

    public PacketEventsLifecycle packetEvents() {
        return packetEvents;
    }

    public PlayerContextCache playerContexts() {
        return playerContexts;
    }

    public MsptThrottle msptThrottle() {
        return msptThrottle;
    }

    public ChunkObfuscator obfuscator() {
        return obfuscator;
    }

    public BlockStateRegistry registry() {
        return registry;
    }

    public BlockChangeAdapter revealer() {
        return blockChangeAdapter;
    }

    public DigGuardListener digGuard() {
        return digGuardListener;
    }

    public ChunkBorderCache borderCache() {
        return borderCache;
    }

    public HiddenStorageTracker storageTracker() {
        return storageTracker;
    }

    public AntiXagGui gui() {
        return gui;
    }

    public ServerVersion serverVersion() {
        return serverVersion;
    }

    public ServerVersion.ChunkWireFormat wireFormat() {
        return wireFormat;
    }

    public long sessionSalt() {
        return sessionSalt;
    }

    public boolean isVniacPresent() {
        Plugin p = Bukkit.getPluginManager().getPlugin("VNIAC");
        return p != null && p.isEnabled();
    }

    // ---- Config mutation helpers for CLI & GUI ----

    public void setDebug(boolean debug) {
        getConfig().set("settings.debug", debug);
        saveAndReloadConfig();
    }

    public void setBooleanSetting(String path, boolean value) {
        getConfig().set(path, value);
        saveAndReloadConfig();
    }

    public void setLanguage(String language) {
        getConfig().set("settings.language", language.toLowerCase(Locale.ROOT));
        saveAndReloadConfig();
        if (messages != null) {
            messages.load(config.language());
        }
    }

    public void setWorldEnabled(String worldName, boolean enabled) {
        String base = "worlds." + worldName;
        getConfig().set(base + ".enabled", enabled);
        if (!enabled) {
            getConfig().set(base + ".mode", WorldSettings.EngineMode.OFF.name());
        } else if ("OFF".equalsIgnoreCase(getConfig().getString(base + ".mode", ""))) {
            getConfig().set(base + ".mode", WorldSettings.EngineMode.HIDE.name());
        }
        saveAndReloadConfig();
    }

    public void setEngineMode(String targetSection, WorldSettings.EngineMode mode) {
        String base = "defaults".equalsIgnoreCase(targetSection)
                ? "defaults"
                : "worlds." + targetSection;
        getConfig().set(base + ".mode", mode.name());
        getConfig().set(base + ".enabled", mode != WorldSettings.EngineMode.OFF);
        saveAndReloadConfig();
    }

    public void setHideMode(String targetSection, WorldSettings.HideMode mode) {
        String base = "defaults".equalsIgnoreCase(targetSection)
                ? "defaults"
                : "worlds." + targetSection;
        getConfig().set(base + ".hide-mode", mode.name());
        saveAndReloadConfig();
    }

    public void setRevealMode(String targetSection, WorldSettings.RevealMode mode) {
        String base = "defaults".equalsIgnoreCase(targetSection)
                ? "defaults"
                : "worlds." + targetSection;
        getConfig().set(base + ".reveal-mode", mode.name());
        saveAndReloadConfig();
    }

    public void setFakeOresEnabled(String targetSection, boolean enabled) {
        setEngineMode(targetSection, enabled ? WorldSettings.EngineMode.DECOY : WorldSettings.EngineMode.HIDE);
    }

    public boolean addHiddenBlock(String targetSection, Material material) {
        String base = "defaults".equalsIgnoreCase(targetSection)
                ? "defaults"
                : "worlds." + targetSection;
        List<String> list = resolveEditableHiddenList(targetSection, base);
        if (list.contains(material.name())) {
            return false;
        }
        list.add(material.name());
        getConfig().set(base + ".hidden-blocks", list);
        saveAndReloadConfig();
        return true;
    }

    public boolean removeHiddenBlock(String targetSection, Material material) {
        String base = "defaults".equalsIgnoreCase(targetSection)
                ? "defaults"
                : "worlds." + targetSection;
        List<String> list = resolveEditableHiddenList(targetSection, base);
        if (!list.remove(material.name())) {
            return false;
        }
        getConfig().set(base + ".hidden-blocks", list);
        saveAndReloadConfig();
        return true;
    }

    private List<String> resolveEditableHiddenList(String targetSection, String base) {
        if (getConfig().isList(base + ".hidden-blocks")) {
            return new ArrayList<>(getConfig().getStringList(base + ".hidden-blocks"));
        }
        WorldSettings effective = "defaults".equalsIgnoreCase(targetSection)
                ? config.defaults()
                : settingsForWorld(targetSection);
        if (effective == null) {
            effective = config.defaults();
        }
        List<String> result = new ArrayList<>();
        for (Material mat : effective.hiddenBlocks()) {
            result.add(mat.name());
        }
        return result;
    }

    private void saveAndReloadConfig() {
        saveConfig();
        loadConfiguration();
        Camouflage.clearCaches();
        if (obfuscator != null) {
            obfuscator.clearCaches();
            prewarmWorldLookupTables();
        }
        playerContexts.warmOnlinePlayers();
        scheduleBackgroundTasks();
    }

    // ---- O(1) Chunk-Indexed Player-placed block tracking ----

    public void markPlayerPlaced(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return;
        }
        Map<Long, Set<BlockPos>> byChunk = playerPlacedBlocks.computeIfAbsent(
                worldId, id -> new ConcurrentHashMap<>());
        if (byChunk.size() >= MAX_PLACED_CHUNKS_PER_WORLD) {
            Iterator<Long> it = byChunk.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        long ck = ChunkBorderCache.chunkKey(x >> 4, z >> 4);
        Set<BlockPos> set = byChunk.computeIfAbsent(ck, id -> ConcurrentHashMap.newKeySet());
        if (set.size() < MAX_PLACED_PER_CHUNK) {
            set.add(new BlockPos(x, y, z));
        }
    }

    public void unmarkPlayerPlaced(UUID worldId, int x, int y, int z) {
        Map<Long, Set<BlockPos>> byChunk = playerPlacedBlocks.get(worldId);
        if (byChunk == null) {
            return;
        }
        long ck = ChunkBorderCache.chunkKey(x >> 4, z >> 4);
        Set<BlockPos> set = byChunk.get(ck);
        if (set != null && set.remove(new BlockPos(x, y, z)) && set.isEmpty()) {
            byChunk.remove(ck);
        }
    }

    public boolean isPlayerPlaced(UUID worldId, int x, int y, int z) {
        Map<Long, Set<BlockPos>> byChunk = playerPlacedBlocks.get(worldId);
        if (byChunk == null) {
            return false;
        }
        Set<BlockPos> set = byChunk.get(ChunkBorderCache.chunkKey(x >> 4, z >> 4));
        return set != null && set.contains(new BlockPos(x, y, z));
    }

    public Set<BlockPos> playerPlacedInChunk(UUID worldId, int chunkX, int chunkZ) {
        Map<Long, Set<BlockPos>> byChunk = playerPlacedBlocks.get(worldId);
        if (byChunk == null) {
            return Collections.emptySet();
        }
        Set<BlockPos> set = byChunk.get(ChunkBorderCache.chunkKey(chunkX, chunkZ));
        return set == null || set.isEmpty() ? Collections.emptySet() : set;
    }

    public void clearPlacedForWorld(UUID worldId) {
        if (worldId != null) {
            playerPlacedBlocks.remove(worldId);
        }
    }

    // ---- Chunk refreshing helpers ----

    @SuppressWarnings("deprecation")
    public int refreshChunksAround(Player player, int radius) {
        if (player == null || !player.isOnline()) {
            return 0;
        }
        int clamped = Math.max(1, Math.min(10, radius));
        World world = player.getWorld();
        Chunk center = player.getLocation().getChunk();
        int cx = center.getX();
        int cz = center.getZ();
        int refreshed = 0;
        for (int dx = -clamped; dx <= clamped; dx++) {
            for (int dz = -clamped; dz <= clamped; dz++) {
                int tx = cx + dx;
                int tz = cz + dz;
                if (world.isChunkLoaded(tx, tz) && world.refreshChunk(tx, tz)) {
                    refreshed++;
                }
            }
        }
        return refreshed;
    }

    @SuppressWarnings("deprecation")
    public int refreshWorld(World world) {
        if (world == null) {
            return 0;
        }
        int refreshed = 0;
        Set<Long> visited = new HashSet<>();
        for (Player player : world.getPlayers()) {
            Chunk center = player.getLocation().getChunk();
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int tx = center.getX() + dx;
                    int tz = center.getZ() + dz;
                    long key = ChunkBorderCache.chunkKey(tx, tz);
                    if (visited.add(key) && world.isChunkLoaded(tx, tz) && world.refreshChunk(tx, tz)) {
                        refreshed++;
                    }
                }
            }
        }
        return refreshed;
    }

    // ---- Diagnostics & telemetry ----

    public void debug(String message) {
        if (config.debug()) {
            getLogger().info("[debug] " + message);
        }
    }

    public void countChunk() {
        chunksProcessed.incrementAndGet();
        chunksInCurrentWindow.incrementAndGet();
    }

    public void countChunkSkipped() {
        chunksSkipped.incrementAndGet();
    }

    public void countOres(int count) {
        oresHidden.addAndGet(count);
    }

    public void countFakeOres(int count) {
        fakeOresPlaced.addAndGet(count);
    }

    public void recordChunkTiming(long nanos) {
        totalObfuscationNanos.addAndGet(nanos);
    }

    public long chunksProcessed() {
        return chunksProcessed.get();
    }

    public long chunksSkipped() {
        return chunksSkipped.get();
    }

    public long oresHidden() {
        return oresHidden.get();
    }

    public long fakeOresPlaced() {
        return fakeOresPlaced.get();
    }

    public double chunksPerSecond() {
        return recentChunksPerSecond;
    }

    public double averageChunkMicros() {
        long chunks = chunksProcessed.get();
        if (chunks <= 0) {
            return 0.0;
        }
        return (totalObfuscationNanos.get() / (double) chunks) / 1_000.0;
    }

    public double averageChunkMillis() {
        return averageChunkMicros() / 1_000.0;
    }

    public List<String> protectedWorlds() {
        List<String> worlds = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            WorldSettings settings = config.settingsFor(world);
            if (settings != null && settings.enabled()) {
                worlds.add(world.getName());
            }
        }
        return worlds;
    }

    public List<String> allKnownWorlds() {
        List<String> worlds = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            worlds.add(world.getName());
        }
        return worlds;
    }

    public WorldSettings settingsForWorld(String name) {
        for (World world : Bukkit.getWorlds()) {
            if (world.getName().equalsIgnoreCase(name)) {
                return config.settingsFor(world);
            }
        }
        return null;
    }
}

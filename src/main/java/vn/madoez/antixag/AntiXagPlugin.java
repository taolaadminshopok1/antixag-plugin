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
import vn.madoez.antixag.protocol.ServerVersion;
import vn.madoez.antixag.util.BlockPos;

import com.comphenix.protocol.AsynchronousManager;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.async.AsyncListenerHandler;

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
 * The entry point of the AntiXag plugin.
 *
 * <p>AntiXag hides ores and protected block entities from x-ray clients using
 * asynchronous Zero-GC packet rewriting while guarding against dig-spam
 * probes and high-speed mining ghost blocks.</p>
 */
public final class AntiXagPlugin extends JavaPlugin {

    private static final int MAX_PLACED_CHUNKS_PER_WORLD = 4096;
    private static final int MAX_PLACED_PER_CHUNK = 512;

    private final AntiXagConfig config = new AntiXagConfig();
    private final AtomicLong chunksProcessed = new AtomicLong();
    private final AtomicLong chunksSkipped = new AtomicLong();
    private final AtomicLong oresHidden = new AtomicLong();
    private final AtomicLong fakeOresPlaced = new AtomicLong();
    private final AtomicLong totalObfuscationNanos = new AtomicLong();
    private final long sessionSalt = new SecureRandom().nextLong();

    /** World UUID -> ChunkKey -> placed BlockPos set (O(1) lookup per chunk). */
    private final Map<UUID, Map<Long, Set<BlockPos>>> playerPlacedBlocks = new ConcurrentHashMap<>();

    /** Lock-free bypass permission cache safe to query from ProtocolLib async workers. */
    private final Map<UUID, Boolean> bypassCache = new ConcurrentHashMap<>();

    private final ChunkBorderCache borderCache = new ChunkBorderCache();

    private ServerVersion serverVersion = ServerVersion.V1_20_2;
    private ServerVersion.ChunkWireFormat wireFormat = ServerVersion.ChunkWireFormat.V1_20_2;
    private Messages messages;
    private BlockStateRegistry registry;
    private ChunkObfuscator obfuscator;
    private ProtocolManager protocolManager;
    private AsyncListenerHandler asyncChunkHandler;
    private boolean asyncActive;
    private ChunkPacketListener chunkListener;
    private BlockChangeAdapter blockChangeAdapter;
    private MultiBlockChangeAdapter multiBlockChangeAdapter;
    private TileEntityAdapter tileEntityAdapter;
    private DigGuardListener digGuardListener;
    private BlockListener blockListener;
    private AntiXagGui gui;
    private BukkitTask cleanupTask;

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

        if (!setupProtocolLib()) {
            getLogger().severe("ProtocolLib was not found. AntiXag cannot run without it.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        try {
            registry = BlockStateRegistry.create();
        } catch (RuntimeException exception) {
            getLogger().severe("Unable to resolve the block state registry: " + exception.getMessage());
            getLogger().severe("AntiXag requires a modern Paper or Spigot server (1.20.2+).");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        obfuscator = new ChunkObfuscator(registry, new Random(), sessionSalt, wireFormat);

        chunkListener = new ChunkPacketListener(this, obfuscator);
        blockChangeAdapter = new BlockChangeAdapter(this, registry);
        multiBlockChangeAdapter = new MultiBlockChangeAdapter(this, registry);
        tileEntityAdapter = new TileEntityAdapter(this);
        digGuardListener = new DigGuardListener(this);

        warmOnlineBypassCache();
        registerProtocolListeners();

        blockListener = new BlockListener(this);
        getServer().getPluginManager().registerEvents(blockListener, this);

        gui = new AntiXagGui(this);
        getServer().getPluginManager().registerEvents(gui, this);

        registerCommand();
        scheduleCleanupTask();

        getLogger().info("AntiXag " + getDescription().getVersion() + " enabled (MC "
                + serverVersion + ", " + wireFormat.describe()
                + ", chunkPipeline=" + (asyncActive ? "async/" + config.asyncChunkThreads() + "t" : "inline")
                + ").");
        getLogger().info("Block state registry contains " + registry.registrySize() + " states.");
    }

    @Override
    public void onDisable() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        unregisterProtocolListeners();
        getServer().getScheduler().cancelTasks(this);
        playerPlacedBlocks.clear();
        bypassCache.clear();
        borderCache.clearAll();
        Camouflage.clearCaches();
        if (obfuscator != null) {
            obfuscator.clearCaches();
        }
        if (digGuardListener != null) {
            digGuardListener.clearAll();
        }
        getLogger().info("AntiXag has been disabled.");
    }

    private void registerProtocolListeners() {
        if (protocolManager == null) {
            return;
        }
        asyncActive = false;
        int asyncThreads = config.asyncChunkThreads();
        if (asyncThreads > 0) {
            try {
                AsynchronousManager asyncManager = protocolManager.getAsynchronousManager();
                asyncChunkHandler = asyncManager.registerAsyncHandler(chunkListener);
                asyncChunkHandler.start(asyncThreads);
                asyncActive = true;
            } catch (Throwable throwable) {
                getLogger().warning("ProtocolLib async handler unavailable ("
                        + throwable.getMessage() + "); falling back to inline chunk listener.");
                if (asyncChunkHandler != null) {
                    try {
                        protocolManager.getAsynchronousManager().unregisterAsyncHandler(asyncChunkHandler);
                    } catch (Throwable ignored) {
                    }
                    asyncChunkHandler = null;
                }
                protocolManager.addPacketListener(chunkListener);
            }
        } else {
            protocolManager.addPacketListener(chunkListener);
        }

        protocolManager.addPacketListener(blockChangeAdapter);
        protocolManager.addPacketListener(multiBlockChangeAdapter);
        protocolManager.addPacketListener(tileEntityAdapter);
        protocolManager.addPacketListener(digGuardListener);
    }

    private void unregisterProtocolListeners() {
        asyncActive = false;
        if (protocolManager == null) {
            return;
        }
        try {
            if (asyncChunkHandler != null) {
                protocolManager.getAsynchronousManager().unregisterAsyncHandler(asyncChunkHandler);
                asyncChunkHandler = null;
            }
            protocolManager.getAsynchronousManager().unregisterAsyncHandlers(this);
        } catch (Throwable ignored) {
        }
        protocolManager.removePacketListeners(this);
    }

    private boolean setupProtocolLib() {
        try {
            protocolManager = ProtocolLibrary.getProtocolManager();
            return true;
        } catch (Throwable throwable) {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("ProtocolLib");
            if (plugin == null || !plugin.isEnabled()) {
                return false;
            }
            try {
                protocolManager = ProtocolLibrary.getProtocolManager();
                return true;
            } catch (Throwable nested) {
                protocolManager = null;
                return false;
            }
        }
    }

    private void registerCommand() {
        PluginCommand command = getCommand("antixag");
        if (command == null) {
            getLogger().warning("The command antixag is missing from plugin.yml.");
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
    }

    private void scheduleCleanupTask() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        int intervalSeconds = config.autosaveSeconds();
        if (intervalSeconds <= 0) {
            return;
        }
        long periodTicks = intervalSeconds * 20L;
        cleanupTask = getServer().getScheduler().runTaskTimer(this, () -> {
            if (blockChangeAdapter != null) {
                int purged = blockChangeAdapter.purgeExpired();
                if (purged > 0 && config.debug()) {
                    debug("Purged " + purged + " expired reveal entries.");
                }
            }
            warmOnlineBypassCache();
        }, periodTicks, periodTicks);
    }

    /**
     * Reloads configuration, language files, and engine lookup caches cleanly
     * while preserving active player reveal state.
     */
    public void reloadEverything() {
        loadConfiguration();
        Camouflage.clearCaches();
        if (messages != null) {
            messages.load(config.language());
        }
        if (registry != null) {
            unregisterProtocolListeners();
            obfuscator = new ChunkObfuscator(registry, new Random(), sessionSalt, wireFormat);
            chunkListener = new ChunkPacketListener(this, obfuscator);
            if (blockChangeAdapter == null) {
                blockChangeAdapter = new BlockChangeAdapter(this, registry);
            }
            multiBlockChangeAdapter = new MultiBlockChangeAdapter(this, registry);
            tileEntityAdapter = new TileEntityAdapter(this);
            digGuardListener = new DigGuardListener(this);

            warmOnlineBypassCache();
            registerProtocolListeners();

            if (blockListener != null) {
                HandlerList.unregisterAll(blockListener);
            }
            blockListener = new BlockListener(this);
            getServer().getPluginManager().registerEvents(blockListener, this);
        }
        scheduleCleanupTask();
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

    // ---- Bypass & Player cache helpers (thread-safe for async workers) ----

    public void warmOnlineBypassCache() {
        if (Bukkit.getServer() == null || !Bukkit.isPrimaryThread()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            bypassCache.put(player.getUniqueId(), player.hasPermission("antixag.bypass"));
        }
    }

    public void refreshBypassCache(Player player) {
        if (player != null && Bukkit.isPrimaryThread()) {
            bypassCache.put(player.getUniqueId(), player.hasPermission("antixag.bypass"));
        }
    }

    public boolean isBypassedCached(Player player) {
        if (player == null) {
            return false;
        }
        Boolean cached = bypassCache.get(player.getUniqueId());
        if (cached != null) {
            return cached;
        }
        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            boolean bypass = player.hasPermission("antixag.bypass");
            bypassCache.put(player.getUniqueId(), bypass);
            return bypass;
        }
        return false;
    }

    public void clearPlayerCaches(UUID playerId) {
        if (playerId == null) {
            return;
        }
        bypassCache.remove(playerId);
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

    public ProtocolManager protocolManager() {
        return protocolManager;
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

    public boolean isAsyncActive() {
        return asyncActive;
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
        getConfig().set("worlds." + worldName + ".enabled", enabled);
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
        String base = "defaults".equalsIgnoreCase(targetSection)
                ? "defaults"
                : "worlds." + targetSection;
        getConfig().set(base + ".fake-ores.enabled", enabled);
        saveAndReloadConfig();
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
        }
        scheduleCleanupTask();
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

    // ---- Diagnostics & counters ----

    public void debug(String message) {
        if (config.debug()) {
            getLogger().info("[debug] " + message);
        }
    }

    public void countChunk() {
        chunksProcessed.incrementAndGet();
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

    public double averageChunkMillis() {
        long chunks = chunksProcessed.get();
        if (chunks <= 0) {
            return 0.0;
        }
        return (totalObfuscationNanos.get() / (double) chunks) / 1_000_000.0;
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

    public String protocolLibVersion() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("ProtocolLib");
        if (plugin == null) {
            return "not installed";
        }
        return plugin.getDescription().getVersion();
    }
}

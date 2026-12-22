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
package vn.madoez.antixag.listener;

import vn.madoez.antixag.AntiXagPlugin;
import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.Camouflage;
import vn.madoez.antixag.protocol.BlockStateRegistry;
import vn.madoez.antixag.protocol.ChunkBorderCache;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.WrappedBlockData;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rewrites single block change packets, handles zero-tick Ghost-Block-free
 * ore revealing &amp; decoy clearing, and maintains O(1) chunk-indexed reveal state.
 */
public final class BlockChangeAdapter extends PacketAdapter {

    private static final int MAX_VEIN_SIZE = 256;
    private static final int MAX_REVEALED_CHUNKS_PER_WORLD = 1024;
    private static final double BROADCAST_RANGE_SQUARED = 64.0 * 64.0;

    private static final int[][] OFFSETS = {
            {1, 0, 0}, {-1, 0, 0},
            {0, 1, 0}, {0, -1, 0},
            {0, 0, 1}, {0, 0, -1}
    };

    private final AntiXagPlugin plugin;
    private final BlockStateRegistry registry;

    /** Cached default {@link WrappedBlockData} per camouflage material to avoid packet wrapper churn. */
    private final Map<Material, WrappedBlockData> wrappedCache = new ConcurrentHashMap<>();

    /**
     * Player UUID -> World UUID -> ChunkKey -> PackedBlockPos -> reveal timestamp millis.
     * ChunkKey allows O(1) removal on {@code ChunkUnloadEvent} without iterating positions.
     */
    private final Map<UUID, Map<UUID, Map<Long, Map<Long, Long>>>> revealed = new ConcurrentHashMap<>();

    public BlockChangeAdapter(AntiXagPlugin plugin, BlockStateRegistry registry) {
        super(plugin, ListenerPriority.LOW, PacketType.Play.Server.BLOCK_CHANGE);
        this.plugin = plugin;
        this.registry = registry;
    }

    @Override
    public void onPacketSending(PacketEvent event) {
        if (event.isCancelled()) {
            return;
        }

        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        if (plugin.isBypassedCached(player)) {
            return;
        }

        World world = player.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (plugin.config().hideOnlyInSurvival() && player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }

        PacketContainer packet = event.getPacket();

        BlockPosition position;
        try {
            position = packet.getBlockPositionModifier().read(0);
        } catch (RuntimeException exception) {
            return;
        }
        if (position == null) {
            return;
        }

        int x = position.getX();
        int y = position.getY();
        int z = position.getZ();
        if (y < settings.minY() || y > settings.maxY()) {
            return;
        }

        Material material;
        try {
            WrappedBlockData data = packet.getBlockData().read(0);
            material = data == null ? null : data.getType();
        } catch (RuntimeException exception) {
            return;
        }
        if (material == null || !settings.hiddenBlocks().contains(material)) {
            return;
        }

        if (isRevealed(player.getUniqueId(), world.getUID(), x, y, z)) {
            return;
        }
        if (!settings.hidePlacedBlocks() && plugin.isPlayerPlaced(world.getUID(), x, y, z)) {
            return;
        }

        // Exposed ores in GRADUALLY mode (e.g. stepping on exposed REDSTONE_ORE)
        // stay visible rather than turning into stone on block update packets.
        if (settings.hideMode() == WorldSettings.HideMode.GRADUALLY && isPrimaryThreadSafe()) {
            if (!isBuriedInWorld(world, x, y, z)) {
                return;
            }
        }

        Material camouflage = Camouflage.forOre(settings, world.getEnvironment(), material,
                x, y, z, plugin.sessionSalt());
        if (registry.idOf(camouflage) < 0) {
            return;
        }
        WrappedBlockData camouflageData = cachedWrapped(camouflage);

        try {
            PacketContainer cloned = packet.shallowClone();
            cloned.getBlockData().write(0, camouflageData);
            event.setPacket(cloned);
        } catch (RuntimeException exception) {
            try {
                packet.getBlockData().write(0, camouflageData);
            } catch (RuntimeException nested) {
                plugin.debug("Unable to replace block change packet: " + nested.getMessage());
            }
        }
    }

    /** Returns an immutable cached {@link WrappedBlockData} wrapper for a material. */
    public WrappedBlockData cachedWrapped(Material material) {
        return wrappedCache.computeIfAbsent(material, WrappedBlockData::createData);
    }

    /**
     * Reveals ores around a newly broken block immediately on tick 0 so even
     * Efficiency V + Haste II miners experience zero ghost blocks.
     */
    public void revealBrokenNeighborsZeroTick(World world, Player actor, int x, int y, int z) {
        if (world == null) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (settings.fakeOresEnabled()) {
            restoreFakeTargetAndNeighbors(actor, world, x, y, z, false);
        }
        revealAround(world, actor, x, y, z, false);
    }

    /**
     * Reveals ores that became visible around {@code (x, y, z)} after a world change.
     */
    public void revealAround(Player player, int x, int y, int z) {
        if (player == null || !player.isOnline()) {
            return;
        }
        revealAround(player.getWorld(), player, x, y, z, true);
    }

    /**
     * Reveals newly exposed ores around {@code (x, y, z)} to nearby players
     * (used by block breaks, explosions, pistons, fire, and gravity).
     */
    public void revealAround(World world, Player primaryActor, int x, int y, int z, boolean includeCenter) {
        if (world == null) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }

        Set<Long> oreTargets = new LinkedHashSet<>();
        if (includeCenter) {
            collectOre(world, settings, x, y, z, oreTargets);
        }
        for (int[] offset : OFFSETS) {
            collectOre(world, settings, x + offset[0], y + offset[1], z + offset[2], oreTargets);
        }

        if (!oreTargets.isEmpty() && settings.revealMode() == WorldSettings.RevealMode.VEIN) {
            List<Long> seeds = new ArrayList<>(oreTargets);
            for (long seed : seeds) {
                collectVein(world, settings, seed, oreTargets);
            }
        }

        List<Long> fakeRestoreTargets = null;
        if (settings.fakeOresEnabled()) {
            fakeRestoreTargets = new ArrayList<>(6);
            for (int[] offset : OFFSETS) {
                int nx = x + offset[0];
                int ny = y + offset[1];
                int nz = z + offset[2];
                if (ny < world.getMinHeight() || ny >= world.getMaxHeight()) {
                    continue;
                }
                if (!world.isChunkLoaded(nx >> 4, nz >> 4)) {
                    continue;
                }
                Material mat = world.getBlockAt(nx, ny, nz).getType();
                if (!settings.hiddenBlocks().contains(mat)
                        && Camouflage.fakeOreFor(settings, world.getEnvironment(), mat,
                        nx, ny, nz, plugin.sessionSalt()) != null) {
                    fakeRestoreTargets.add(key(nx, ny, nz));
                }
            }
        }

        if (oreTargets.isEmpty() && (fakeRestoreTargets == null || fakeRestoreTargets.isEmpty())) {
            return;
        }

        List<Player> receivers = collectReceivers(world, primaryActor, x, y, z);
        for (Player receiver : receivers) {
            if (plugin.config().hideOnlyInSurvival() && receiver.getGameMode() != GameMode.SURVIVAL) {
                continue;
            }
            if (plugin.isBypassedCached(receiver)) {
                continue;
            }
            for (long oreKey : oreTargets) {
                sendRealBlock(receiver, world, oreKey, true);
            }
            if (fakeRestoreTargets != null) {
                for (long fakeKey : fakeRestoreTargets) {
                    sendRealBlock(receiver, world, fakeKey, false);
                }
            }
        }
    }

    /**
     * Clears any fake decoy ores at or touching {@code (x, y, z)} immediately
     * before or during block breaking without ever revealing real buried ores.
     */
    public void restoreFakeNeighbors(Player player, World world, int x, int y, int z) {
        restoreFakeTargetAndNeighbors(player, world, x, y, z, false);
    }

    /**
     * Restores decoy ores directly on {@code (x, y, z)} (when {@code includeCenter}
     * is true) and on its 6 adjacent neighbours to prevent wrong mining-speed ghost blocks.
     */
    public void restoreFakeTargetAndNeighbors(Player player,
                                              World world,
                                              int x,
                                              int y,
                                              int z,
                                              boolean includeCenter) {
        if (world == null) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled() || !settings.fakeOresEnabled()) {
            return;
        }
        List<Long> toRestore = null;
        if (includeCenter) {
            long self = checkDecoyKey(world, settings, x, y, z);
            if (self != Long.MIN_VALUE) {
                toRestore = new ArrayList<>(7);
                toRestore.add(self);
            }
        }
        for (int[] offset : OFFSETS) {
            long nKey = checkDecoyKey(world, settings, x + offset[0], y + offset[1], z + offset[2]);
            if (nKey != Long.MIN_VALUE) {
                if (toRestore == null) {
                    toRestore = new ArrayList<>(6);
                }
                toRestore.add(nKey);
            }
        }
        if (toRestore == null || toRestore.isEmpty()) {
            return;
        }

        List<Player> receivers = collectReceivers(world, player, x, y, z);
        for (Player receiver : receivers) {
            if (plugin.config().hideOnlyInSurvival() && receiver.getGameMode() != GameMode.SURVIVAL) {
                continue;
            }
            if (plugin.isBypassedCached(receiver)) {
                continue;
            }
            for (long posKey : toRestore) {
                sendRealBlock(receiver, world, posKey, false);
            }
        }
    }

    private long checkDecoyKey(World world, WorldSettings settings, int x, int y, int z) {
        if (y < world.getMinHeight() || y >= world.getMaxHeight()
                || y < settings.minY() || y > settings.maxY()) {
            return Long.MIN_VALUE;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return Long.MIN_VALUE;
        }
        Material mat = world.getBlockAt(x, y, z).getType();
        if (settings.hiddenBlocks().contains(mat)) {
            return Long.MIN_VALUE; // Never leak real buried ores!
        }
        if (Camouflage.fakeOreFor(settings, world.getEnvironment(), mat,
                x, y, z, plugin.sessionSalt()) == null) {
            return Long.MIN_VALUE;
        }
        return key(x, y, z);
    }

    /**
     * Handles {@code BlockDamageEvent} with anti-bypass validation:
     * rejects buried/through-wall probes and rate-limited dig-spammers while
     * restoring direct and neighbouring fake decoys instantly so mining stays glitch-free.
     */
    public void handleBlockDamage(Player player, Block block) {
        if (player == null || block == null) {
            return;
        }
        if (plugin.digGuard() != null && plugin.digGuard().isRevealSuppressed(player.getUniqueId())) {
            return;
        }
        World world = block.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (plugin.config().hideOnlyInSurvival() && player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }
        if (plugin.isBypassedCached(player)) {
            return;
        }

        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();

        // Legitimate miners cannot start digging a block completely enclosed by opaque walls.
        if (isBuriedInWorld(world, x, y, z)) {
            return;
        }

        if (settings.fakeOresEnabled()) {
            restoreFakeTargetAndNeighbors(player, world, x, y, z, true);
        }

        // Only reveal the clicked block itself in ALL mode when it is genuinely exposed.
        Material type = block.getType();
        if (settings.hiddenBlocks().contains(type)
                && !isRevealed(player.getUniqueId(), world.getUID(), x, y, z)) {
            sendRealBlock(player, world, key(x, y, z), true);
        }
    }

    /**
     * Sends deduplicated real blocks for a batch of newly exposed crater/blast blocks.
     */
    public void revealExposedBlocks(World world, List<Block> exposedBlocks, boolean revealRealOres) {
        if (world == null || exposedBlocks == null || exposedBlocks.isEmpty()) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }

        Set<Long> oreTargets = revealRealOres ? new LinkedHashSet<>() : null;
        Set<Long> fakeTargets = settings.fakeOresEnabled() ? new LinkedHashSet<>() : null;

        for (Block block : exposedBlocks) {
            if (block == null) {
                continue;
            }
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            if (oreTargets != null) {
                collectOre(world, settings, x, y, z, oreTargets);
                for (int[] offset : OFFSETS) {
                    collectOre(world, settings, x + offset[0], y + offset[1], z + offset[2], oreTargets);
                }
            }
            if (fakeTargets != null) {
                for (int[] offset : OFFSETS) {
                    long fk = checkDecoyKey(world, settings, x + offset[0], y + offset[1], z + offset[2]);
                    if (fk != Long.MIN_VALUE) {
                        fakeTargets.add(fk);
                    }
                }
            }
        }

        if (oreTargets != null && !oreTargets.isEmpty()
                && settings.revealMode() == WorldSettings.RevealMode.VEIN) {
            List<Long> seeds = new ArrayList<>(oreTargets);
            for (long seed : seeds) {
                collectVein(world, settings, seed, oreTargets);
            }
        }

        boolean hasOres = oreTargets != null && !oreTargets.isEmpty();
        boolean hasFakes = fakeTargets != null && !fakeTargets.isEmpty();
        if (!hasOres && !hasFakes) {
            return;
        }

        Block anchor = exposedBlocks.get(0);
        List<Player> receivers = collectReceivers(world, null,
                anchor.getX(), anchor.getY(), anchor.getZ());
        for (Player receiver : receivers) {
            if (plugin.config().hideOnlyInSurvival() && receiver.getGameMode() != GameMode.SURVIVAL) {
                continue;
            }
            if (plugin.isBypassedCached(receiver)) {
                continue;
            }
            if (hasOres) {
                for (long oreKey : oreTargets) {
                    sendRealBlock(receiver, world, oreKey, true);
                }
            }
            if (hasFakes) {
                for (long fakeKey : fakeTargets) {
                    sendRealBlock(receiver, world, fakeKey, false);
                }
            }
        }
    }

    public void revealExposedBlocks(World world, List<Block> exposedBlocks) {
        revealExposedBlocks(world, exposedBlocks, true);
    }

    private List<Player> collectReceivers(World world, Player primaryActor, int x, int y, int z) {
        List<Player> receivers = new ArrayList<>(4);
        if (primaryActor != null && primaryActor.isOnline() && primaryActor.getWorld().equals(world)) {
            receivers.add(primaryActor);
        }
        List<Player> players = world.getPlayers();
        for (int i = 0; i < players.size(); i++) {
            Player candidate = players.get(i);
            if (candidate.equals(primaryActor)) {
                continue;
            }
            Location loc = candidate.getLocation();
            double dx = loc.getX() - x;
            double dy = loc.getY() - y;
            double dz = loc.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= BROADCAST_RANGE_SQUARED) {
                receivers.add(candidate);
            }
        }
        return receivers;
    }

    private void collectOre(World world, WorldSettings settings, int x, int y, int z,
                            Set<Long> targets) {
        if (y < world.getMinHeight() || y >= world.getMaxHeight()
                || y < settings.minY() || y > settings.maxY()) {
            return;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }
        Material material = world.getBlockAt(x, y, z).getType();
        if (!settings.hiddenBlocks().contains(material)) {
            return;
        }
        targets.add(key(x, y, z));
    }

    private void collectVein(World world, WorldSettings settings, long seed, Set<Long> targets) {
        if (!targets.contains(seed)) {
            return;
        }
        Material material = materialOf(world, settings, seed);
        if (material == null) {
            return;
        }
        long[] queue = new long[MAX_VEIN_SIZE];
        int qHead = 0;
        int qTail = 0;
        queue[qTail++] = seed;
        while (qHead < qTail && targets.size() < MAX_VEIN_SIZE * 4) {
            long current = queue[qHead++];
            int cx = unpackX(current);
            int cy = unpackY(current);
            int cz = unpackZ(current);
            for (int[] offset : OFFSETS) {
                int nx = cx + offset[0];
                int ny = cy + offset[1];
                int nz = cz + offset[2];
                if (ny < world.getMinHeight() || ny >= world.getMaxHeight()
                        || ny < settings.minY() || ny > settings.maxY()) {
                    continue;
                }
                if (!world.isChunkLoaded(nx >> 4, nz >> 4)) {
                    continue;
                }
                if (world.getBlockAt(nx, ny, nz).getType() != material) {
                    continue;
                }
                long neighbour = key(nx, ny, nz);
                if (targets.add(neighbour) && qTail < MAX_VEIN_SIZE) {
                    queue[qTail++] = neighbour;
                }
            }
        }
    }

    private Material materialOf(World world, WorldSettings settings, long key) {
        int x = unpackX(key);
        int y = unpackY(key);
        int z = unpackZ(key);
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return null;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return null;
        }
        Material material = world.getBlockAt(x, y, z).getType();
        return settings.hiddenBlocks().contains(material) ? material : null;
    }

    private void sendRealBlock(Player player, World world, long key, boolean markRevealed) {
        int x = unpackX(key);
        int y = unpackY(key);
        int z = unpackZ(key);
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(x, y, z);
        Material mat = block.getType();
        if (mat.isAir() || registry.idOf(mat) < 0) {
            return;
        }
        if (markRevealed) {
            markRevealed(player.getUniqueId(), world.getUID(), x, z, key);
        }
        try {
            PacketContainer packet = new PacketContainer(PacketType.Play.Server.BLOCK_CHANGE);
            packet.getBlockPositionModifier().write(0, new BlockPosition(x, y, z));
            packet.getBlockData().write(0, WrappedBlockData.createData(block.getBlockData()));
            plugin.protocolManager().sendServerPacket(player, packet);
        } catch (RuntimeException exception) {
            plugin.debug("Unable to reveal block at " + x + "/" + y + "/" + z
                    + ": " + exception.getMessage());
        }
    }

    /**
     * Marks a position as revealed for the given player in a specific world.
     */
    public void reveal(UUID player, UUID worldId, int x, int y, int z) {
        if (player == null || worldId == null) {
            return;
        }
        markRevealed(player, worldId, x, z, key(x, y, z));
    }

    private void markRevealed(UUID player, UUID worldId, int x, int z, long packedPos) {
        Map<Long, Map<Long, Long>> byChunk = revealed
                .computeIfAbsent(player, uuid -> new ConcurrentHashMap<>())
                .computeIfAbsent(worldId, wid -> new ConcurrentHashMap<>());
        if (byChunk.size() >= MAX_REVEALED_CHUNKS_PER_WORLD) {
            Iterator<Long> it = byChunk.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        long ck = ChunkBorderCache.chunkKey(x >> 4, z >> 4);
        byChunk.computeIfAbsent(ck, c -> new ConcurrentHashMap<>())
                .put(packedPos, System.currentTimeMillis());
    }

    /**
     * Checks whether a position is currently marked as revealed for the player.
     */
    public boolean isRevealed(UUID player, UUID worldId, int x, int y, int z) {
        if (player == null || worldId == null) {
            return false;
        }
        Map<UUID, Map<Long, Map<Long, Long>>> byWorld = revealed.get(player);
        if (byWorld == null) {
            return false;
        }
        Map<Long, Map<Long, Long>> byChunk = byWorld.get(worldId);
        if (byChunk == null) {
            return false;
        }
        Map<Long, Long> positions = byChunk.get(ChunkBorderCache.chunkKey(x >> 4, z >> 4));
        if (positions == null) {
            return false;
        }
        long posKey = key(x, y, z);
        Long timestamp = positions.get(posKey);
        if (timestamp == null) {
            return false;
        }
        long window = plugin.config().revealDurationMillis();
        if (window > 0 && System.currentTimeMillis() - timestamp > window) {
            positions.remove(posKey);
            return false;
        }
        return true;
    }

    public void clearRevealed(Player player, int chunkX, int chunkZ) {
        if (player == null) {
            return;
        }
        clearRevealed(player.getUniqueId(), player.getWorld().getUID(), chunkX, chunkZ);
    }

    public void clearRevealed(UUID playerId, UUID worldId, int chunkX, int chunkZ) {
        Map<UUID, Map<Long, Map<Long, Long>>> byWorld = revealed.get(playerId);
        if (byWorld == null) {
            return;
        }
        Map<Long, Map<Long, Long>> byChunk = byWorld.get(worldId);
        if (byChunk != null) {
            byChunk.remove(ChunkBorderCache.chunkKey(chunkX, chunkZ));
        }
    }

    /** O(players) chunk unload cleanup with zero inner entry iteration. */
    public void clearChunkForAll(UUID worldId, int chunkX, int chunkZ) {
        if (worldId == null) {
            return;
        }
        long ck = ChunkBorderCache.chunkKey(chunkX, chunkZ);
        for (Map<UUID, Map<Long, Map<Long, Long>>> byWorld : revealed.values()) {
            Map<Long, Map<Long, Long>> byChunk = byWorld.get(worldId);
            if (byChunk != null) {
                byChunk.remove(ck);
            }
        }
    }

    public void clearWorld(UUID playerId, UUID worldId) {
        Map<UUID, Map<Long, Map<Long, Long>>> byWorld = revealed.get(playerId);
        if (byWorld != null) {
            byWorld.remove(worldId);
        }
    }

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            revealed.remove(playerId);
        }
    }

    /** Purges expired reveal entries cleanly without leaving empty map hulls. */
    public int purgeExpired() {
        long window = plugin.config().revealDurationMillis();
        if (window <= 0) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int removed = 0;
        Iterator<Map.Entry<UUID, Map<UUID, Map<Long, Map<Long, Long>>>>> playerIt =
                revealed.entrySet().iterator();
        while (playerIt.hasNext()) {
            Map<UUID, Map<Long, Map<Long, Long>>> byWorld = playerIt.next().getValue();
            Iterator<Map.Entry<UUID, Map<Long, Map<Long, Long>>>> worldIt = byWorld.entrySet().iterator();
            while (worldIt.hasNext()) {
                Map<Long, Map<Long, Long>> byChunk = worldIt.next().getValue();
                Iterator<Map.Entry<Long, Map<Long, Long>>> chunkIt = byChunk.entrySet().iterator();
                while (chunkIt.hasNext()) {
                    Map<Long, Long> positions = chunkIt.next().getValue();
                    Iterator<Map.Entry<Long, Long>> posIt = positions.entrySet().iterator();
                    while (posIt.hasNext()) {
                        if (now - posIt.next().getValue() > window) {
                            posIt.remove();
                            removed++;
                        }
                    }
                    if (positions.isEmpty()) {
                        chunkIt.remove();
                    }
                }
                if (byChunk.isEmpty()) {
                    worldIt.remove();
                }
            }
            if (byWorld.isEmpty()) {
                playerIt.remove();
            }
        }
        return removed;
    }

    /** Checks whether a block is completely surrounded by non-transparent cubes. */
    public static boolean isBuriedInWorld(World world, int x, int y, int z) {
        int minH = world.getMinHeight();
        int maxH = world.getMaxHeight();
        for (int[] offset : OFFSETS) {
            int nx = x + offset[0];
            int ny = y + offset[1];
            int nz = z + offset[2];
            if (ny < minH || ny >= maxH) {
                continue;
            }
            if (!world.isChunkLoaded(nx >> 4, nz >> 4)) {
                continue;
            }
            Material neighbour = world.getBlockAt(nx, ny, nz).getType();
            if (BlockStateRegistry.isTransparentMaterial(neighbour)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPrimaryThreadSafe() {
        return Bukkit.getServer() == null || Bukkit.isPrimaryThread();
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38)
                | ((long) (z & 0x3FFFFFF) << 12)
                | ((y + 2048) & 0xFFFL);
    }

    private static int unpackX(long key) {
        int x = (int) ((key >> 38) & 0x3FFFFFF);
        return (x & 0x2000000) != 0 ? x - 0x4000000 : x;
    }

    private static int unpackY(long key) {
        return (int) (key & 0xFFFL) - 2048;
    }

    private static int unpackZ(long key) {
        int z = (int) ((key >> 12) & 0x3FFFFFF);
        return (z & 0x2000000) != 0 ? z - 0x4000000 : z;
    }
}
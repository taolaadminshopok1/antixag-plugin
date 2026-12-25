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
import vn.madoez.antixag.engine.RevealCoordinates;
import vn.madoez.antixag.protocol.BlockStateRegistry;
import vn.madoez.antixag.protocol.ChunkBorderCache;
import vn.madoez.antixag.protocol.HiddenStorageTracker;
import vn.madoez.antixag.protocol.PlayerContextCache;
import vn.madoez.antixag.protocol.WorldLookupTable;
import vn.madoez.antixag.util.BlockPos;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;

import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PacketEvents 2.x {@code BLOCK_CHANGE} interceptor and Zero-Ghost-Block reveal
 * engine.
 *
 * <p>On Netty threads, outgoing {@code BLOCK_CHANGE} packets are inspected
 * strictly against immutable {@link PlayerContextCache} + {@link WorldLookupTable}
 * primitive arrays with zero Bukkit {@code World}/{@code Block} calls. On the
 * main thread, block breaks, explosions, pistons, burn/fade, right-click block
 * face interactions, and proximity storage LOS checks dispatch targeted
 * {@code BLOCK_CHANGE} / {@code MULTI_BLOCK_CHANGE} packets within the
 * configured {@code update-radius} ({@code 1..2}).</p>
 */
public final class BlockChangeAdapter extends PacketListenerAbstract {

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

    /**
     * Player UUID -> World UUID -> ChunkKey -> PackedBlockPos -> reveal timestamp millis.
     * ChunkKey allows O(1) removal on {@code ChunkUnloadEvent} without iterating positions.
     */
    private final Map<UUID, Map<UUID, Map<Long, Map<Long, Long>>>> revealed = new ConcurrentHashMap<>();

    public BlockChangeAdapter(AntiXagPlugin plugin, BlockStateRegistry registry) {
        super(PacketListenerPriority.LOW);
        this.plugin = plugin;
        this.registry = registry;
    }

    // =========================================================================
    //  Netty-Safe Outgoing BLOCK_CHANGE Filtering (Zero Bukkit World/Block Calls)
    // =========================================================================

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled() || event.getPacketType() != PacketType.Play.Server.BLOCK_CHANGE) {
            return;
        }
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        UUID playerId = user.getUUID();
        PlayerContextCache.PlayerContext ctx = plugin.playerContexts().get(playerId);
        if (ctx == null || ctx.isBypassed(plugin.config())) {
            return;
        }

        WorldSettings settings = plugin.config().settingsForWorldName(ctx.worldName());
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (plugin.msptThrottle().effectiveMode(settings.engineMode()) == WorldSettings.EngineMode.OFF) {
            return;
        }

        WorldLookupTable table = plugin.obfuscator().lookupTable(settings, ctx.environment());
        if (!table.hasAnyTargets()) {
            return;
        }

        WrapperPlayServerBlockChange wrapper = new WrapperPlayServerBlockChange(event);
        int blockId = wrapper.getBlockId();
        if (!table.isHiddenTarget(blockId)) {
            return;
        }

        Vector3i pos = wrapper.getBlockPosition();
        if (pos == null) {
            return;
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();

        boolean isStorage = table.isStorageTarget(blockId);
        if (!isStorage && (y < settings.minY() || y > settings.maxY())) {
            return;
        }
        if (isRevealed(playerId, ctx.worldId(), x, y, z)) {
            return;
        }
        if (!settings.hidePlacedBlocks() && plugin.isPlayerPlaced(ctx.worldId(), x, y, z)) {
            return;
        }

        // For storage blocks within reveal radius, do not re-hide unless tracked hidden.
        if (isStorage) {
            double r = settings.storageRevealRadius();
            double dx = (x + 0.5) - ctx.x();
            double dy = (y + 0.5) - ctx.y();
            double dz = (z + 0.5) - ctx.z();
            if (dx * dx + dy * dy + dz * dz <= r * r
                    && !plugin.storageTracker().isTrackedHidden(ctx.worldId(), x, y, z)) {
                return;
            }
        }

        int replacementId = table.replacementFor(blockId, x, y, z, plugin.sessionSalt());
        if (replacementId < 0 || replacementId == blockId) {
            return;
        }
        wrapper.setBlockID(replacementId);
        event.markForReEncode(true);
    }

    /**
     * Pure testable adaptation helper for single-block updates.
     *
     * @return replacement global state ID if modified, or {@code -1} if untouched
     */
    public static int computeBlockChangeReplacement(int blockId,
                                                    int x,
                                                    int y,
                                                    int z,
                                                    WorldLookupTable table,
                                                    WorldSettings settings,
                                                    long salt,
                                                    boolean alreadyRevealed,
                                                    boolean playerPlaced) {
        if (table == null || settings == null || !settings.enabled() || alreadyRevealed) {
            return -1;
        }
        if (!settings.hidePlacedBlocks() && playerPlaced) {
            return -1;
        }
        if (!table.isHiddenTarget(blockId)) {
            return -1;
        }
        if (!table.isStorageTarget(blockId) && (y < settings.minY() || y > settings.maxY())) {
            return -1;
        }
        int replacementId = table.replacementFor(blockId, x, y, z, salt);
        return (replacementId >= 0 && replacementId != blockId) ? replacementId : -1;
    }

    // =========================================================================
    //  Main-Thread Zero-Ghost-Block Reveal Engine
    // =========================================================================

    /**
     * Reveals newly exposed hidden blocks and clears any decoy host rocks
     * within {@code update-radius} immediately on tick 0 after a block break.
     */
    public void revealBrokenNeighborsZeroTick(World world, Player actor, int x, int y, int z) {
        if (world == null) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        revealWithinRadius(world, actor, x, y, z, false, true);
    }

    /**
     * Reveals newly exposed blocks around {@code (x, y, z)} within the
     * configured {@code update-radius}.
     */
    public void revealAround(World world, Player primaryActor, int x, int y, int z, boolean includeCenter) {
        revealWithinRadius(world, primaryActor, x, y, z, includeCenter, true);
    }

    /**
     * Reveals blocks within {@code update-radius} (1..2) around {@code (x, y, z)}.
     *
     * <p>For distance-1 (directly exposed) blocks, both real hidden targets and
     * decoy host blocks are updated. For distance-2 blocks (when
     * {@code update-radius == 2}), decoy host rocks are always restored (zero
     * leak risk) while real hidden blocks are only revealed if they are
     * genuinely exposed (not 6-face occluded) or connected via {@code VEIN} mode.</p>
     */
    public void revealWithinRadius(World world,
                                   Player primaryActor,
                                   int x,
                                   int y,
                                   int z,
                                   boolean includeCenter,
                                   boolean revealRealOres) {
        if (world == null) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        WorldSettings.EngineMode mode = plugin.msptThrottle().effectiveMode(settings.engineMode());
        if (mode == WorldSettings.EngineMode.OFF) {
            return;
        }

        int radius = plugin.config().updateRadius();
        List<BlockPos> coords = RevealCoordinates.collect(
                x, y, z, radius, includeCenter, world.getMinHeight(), world.getMaxHeight());
        if (coords.isEmpty()) {
            return;
        }

        WorldLookupTable table = plugin.obfuscator().lookupTable(settings, world.getEnvironment());
        boolean decoyActive = settings.fakeOresEnabled();

        Set<Long> oreTargets = revealRealOres ? new LinkedHashSet<>() : null;
        Set<Long> decoyRestoreTargets = decoyActive ? new LinkedHashSet<>() : null;

        for (BlockPos pos : coords) {
            int nx = pos.x();
            int ny = pos.y();
            int nz = pos.z();
            if (!world.isChunkLoaded(nx >> 4, nz >> 4)) {
                continue;
            }
            Material mat = world.getBlockAt(nx, ny, nz).getType();
            boolean isHiddenOre = settings.hiddenBlocks().contains(mat)
                    && ny >= settings.minY() && ny <= settings.maxY();
            boolean isStorage = settings.storageHidingEnabled() && settings.storageBlocks().contains(mat);
            boolean directNeighbor = (nx == x && ny == y && nz == z)
                    || RevealCoordinates.isFaceAdjacent(nx, ny, nz, x, y, z);

            if (oreTargets != null && (isHiddenOre || isStorage)) {
                // Distance-1 neighbors of the broken/changed block are directly exposed;
                // distance-2 targets are revealed only when actually exposed (not buried).
                if (directNeighbor || !isBuriedInWorld(world, nx, ny, nz)) {
                    oreTargets.add(key(nx, ny, nz));
                }
            } else if (decoyRestoreTargets != null
                    && ny >= settings.decoyMinY() && ny <= settings.decoyMaxY()) {
                int id = registry.idOf(mat);
                if (table.isHostRock(id)) {
                    decoyRestoreTargets.add(key(nx, ny, nz));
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
        boolean hasDecoys = decoyRestoreTargets != null && !decoyRestoreTargets.isEmpty();
        if (!hasOres && !hasDecoys) {
            return;
        }

        List<Player> receivers = collectReceivers(world, primaryActor, x, y, z);
        for (Player receiver : receivers) {
            if (isPlayerBypassedMainThread(receiver)) {
                continue;
            }
            dispatchRealBlocks(receiver, world, oreTargets, decoyRestoreTargets);
        }
    }

    /**
     * Handles {@code BlockDamageEvent} with anti-bypass validation: rejects
     * through-wall probes and rate-limited dig-spammers while syncing decoys
     * and exposed blocks instantly.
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
        if (settings == null || !settings.enabled() || isPlayerBypassedMainThread(player)) {
            return;
        }

        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();

        if (isBuriedInWorld(world, x, y, z)) {
            return;
        }

        Set<Long> oreTargets = new LinkedHashSet<>();
        Set<Long> decoyTargets = settings.fakeOresEnabled() ? new LinkedHashSet<>() : null;

        Material type = block.getType();
        boolean hiddenTarget = settings.hiddenBlocks().contains(type)
                || (settings.storageHidingEnabled() && settings.storageBlocks().contains(type));
        if (hiddenTarget && !isRevealed(player.getUniqueId(), world.getUID(), x, y, z)) {
            oreTargets.add(key(x, y, z));
        }

        if (decoyTargets != null) {
            WorldLookupTable table = plugin.obfuscator().lookupTable(settings, world.getEnvironment());
            List<BlockPos> coords = RevealCoordinates.collect(
                    x, y, z, plugin.config().updateRadius(), true,
                    world.getMinHeight(), world.getMaxHeight());
            for (BlockPos pos : coords) {
                if (!world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) {
                    continue;
                }
                Material m = world.getBlockAt(pos.x(), pos.y(), pos.z()).getType();
                if (table.isHostRock(registry.idOf(m))
                        && pos.y() >= settings.decoyMinY() && pos.y() <= settings.decoyMaxY()) {
                    decoyTargets.add(key(pos.x(), pos.y(), pos.z()));
                }
            }
        }

        dispatchRealBlocks(player, world, oreTargets, decoyTargets);
    }

    /**
     * Handles {@code PlayerInteractEvent} right-click block face interaction so
     * right-clicking a block face immediately syncs any exposed concealed block
     * or decoy host block within {@code update-radius} without leaking buried ores.
     */
    public void handleRightClickFace(Player player, Block clickedBlock, BlockFace face) {
        if (player == null || clickedBlock == null) {
            return;
        }
        if (plugin.digGuard() != null && plugin.digGuard().isRevealSuppressed(player.getUniqueId())) {
            return;
        }
        World world = clickedBlock.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled() || isPlayerBypassedMainThread(player)) {
            return;
        }

        int x = clickedBlock.getX();
        int y = clickedBlock.getY();
        int z = clickedBlock.getZ();

        // Guard against illegal packet clicks through solid walls.
        if (isBuriedInWorld(world, x, y, z)) {
            return;
        }

        WorldLookupTable table = plugin.obfuscator().lookupTable(settings, world.getEnvironment());
        List<BlockPos> coords = RevealCoordinates.collect(
                x, y, z, plugin.config().updateRadius(), true,
                world.getMinHeight(), world.getMaxHeight());

        Set<Long> oreTargets = new LinkedHashSet<>();
        Set<Long> decoyTargets = settings.fakeOresEnabled() ? new LinkedHashSet<>() : null;

        for (BlockPos pos : coords) {
            int nx = pos.x();
            int ny = pos.y();
            int nz = pos.z();
            if (!world.isChunkLoaded(nx >> 4, nz >> 4)) {
                continue;
            }
            Material mat = world.getBlockAt(nx, ny, nz).getType();
            boolean isTarget = (settings.hiddenBlocks().contains(mat)
                    && ny >= settings.minY() && ny <= settings.maxY())
                    || (settings.storageHidingEnabled() && settings.storageBlocks().contains(mat));
            if (isTarget) {
                if (!isBuriedInWorld(world, nx, ny, nz)
                        && !isRevealed(player.getUniqueId(), world.getUID(), nx, ny, nz)) {
                    oreTargets.add(key(nx, ny, nz));
                }
            } else if (decoyTargets != null
                    && ny >= settings.decoyMinY() && ny <= settings.decoyMaxY()
                    && table.isHostRock(registry.idOf(mat))) {
                decoyTargets.add(key(nx, ny, nz));
            }
        }

        // Also check the block adjacent to the interacted face (e.g. placing a torch/block).
        if (face != null && face != BlockFace.SELF) {
            int fx = x + face.getModX();
            int fy = y + face.getModY();
            int fz = z + face.getModZ();
            if (fy >= world.getMinHeight() && fy < world.getMaxHeight()
                    && world.isChunkLoaded(fx >> 4, fz >> 4)) {
                Material fMat = world.getBlockAt(fx, fy, fz).getType();
                if (decoyTargets != null && table.isHostRock(registry.idOf(fMat))) {
                    decoyTargets.add(key(fx, fy, fz));
                }
            }
        }

        dispatchRealBlocks(player, world, oreTargets, decoyTargets);
    }

    /**
     * Sends deduplicated batched real-block updates for a list of newly exposed
     * explosion/piston blocks across the configured {@code update-radius}.
     */
    public void revealExposedBlocks(World world, List<Block> exposedBlocks, boolean revealRealOres) {
        if (world == null || exposedBlocks == null || exposedBlocks.isEmpty()) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        WorldLookupTable table = plugin.obfuscator().lookupTable(settings, world.getEnvironment());
        int radius = plugin.config().updateRadius();
        int minH = world.getMinHeight();
        int maxH = world.getMaxHeight();

        Set<Long> oreTargets = revealRealOres ? new LinkedHashSet<>() : null;
        Set<Long> decoyTargets = settings.fakeOresEnabled() ? new LinkedHashSet<>() : null;

        for (Block block : exposedBlocks) {
            if (block == null) {
                continue;
            }
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            List<BlockPos> coords = RevealCoordinates.collect(x, y, z, radius, true, minH, maxH);
            for (BlockPos pos : coords) {
                int nx = pos.x();
                int ny = pos.y();
                int nz = pos.z();
                if (!world.isChunkLoaded(nx >> 4, nz >> 4)) {
                    continue;
                }
                Material mat = world.getBlockAt(nx, ny, nz).getType();
                boolean isTarget = (settings.hiddenBlocks().contains(mat)
                        && ny >= settings.minY() && ny <= settings.maxY())
                        || (settings.storageHidingEnabled() && settings.storageBlocks().contains(mat));
                if (oreTargets != null && isTarget) {
                    boolean direct = (nx == x && ny == y && nz == z)
                            || RevealCoordinates.isFaceAdjacent(nx, ny, nz, x, y, z);
                    if (direct || !isBuriedInWorld(world, nx, ny, nz)) {
                        oreTargets.add(key(nx, ny, nz));
                    }
                } else if (decoyTargets != null
                        && ny >= settings.decoyMinY() && ny <= settings.decoyMaxY()
                        && table.isHostRock(registry.idOf(mat))) {
                    decoyTargets.add(key(nx, ny, nz));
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
        boolean hasDecoys = decoyTargets != null && !decoyTargets.isEmpty();
        if (!hasOres && !hasDecoys) {
            return;
        }

        Block anchor = exposedBlocks.get(0);
        List<Player> receivers = collectReceivers(world, null,
                anchor.getX(), anchor.getY(), anchor.getZ());
        for (Player receiver : receivers) {
            if (isPlayerBypassedMainThread(receiver)) {
                continue;
            }
            dispatchRealBlocks(receiver, world, oreTargets, decoyTargets);
        }
    }

    /**
     * Main-thread proximity & line-of-sight check revealing concealed storage
     * blocks ({@code CHEST}, {@code BARREL}, {@code SHULKER_BOX}, {@code SPAWNER},
     * {@code TRIAL_SPAWNER}, {@code VAULT}, {@code ENDER_CHEST}) seamlessly
     * when a player approaches them with clear line-of-sight or uncovers them.
     */
    public void tickProximityStorageReveal() {
        if (Bukkit.getServer() == null || !Bukkit.isPrimaryThread()) {
            return;
        }
        HiddenStorageTracker tracker = plugin.storageTracker();
        if (tracker.totalTracked() == 0) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isPlayerBypassedMainThread(player)) {
                continue;
            }
            World world = player.getWorld();
            WorldSettings settings = plugin.config().settingsFor(world);
            if (settings == null || !settings.enabled() || !settings.storageHidingEnabled()) {
                continue;
            }
            revealNearbyStorageForPlayer(player, world, settings, tracker);
        }
    }

    private void revealNearbyStorageForPlayer(Player player,
                                              World world,
                                              WorldSettings settings,
                                              HiddenStorageTracker tracker) {
        Location eyeLoc = player.getEyeLocation();
        double ex = eyeLoc.getX();
        double ey = eyeLoc.getY();
        double ez = eyeLoc.getZ();

        int radius = settings.storageRevealRadius();
        double radiusSq = (double) radius * radius;
        int chunkRadius = (radius >> 4) + 1;
        int pcx = eyeLoc.getBlockX() >> 4;
        int pcz = eyeLoc.getBlockZ() >> 4;

        UUID playerId = player.getUniqueId();
        UUID worldId = world.getUID();
        Set<Long> toReveal = null;

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                Set<Long> entries = tracker.chunkEntries(worldId, cx, cz);
                if (entries.isEmpty() || !world.isChunkLoaded(cx, cz)) {
                    continue;
                }
                for (long packed : entries) {
                    int bx = HiddenStorageTracker.unpackX(packed);
                    int by = HiddenStorageTracker.unpackY(packed);
                    int bz = HiddenStorageTracker.unpackZ(packed);
                    if (isRevealed(playerId, worldId, bx, by, bz)) {
                        continue;
                    }
                    double ddx = (bx + 0.5) - ex;
                    double ddy = (by + 0.5) - ey;
                    double ddz = (bz + 0.5) - ez;
                    double distSq = ddx * ddx + ddy * ddy + ddz * ddz;
                    if (distSq > radiusSq) {
                        continue;
                    }
                    if (isBuriedInWorld(world, bx, by, bz)) {
                        continue;
                    }
                    if (!settings.storageRequireLineOfSight()
                            || hasLineOfSight(world, eyeLoc, bx, by, bz, Math.sqrt(distSq))) {
                        if (toReveal == null) {
                            toReveal = new LinkedHashSet<>();
                        }
                        toReveal.add(key(bx, by, bz));
                    }
                }
            }
        }

        if (toReveal != null && !toReveal.isEmpty()) {
            dispatchRealBlocks(player, world, toReveal, null);
        }
    }

    private static boolean hasLineOfSight(World world,
                                          Location eyeLoc,
                                          int bx,
                                          int by,
                                          int bz,
                                          double distance) {
        if (distance <= 1.75) {
            return true;
        }
        Vector dir = new Vector(
                (bx + 0.5) - eyeLoc.getX(),
                (by + 0.5) - eyeLoc.getY(),
                (bz + 0.5) - eyeLoc.getZ()
        ).normalize();
        RayTraceResult hit = world.rayTraceBlocks(
                eyeLoc, dir, distance + 0.5, FluidCollisionMode.NEVER, true);
        if (hit == null || hit.getHitBlock() == null) {
            return true;
        }
        Block hitBlock = hit.getHitBlock();
        return hitBlock.getX() == bx && hitBlock.getY() == by && hitBlock.getZ() == bz;
    }

    /**
     * Dispatches real block updates efficiently: groups blocks per 16x16x16
     * chunk section and sends {@link WrapperPlayServerMultiBlockChange} when
     * multiple blocks share a section or {@link WrapperPlayServerBlockChange}
     * for single blocks, plus Paper {@code sendBlockUpdate} for {@link TileState}
     * storage blocks.
     */
    private void dispatchRealBlocks(Player player,
                                    World world,
                                    Set<Long> oreTargets,
                                    Set<Long> decoyTargets) {
        boolean hasOres = oreTargets != null && !oreTargets.isEmpty();
        boolean hasDecoys = decoyTargets != null && !decoyTargets.isEmpty();
        if (!hasOres && !hasDecoys) {
            return;
        }

        UUID playerId = player.getUniqueId();
        UUID worldId = world.getUID();
        int minH = world.getMinHeight();
        int maxH = world.getMaxHeight();

        Map<Long, List<WrapperPlayServerMultiBlockChange.EncodedBlock>> bySection = new HashMap<>(4);
        List<Block> tileUpdates = null;

        if (hasOres) {
            for (long posKey : oreTargets) {
                tileUpdates = collectSendEntry(playerId, worldId, world, posKey, true, minH, maxH,
                        bySection, tileUpdates);
            }
        }
        if (hasDecoys) {
            for (long posKey : decoyTargets) {
                if (hasOres && oreTargets.contains(posKey)) {
                    continue;
                }
                tileUpdates = collectSendEntry(playerId, worldId, world, posKey, false, minH, maxH,
                        bySection, tileUpdates);
            }
        }

        for (Map.Entry<Long, List<WrapperPlayServerMultiBlockChange.EncodedBlock>> entry : bySection.entrySet()) {
            List<WrapperPlayServerMultiBlockChange.EncodedBlock> blocks = entry.getValue();
            if (blocks.size() == 1) {
                WrapperPlayServerMultiBlockChange.EncodedBlock b = blocks.get(0);
                WrapperPlayServerBlockChange packet = new WrapperPlayServerBlockChange(
                        new Vector3i(b.getX(), b.getY(), b.getZ()), b.getBlockId());
                plugin.packetEvents().sendPacket(player, packet);
            } else {
                long secKey = entry.getKey();
                Vector3i sectionPos = new Vector3i(
                        unpackSectionX(secKey),
                        unpackSectionY(secKey),
                        unpackSectionZ(secKey));
                WrapperPlayServerMultiBlockChange packet = new WrapperPlayServerMultiBlockChange(
                        sectionPos,
                        Boolean.TRUE,
                        blocks.toArray(new WrapperPlayServerMultiBlockChange.EncodedBlock[0]));
                plugin.packetEvents().sendPacket(player, packet);
            }
        }

        if (tileUpdates != null) {
            for (Block block : tileUpdates) {
                try {
                    BlockState state = block.getState(false);
                    if (state instanceof TileState tileState) {
                        player.sendBlockUpdate(block.getLocation(), tileState);
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort tile entity sync.
                }
            }
        }
    }

    private List<Block> collectSendEntry(UUID playerId,
                                         UUID worldId,
                                         World world,
                                         long posKey,
                                         boolean markRevealed,
                                         int minH,
                                         int maxH,
                                         Map<Long, List<WrapperPlayServerMultiBlockChange.EncodedBlock>> bySection,
                                         List<Block> tileUpdates) {
        int x = unpackX(posKey);
        int y = unpackY(posKey);
        int z = unpackZ(posKey);
        if (y < minH || y >= maxH || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return tileUpdates;
        }
        Block block = world.getBlockAt(x, y, z);
        Material mat = block.getType();
        if (mat.isAir()) {
            return tileUpdates;
        }
        int globalId = registry.idOf(block.getBlockData());
        if (globalId < 0) {
            return tileUpdates;
        }
        if (markRevealed) {
            markRevealed(playerId, worldId, x, z, posKey);
            if (isTileStorageMaterial(mat)) {
                if (tileUpdates == null) {
                    tileUpdates = new ArrayList<>(4);
                }
                tileUpdates.add(block);
            }
        }
        long secKey = packSectionKey(x >> 4, y >> 4, z >> 4);
        bySection.computeIfAbsent(secKey, k -> new ArrayList<>(4))
                .add(new WrapperPlayServerMultiBlockChange.EncodedBlock(globalId, x, y, z));
        return tileUpdates;
    }

    private static boolean isTileStorageMaterial(Material mat) {
        if (mat == null) {
            return false;
        }
        String name = mat.name();
        return "CHEST".equals(name)
                || "TRAPPED_CHEST".equals(name)
                || "BARREL".equals(name)
                || "ENDER_CHEST".equals(name)
                || "SPAWNER".equals(name)
                || "TRIAL_SPAWNER".equals(name)
                || "VAULT".equals(name)
                || "SHULKER_BOX".equals(name)
                || name.endsWith("_SHULKER_BOX");
    }

    private boolean isPlayerBypassedMainThread(Player player) {
        if (player == null) {
            return true;
        }
        if (player.hasPermission("antixag.bypass")) {
            return true;
        }
        GameMode gm = player.getGameMode();
        if (plugin.config().bypassCreative() && gm == GameMode.CREATIVE) {
            return true;
        }
        if (plugin.config().bypassSpectator() && gm == GameMode.SPECTATOR) {
            return true;
        }
        return plugin.config().hideOnlyInSurvival()
                && gm != GameMode.SURVIVAL && gm != GameMode.ADVENTURE;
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

    // =========================================================================
    //  Per-Player Chunk-Indexed Reveal State
    // =========================================================================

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

    /** Main-thread check whether all 6 neighbors are opaque occluding cubes. */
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

    private static long packSectionKey(int sx, int sy, int sz) {
        return ((long) (sx & 0x3FFFFF) << 42)
                | ((long) (sz & 0x3FFFFF) << 20)
                | ((sy + 524288) & 0xFFFFFL);
    }

    private static int unpackSectionX(long key) {
        int x = (int) ((key >> 42) & 0x3FFFFF);
        return (x & 0x200000) != 0 ? x - 0x400000 : x;
    }

    private static int unpackSectionY(long key) {
        return (int) (key & 0xFFFFFL) - 524288;
    }

    private static int unpackSectionZ(long key) {
        int z = (int) ((key >> 20) & 0x3FFFFF);
        return (z & 0x200000) != 0 ? z - 0x400000 : z;
    }
}
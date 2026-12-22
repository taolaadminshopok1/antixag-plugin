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
import vn.madoez.antixag.engine.BlockSource;
import vn.madoez.antixag.protocol.ChunkObfuscator;
import vn.madoez.antixag.protocol.ChunkPacketCodec;
import vn.madoez.antixag.util.BlockPos;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.WrappedLevelChunkData;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Intercepts outgoing {@code MAP_CHUNK} packets asynchronously (off the Main
 * Server Thread via ProtocolLib {@code AsynchronousManager}) and also keeps
 * {@code CHUNK_BATCH_FINISHED} strictly ordered in the same sending queue on
 * Minecraft 1.20.2+ servers.
 *
 * <p>Uses {@link vn.madoez.antixag.protocol.ChunkBorderCache} on async worker
 * threads so non-thread-safe Bukkit world access is never triggered while still
 * resolving cross-chunk cave exposure accurately.</p>
 */
public final class ChunkPacketListener extends PacketAdapter {

    private final AntiXagPlugin plugin;
    private final ChunkObfuscator obfuscator;

    public ChunkPacketListener(AntiXagPlugin plugin, ChunkObfuscator obfuscator) {
        super(plugin, ListenerPriority.LOW, buildListeningTypes());
        this.plugin = plugin;
        this.obfuscator = obfuscator;
    }

    private static List<PacketType> buildListeningTypes() {
        List<PacketType> types = new ArrayList<>(2);
        types.add(PacketType.Play.Server.MAP_CHUNK);
        try {
            if (PacketType.Play.Server.CHUNK_BATCH_FINISHED.isSupported()) {
                types.add(PacketType.Play.Server.CHUNK_BATCH_FINISHED);
            }
        } catch (Throwable ignored) {
            // Older versions without 1.20.2+ chunk batching listen to MAP_CHUNK only.
        }
        return types;
    }

    @Override
    public void onPacketSending(PacketEvent event) {
        if (event.isCancelled()) {
            return;
        }
        if (event.getPacketType() != PacketType.Play.Server.MAP_CHUNK) {
            // Let CHUNK_BATCH_FINISHED ride inside the same ordered queue cleanly.
            return;
        }

        Player player = event.getPlayer();
        if (player == null || event.isPlayerTemporary()) {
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

        int chunkX;
        int chunkZ;
        try {
            chunkX = packet.getIntegers().read(0);
            chunkZ = packet.getIntegers().read(1);
        } catch (RuntimeException exception) {
            return;
        }

        try {
            if (!rewrite(packet, chunkX, chunkZ, world, settings, player)) {
                plugin.getLogger().fine("Unable to rewrite chunk packet for " + player.getName());
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Failed to obfuscate chunk " + chunkX + "/" + chunkZ
                    + ": " + exception.getMessage());
            if (plugin.config().debug()) {
                plugin.getLogger().warning("Stack trace: " + stackTrace(exception));
            }
        }
    }

    private boolean rewrite(PacketContainer packet,
                            int chunkX,
                            int chunkZ,
                            World world,
                            WorldSettings settings,
                            Player player) {
        WrappedLevelChunkData.ChunkData chunkData = readChunkData(packet);
        byte[] buffer = chunkData != null ? chunkData.getBuffer() : readFallbackBuffer(packet);
        if (buffer == null || buffer.length == 0) {
            return false;
        }

        long startNanos = System.nanoTime();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        boolean primaryThread = Bukkit.getServer() == null || Bukkit.isPrimaryThread();

        // Off-main-thread execution relies on ChunkBorderCache instead of unsafe world.getBlockAt().
        BlockSource external = !primaryThread ? null : (x, y, z) -> {
            if (y < minY || y >= maxY) {
                return Material.BEDROCK;
            }
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                return null;
            }
            return world.getBlockAt(x, y, z).getType();
        };

        Set<BlockPos> exclusions = settings.hidePlacedBlocks()
                ? null
                : plugin.playerPlacedInChunk(world.getUID(), chunkX, chunkZ);

        ChunkObfuscator.Result result = obfuscator.obfuscate(
                buffer,
                world.getUID(),
                chunkX,
                chunkZ,
                minY,
                maxY,
                world.getEnvironment(),
                external,
                plugin.borderCache(),
                settings,
                plugin.wireFormat(),
                exclusions);

        long elapsed = System.nanoTime() - startNanos;
        plugin.recordChunkTiming(elapsed);
        plugin.countChunk();

        if (plugin.revealer() != null) {
            plugin.revealer().clearRevealed(player, chunkX, chunkZ);
        }

        if (result.hiddenCount() <= 0 && result.fakeCount() <= 0) {
            plugin.countChunkSkipped();
            return true;
        }

        if (chunkData != null) {
            chunkData.setBuffer(result.buffer());
            stripConcealedBlockEntities(chunkData, chunkX, chunkZ, result);
        } else if (!writeFallbackBuffer(packet, result.buffer())) {
            return false;
        }

        if (result.hiddenCount() > 0) {
            plugin.countOres(result.hiddenCount());
        }
        if (result.fakeCount() > 0) {
            plugin.countFakeOres(result.fakeCount());
        }

        if (plugin.config().debug()) {
            plugin.debug("Chunk " + chunkX + "/" + chunkZ + " for " + player.getName()
                    + " [" + (primaryThread ? "main" : "async") + "]"
                    + ": hid=" + result.hiddenCount()
                    + ", decoys=" + result.fakeCount()
                    + ", time=" + String.format(java.util.Locale.ROOT, "%.3fms", elapsed / 1_000_000.0));
        }
        return true;
    }

    private void stripConcealedBlockEntities(WrappedLevelChunkData.ChunkData chunkData,
                                             int chunkX,
                                             int chunkZ,
                                             ChunkObfuscator.Result result) {
        if (result.hiddenCount() <= 0) {
            return;
        }
        try {
            List<WrappedLevelChunkData.BlockEntityInfo> entities = chunkData.getBlockEntityInfo();
            if (entities == null || entities.isEmpty()) {
                return;
            }
            int originX = chunkX * 16;
            int originZ = chunkZ * 16;
            List<WrappedLevelChunkData.BlockEntityInfo> filtered = null;
            for (int i = 0; i < entities.size(); i++) {
                WrappedLevelChunkData.BlockEntityInfo info = entities.get(i);
                if (info == null) {
                    continue;
                }
                if (result.isConcealedAt(
                        originX + info.getSectionX(),
                        info.getY(),
                        originZ + info.getSectionZ())) {
                    if (filtered == null) {
                        filtered = new ArrayList<>(entities.subList(0, i));
                    }
                } else if (filtered != null) {
                    filtered.add(info);
                }
            }
            if (filtered != null) {
                chunkData.setBlockEntityInfo(filtered);
            }
        } catch (Throwable ignored) {
            // Best-effort tile entity filtering across ProtocolLib/server variants.
        }
    }

    private WrappedLevelChunkData.ChunkData readChunkData(PacketContainer packet) {
        try {
            WrappedLevelChunkData.ChunkData chunkData = packet.getLevelChunkData().read(0);
            if (chunkData != null && chunkData.getBuffer() != null && chunkData.getBuffer().length > 0) {
                return chunkData;
            }
        } catch (Throwable throwable) {
            plugin.debug("ProtocolLib chunk wrapper unavailable: " + throwable.getMessage());
        }
        return null;
    }

    private byte[] readFallbackBuffer(PacketContainer packet) {
        ChunkPacketCodec.ChunkBuffer fallback = ChunkPacketCodec.locate(packet);
        return fallback == null ? null : fallback.read();
    }

    private boolean writeFallbackBuffer(PacketContainer packet, byte[] buffer) {
        ChunkPacketCodec.ChunkBuffer fallback = ChunkPacketCodec.locate(packet);
        return fallback != null && fallback.write(buffer);
    }

    private static String stackTrace(Throwable throwable) {
        java.io.StringWriter writer = new java.io.StringWriter();
        throwable.printStackTrace(new java.io.PrintWriter(writer));
        return writer.toString();
    }
}
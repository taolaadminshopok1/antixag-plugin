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
import vn.madoez.antixag.protocol.ChunkObfuscator;
import vn.madoez.antixag.protocol.PlayerContextCache;
import vn.madoez.antixag.util.BlockPos;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * PacketEvents 2.x listener intercepting outgoing {@code CHUNK_DATA} packets
 * on Netty I/O threads with zero Bukkit {@code World}/{@code Block}/{@code Player}
 * API calls.
 *
 * <p>Uses {@link PlayerContextCache}, {@link vn.madoez.antixag.protocol.WorldLookupTable},
 * {@link vn.madoez.antixag.protocol.ChunkBorderCache}, and
 * {@link vn.madoez.antixag.protocol.HiddenStorageTracker} for lock-free,
 * Zero-GC chunk obfuscation across Paper/Purpur 1.21.x / 1.21.11.</p>
 */
public final class ChunkPacketListener extends PacketListenerAbstract {

    private final AntiXagPlugin plugin;
    private final ChunkObfuscator obfuscator;

    public ChunkPacketListener(AntiXagPlugin plugin, ChunkObfuscator obfuscator) {
        super(PacketListenerPriority.LOW);
        this.plugin = plugin;
        this.obfuscator = obfuscator;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled() || event.getPacketType() != PacketType.Play.Server.CHUNK_DATA) {
            return;
        }
        User user = event.getUser();
        if (user == null) {
            return;
        }
        UUID playerId = user.getUUID();
        if (playerId == null) {
            return;
        }

        PlayerContextCache.PlayerContext ctx = plugin.playerContexts().get(playerId);
        if (ctx == null || ctx.isBypassed(plugin.config())) {
            return;
        }

        WorldSettings settings = plugin.config().settingsForWorldName(ctx.worldName());
        if (settings == null || !settings.enabled()) {
            return;
        }

        WorldSettings.EngineMode effectiveMode = plugin.msptThrottle().effectiveMode(settings.engineMode());
        if (effectiveMode == WorldSettings.EngineMode.OFF) {
            return;
        }

        try {
            long startNanos = System.nanoTime();
            WrapperPlayServerChunkData wrapper = new WrapperPlayServerChunkData(event);
            Column column = wrapper.getColumn();
            if (column == null || column.getChunks() == null || column.getChunks().length == 0) {
                return;
            }

            int chunkX = column.getX();
            int chunkZ = column.getZ();

            Set<BlockPos> exclusions = settings.hidePlacedBlocks()
                    ? null
                    : plugin.playerPlacedInChunk(ctx.worldId(), chunkX, chunkZ);

            ChunkObfuscator.ColumnResult result = obfuscator.obfuscateColumn(
                    column,
                    ctx.worldId(),
                    ctx.minHeight(),
                    ctx.maxHeight(),
                    ctx.environment(),
                    settings,
                    effectiveMode,
                    plugin.borderCache(),
                    plugin.storageTracker(),
                    ctx.x(),
                    ctx.y(),
                    ctx.z(),
                    true,
                    exclusions
            );

            long elapsed = System.nanoTime() - startNanos;
            plugin.recordChunkTiming(elapsed);
            plugin.countChunk();

            if (plugin.revealer() != null) {
                plugin.revealer().clearRevealed(playerId, ctx.worldId(), chunkX, chunkZ);
            }

            if (!result.modified()) {
                plugin.countChunkSkipped();
                return;
            }

            TileEntity[] filteredTiles = result.filteredTileEntities();
            if (filteredTiles != null) {
                wrapper.setColumn(rebuildColumnWithTiles(column, filteredTiles));
            }
            event.markForReEncode(true);

            if (result.hiddenCount() > 0) {
                plugin.countOres(result.hiddenCount());
            }
            if (result.fakeCount() > 0) {
                plugin.countFakeOres(result.fakeCount());
            }

            if (plugin.config().debug()) {
                plugin.debug("Chunk " + chunkX + "/" + chunkZ + " [" + ctx.worldName()
                        + ", mode=" + effectiveMode + "] for " + ctx.name()
                        + ": hid=" + result.hiddenCount()
                        + ", storage=" + result.storageHiddenCount()
                        + ", decoys=" + result.fakeCount()
                        + ", time=" + String.format(Locale.ROOT, "%.1fus", elapsed / 1_000.0));
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Failed to obfuscate chunk packet for "
                    + ctx.name() + ": " + exception.getMessage());
        }
    }

    /**
     * Reconstructs a PacketEvents {@link Column} with filtered tile entities
     * while preserving both 1.21.5+ map heightmaps and legacy NBT heightmaps.
     */
    public static Column rebuildColumnWithTiles(Column original, TileEntity[] filteredTiles) {
        if (original.getHeightmaps() != null) {
            return new Column(
                    original.getX(),
                    original.getZ(),
                    original.isFullChunk(),
                    original.getChunks(),
                    filteredTiles,
                    original.getHeightmaps()
            );
        }
        return new Column(
                original.getX(),
                original.getZ(),
                original.isFullChunk(),
                original.getChunks(),
                filteredTiles,
                original.getHeightMaps()
        );
    }
}
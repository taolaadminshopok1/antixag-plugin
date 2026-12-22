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

import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Reacts to block, explosion, piston, player, and chunk lifecycle events so
 * fast miners see zero ghost blocks, Engine Mode 2 decoy ores never flash, and
 * chunk/player caches never leak memory.
 */
public final class BlockListener implements Listener {

    private final AntiXagPlugin plugin;

    public BlockListener(AntiXagPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        Block block = event.getBlock();
        WorldSettings settings = plugin.config().settingsFor(block.getWorld());
        if (settings == null || !settings.enabled()) {
            return;
        }
        plugin.revealer().handleBlockDamage(event.getPlayer(), block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();

        plugin.unmarkPlayerPlaced(world.getUID(), x, y, z);

        Player player = event.getPlayer();
        if (plugin.digGuard() != null) {
            plugin.digGuard().recordValidBreak(player.getUniqueId());
        }

        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }

        // Synchronous tick-0 reveal & decoy cleanup: zeroes out Ghost Blocks on
        // Efficiency V + Haste II insta-mine without waiting an extra tick.
        plugin.revealer().revealBrokenNeighborsZeroTick(world, player, x, y, z);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (!settings.hiddenBlocks().contains(block.getType())) {
            return;
        }
        if (!settings.hidePlacedBlocks()) {
            plugin.markPlayerPlaced(world.getUID(), block.getX(), block.getY(), block.getZ());
            plugin.revealer().reveal(event.getPlayer().getUniqueId(), world.getUID(),
                    block.getX(), block.getY(), block.getZ());
        } else {
            plugin.debug("A hidden block was placed at " + block.getX() + "/"
                    + block.getY() + "/" + block.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        handlePiston(event.getBlock().getWorld(), event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        handlePiston(event.getBlock().getWorld(), event.getBlocks());
    }

    private void handlePiston(World world, List<Block> blocks) {
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled() || blocks.isEmpty()) {
            return;
        }
        List<Block> snapshot = new ArrayList<>(blocks);
        for (Block block : snapshot) {
            plugin.unmarkPlayerPlaced(world.getUID(), block.getX(), block.getY(), block.getZ());
        }
        plugin.getServer().getScheduler().runTask(plugin, () ->
                plugin.revealer().revealExposedBlocks(world, snapshot, true));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        handleExplosion(event.getEntity().getWorld(), event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        handleExplosion(event.getBlock().getWorld(), event.blockList());
    }

    private void handleExplosion(World world, List<Block> affectedBlocks) {
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled() || affectedBlocks.isEmpty()) {
            return;
        }
        List<Block> snapshot = new ArrayList<>(affectedBlocks);
        for (Block block : snapshot) {
            plugin.unmarkPlayerPlaced(world.getUID(), block.getX(), block.getY(), block.getZ());
        }
        plugin.debug("An explosion changed " + snapshot.size() + " blocks in " + world.getName());

        plugin.getServer().getScheduler().runTask(plugin, () -> {
            // In GRADUALLY / FULL_VEIN, ores on the crater surface are genuinely exposed.
            // In ALL mode with protect-from-explosions=true, keep crater ores concealed
            // while still clearing decoy fake ores on the crater walls.
            boolean allowCraterReveal = !plugin.config().protectFromExplosions()
                    || settings.hideMode() != WorldSettings.HideMode.ALL;
            plugin.revealer().revealExposedBlocks(world, snapshot, allowCraterReveal);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () ->
                plugin.revealer().revealAround(world, null,
                        block.getX(), block.getY(), block.getZ(), false));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (block.getType().isOccluding() && !event.getNewState().getType().isOccluding()) {
            plugin.getServer().getScheduler().runTask(plugin, () ->
                    plugin.revealer().revealAround(world, null,
                            block.getX(), block.getY(), block.getZ(), false));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        Block to = event.getToBlock();
        World world = to.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (!to.getType().isAir() && !to.isLiquid() && to.getType().isOccluding()
                && !settings.hiddenBlocks().contains(to.getType())) {
            plugin.getServer().getScheduler().runTask(plugin, () ->
                    plugin.revealer().revealAround(world, null,
                            to.getX(), to.getY(), to.getZ(), false));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (block.getType().isOccluding() && !event.getTo().isOccluding()) {
            plugin.getServer().getScheduler().runTask(plugin, () ->
                    plugin.revealer().revealAround(world, null,
                            block.getX(), block.getY(), block.getZ(), false));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        plugin.refreshBypassCache(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        plugin.clearPlayerCaches(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        plugin.refreshBypassCache(player);
        if (plugin.config().restoreOnUnload()) {
            plugin.revealer().clearWorld(player.getUniqueId(), event.getFrom().getUID());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerGameModeChange(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        plugin.refreshBypassCache(player);
        if (!plugin.config().hideOnlyInSurvival() || !plugin.config().refreshOnGamemodeChange()) {
            return;
        }
        GameMode previous = player.getGameMode();
        GameMode next = event.getNewGameMode();
        if ((previous == GameMode.SURVIVAL) == (next == GameMode.SURVIVAL)) {
            return;
        }
        World world = player.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getWorld().equals(world)) {
                plugin.refreshChunksAround(player, 3);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        plugin.borderCache().evictChunk(world.getUID(), chunk.getX(), chunk.getZ());
        if (plugin.config().restoreOnUnload()) {
            plugin.revealer().clearChunkForAll(world.getUID(), chunk.getX(), chunk.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        World world = event.getWorld();
        plugin.borderCache().evictWorld(world.getUID());
        plugin.clearPlacedForWorld(world.getUID());
    }
}
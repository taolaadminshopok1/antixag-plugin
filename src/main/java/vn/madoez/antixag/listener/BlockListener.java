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
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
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
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Main-thread Bukkit listener driving Zero-Ghost-Block reveals (block break,
 * explosions including TNT/Creeper/Bed/Wind Charge, pistons, burn/fade,
 * right-click block face interaction) and maintaining Netty-safe caches.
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
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(clicked.getWorld());
        if (settings == null || !settings.enabled()) {
            return;
        }
        plugin.revealer().handleRightClickFace(event.getPlayer(), clicked, event.getBlockFace());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();

        plugin.unmarkPlayerPlaced(world.getUID(), x, y, z);
        plugin.storageTracker().remove(world.getUID(), x, y, z);

        Player player = event.getPlayer();
        if (plugin.digGuard() != null) {
            plugin.digGuard().recordValidBreak(player.getUniqueId());
        }

        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }

        // Synchronous tick-0 reveal & decoy cleanup within update-radius.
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
        boolean isHiddenOre = settings.hiddenBlocks().contains(block.getType());
        boolean isStorage = settings.storageHidingEnabled()
                && settings.storageBlocks().contains(block.getType());
        if (!isHiddenOre && !isStorage) {
            return;
        }
        if (!settings.hidePlacedBlocks()) {
            plugin.markPlayerPlaced(world.getUID(), block.getX(), block.getY(), block.getZ());
            plugin.revealer().reveal(event.getPlayer().getUniqueId(), world.getUID(),
                    block.getX(), block.getY(), block.getZ());
        } else if (isStorage) {
            plugin.storageTracker().add(world.getUID(), block.getX(), block.getY(), block.getZ());
            plugin.revealer().reveal(event.getPlayer().getUniqueId(), world.getUID(),
                    block.getX(), block.getY(), block.getZ());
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
            plugin.storageTracker().remove(world.getUID(), block.getX(), block.getY(), block.getZ());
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
            plugin.storageTracker().remove(world.getUID(), block.getX(), block.getY(), block.getZ());
        }
        plugin.debug("Explosion affected " + snapshot.size() + " blocks in " + world.getName());

        plugin.getServer().getScheduler().runTask(plugin, () -> {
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

    // ---- Main-thread PlayerContextCache & lifecycle updates ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        plugin.playerContexts().refresh(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        plugin.clearPlayerCaches(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        plugin.playerContexts().refresh(player);
        if (plugin.config().restoreOnUnload()) {
            plugin.revealer().clearWorld(player.getUniqueId(), event.getFrom().getUID());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        Player player = event.getPlayer();
        if (to.getWorld() != null && !to.getWorld().equals(player.getWorld())) {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) {
                    plugin.playerContexts().refresh(player);
                }
            });
        } else {
            plugin.playerContexts().updatePosition(player.getUniqueId(), to.getX(), to.getY(), to.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                plugin.playerContexts().refresh(player);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        if (from.getBlockX() == to.getBlockX()
                && from.getBlockY() == to.getBlockY()
                && from.getBlockZ() == to.getBlockZ()) {
            return;
        }
        plugin.playerContexts().updatePosition(
                event.getPlayer().getUniqueId(), to.getX(), to.getY(), to.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerGameModeChange(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        GameMode previous = player.getGameMode();
        GameMode next = event.getNewGameMode();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            plugin.playerContexts().refresh(player);
            if (!plugin.config().refreshOnGamemodeChange()) {
                return;
            }
            boolean prevBypass = (plugin.config().bypassCreative() && previous == GameMode.CREATIVE)
                    || (plugin.config().bypassSpectator() && previous == GameMode.SPECTATOR)
                    || (plugin.config().hideOnlyInSurvival() && previous != GameMode.SURVIVAL);
            boolean nextBypass = (plugin.config().bypassCreative() && next == GameMode.CREATIVE)
                    || (plugin.config().bypassSpectator() && next == GameMode.SPECTATOR)
                    || (plugin.config().hideOnlyInSurvival() && next != GameMode.SURVIVAL);
            if (prevBypass == nextBypass) {
                return;
            }
            World world = player.getWorld();
            WorldSettings settings = plugin.config().settingsFor(world);
            if (settings != null && settings.enabled()) {
                plugin.refreshChunksAround(player, 3);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        plugin.borderCache().evictChunk(world.getUID(), chunk.getX(), chunk.getZ());
        plugin.storageTracker().evictChunk(world.getUID(), chunk.getX(), chunk.getZ());
        if (plugin.config().restoreOnUnload()) {
            plugin.revealer().clearChunkForAll(world.getUID(), chunk.getX(), chunk.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        World world = event.getWorld();
        plugin.borderCache().evictWorld(world.getUID());
        plugin.storageTracker().evictWorld(world.getUID());
        plugin.clearPlacedForWorld(world.getUID());
    }
}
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
package vn.madoez.antixag.protocol;

import vn.madoez.antixag.config.AntiXagConfig;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lock-free snapshot cache of player/world state updated strictly on the main
 * server thread so Netty I/O packet listeners NEVER call non-thread-safe
 * Bukkit {@code Player}, {@code World}, or {@code Block} APIs.
 */
public final class PlayerContextCache {

    /**
     * Immutable Netty-safe snapshot of a connected player's world, bypass state,
     * game mode, and last known block coordinates.
     */
    public record PlayerContext(
            UUID playerId,
            String name,
            UUID worldId,
            String worldName,
            World.Environment environment,
            int minHeight,
            int maxHeight,
            boolean hasBypassPermission,
            GameMode gameMode,
            double x,
            double y,
            double z
    ) {
        public boolean isBypassed(AntiXagConfig config) {
            if (hasBypassPermission) {
                return true;
            }
            if (config == null) {
                return false;
            }
            if (config.bypassCreative() && gameMode == GameMode.CREATIVE) {
                return true;
            }
            if (config.bypassSpectator() && gameMode == GameMode.SPECTATOR) {
                return true;
            }
            return config.hideOnlyInSurvival()
                    && gameMode != GameMode.SURVIVAL
                    && gameMode != GameMode.ADVENTURE;
        }
    }

    private final Map<UUID, PlayerContext> contexts = new ConcurrentHashMap<>();

    /**
     * Refreshes the cached snapshot for a single player. Safe only on the main thread.
     */
    public void refresh(Player player) {
        if (player == null || (Bukkit.getServer() != null && !Bukkit.isPrimaryThread())) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        Location loc = player.getLocation();
        contexts.put(player.getUniqueId(), new PlayerContext(
                player.getUniqueId(),
                player.getName(),
                world.getUID(),
                world.getName(),
                world.getEnvironment(),
                world.getMinHeight(),
                world.getMaxHeight(),
                player.hasPermission("antixag.bypass"),
                player.getGameMode(),
                loc.getX(),
                loc.getY(),
                loc.getZ()
        ));
    }

    /**
     * Lightweight coordinate refresh called from main-thread move/teleport events.
     */
    public void updatePosition(UUID playerId, double x, double y, double z) {
        if (playerId == null) {
            return;
        }
        contexts.computeIfPresent(playerId, (id, old) -> new PlayerContext(
                old.playerId(),
                old.name(),
                old.worldId(),
                old.worldName(),
                old.environment(),
                old.minHeight(),
                old.maxHeight(),
                old.hasBypassPermission(),
                old.gameMode(),
                x, y, z
        ));
    }

    /**
     * Populates/refreshes snapshots for every online player on the main thread.
     */
    public void warmOnlinePlayers() {
        if (Bukkit.getServer() == null || !Bukkit.isPrimaryThread()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            refresh(player);
        }
    }

    /**
     * Directly inserts a context snapshot (useful in unit tests).
     */
    public void put(PlayerContext context) {
        if (context != null && context.playerId() != null) {
            contexts.put(context.playerId(), context);
        }
    }

    /**
     * Lock-free O(1) lookup safe to call from Netty I/O threads.
     */
    public PlayerContext get(UUID playerId) {
        return playerId == null ? null : contexts.get(playerId);
    }

    public void remove(UUID playerId) {
        if (playerId != null) {
            contexts.remove(playerId);
        }
    }

    public void clear() {
        contexts.clear();
    }

    public int size() {
        return contexts.size();
    }
}

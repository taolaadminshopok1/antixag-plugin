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

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;

import org.bukkit.entity.Player;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * External PacketEvents 2.x lifecycle guard.
 *
 * <p>AntiXag depends on the standalone PacketEvents plugin and MUST NEVER
 * invoke {@code PacketEvents.setAPI()}, {@code load()}, {@code init()}, or
 * {@code terminate()}. This bridge strictly guards
 * {@code PacketEvents.getAPI() != null && isInitialized()}, tracks every
 * registered listener, and unregisters them cleanly on plugin disable.</p>
 */
public final class PacketEventsLifecycle {

    /**
     * Minimal abstraction over the external PacketEvents runtime so lifecycle
     * guards can be verified deterministically in unit tests.
     */
    public interface Backend {

        boolean isApiPresent();

        boolean isInitialized();

        String version();

        ClientVersion serverClientVersion();

        PacketListenerCommon registerListener(PacketListenerCommon listener);

        void unregisterListener(PacketListenerCommon listener);

        void sendPacket(Player player, PacketWrapper<?> wrapper);

        void sendPacketSilently(Player player, PacketWrapper<?> wrapper);
    }

    private final Backend backend;
    private final List<PacketListenerCommon> registeredListeners = new CopyOnWriteArrayList<>();

    public PacketEventsLifecycle() {
        this(LiveBackend.INSTANCE);
    }

    public PacketEventsLifecycle(Backend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    /**
     * Checks that the external PacketEvents API instance exists and has
     * completed initialization.
     */
    public boolean isReady() {
        try {
            return backend.isApiPresent() && backend.isInitialized();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Registers a packet listener against the external PacketEvents EventManager
     * only when PacketEvents is present and initialized.
     *
     * @param listener the listener to register
     * @return {@code true} if registered, {@code false} if PacketEvents is unavailable
     */
    public boolean register(PacketListenerCommon listener) {
        if (listener == null || !isReady()) {
            return false;
        }
        PacketListenerCommon handle = backend.registerListener(listener);
        registeredListeners.add(handle != null ? handle : listener);
        return true;
    }

    /**
     * Unregisters every listener registered by AntiXag without touching the
     * shared PacketEvents plugin lifecycle.
     */
    public void unregisterAll() {
        if (registeredListeners.isEmpty()) {
            return;
        }
        List<PacketListenerCommon> snapshot = List.copyOf(registeredListeners);
        registeredListeners.clear();
        if (!backend.isApiPresent()) {
            return;
        }
        for (PacketListenerCommon listener : snapshot) {
            try {
                backend.unregisterListener(listener);
            } catch (Throwable ignored) {
                // Best-effort cleanup if PacketEvents already shut down during server stop.
            }
        }
    }

    public int registeredCount() {
        return registeredListeners.size();
    }

    public String version() {
        try {
            if (!backend.isApiPresent()) {
                return "not installed";
            }
            String v = backend.version();
            return (v == null || v.isBlank()) ? "unknown" : v;
        } catch (Throwable ignored) {
            return "unavailable";
        }
    }

    public String statusSummary() {
        try {
            if (!backend.isApiPresent()) {
                return "missing";
            }
            String ver = version();
            return backend.isInitialized()
                    ? ver + " (initialized)"
                    : ver + " (not initialized)";
        } catch (Throwable ignored) {
            return "unavailable";
        }
    }

    public ClientVersion serverClientVersion() {
        if (!isReady()) {
            return ClientVersion.V_1_21_11;
        }
        try {
            ClientVersion cv = backend.serverClientVersion();
            return cv != null ? cv : ClientVersion.V_1_21_11;
        } catch (Throwable ignored) {
            return ClientVersion.V_1_21_11;
        }
    }

    public boolean sendPacket(Player player, PacketWrapper<?> wrapper) {
        if (player == null || wrapper == null || !isReady()) {
            return false;
        }
        try {
            backend.sendPacket(player, wrapper);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean sendPacketSilently(Player player, PacketWrapper<?> wrapper) {
        if (player == null || wrapper == null || !isReady()) {
            return false;
        }
        try {
            backend.sendPacketSilently(player, wrapper);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private enum LiveBackend implements Backend {
        INSTANCE;

        @Override
        public boolean isApiPresent() {
            return PacketEvents.getAPI() != null;
        }

        @Override
        public boolean isInitialized() {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            return api != null && api.isInitialized();
        }

        @Override
        public String version() {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || api.getVersion() == null) {
                return "unknown";
            }
            return api.getVersion().toString();
        }

        @Override
        public ClientVersion serverClientVersion() {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || api.getServerManager() == null) {
                return ClientVersion.V_1_21_11;
            }
            ServerVersion sv = api.getServerManager().getVersion();
            return sv != null ? sv.toClientVersion() : ClientVersion.V_1_21_11;
        }

        @Override
        public PacketListenerCommon registerListener(PacketListenerCommon listener) {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || !api.isInitialized()) {
                return null;
            }
            return api.getEventManager().registerListener(listener);
        }

        @Override
        public void unregisterListener(PacketListenerCommon listener) {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || api.getEventManager() == null) {
                return;
            }
            api.getEventManager().unregisterListener(listener);
        }

        @Override
        public void sendPacket(Player player, PacketWrapper<?> wrapper) {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || !api.isInitialized()) {
                return;
            }
            api.getPlayerManager().sendPacket(player, wrapper);
        }

        @Override
        public void sendPacketSilently(Player player, PacketWrapper<?> wrapper) {
            PacketEventsAPI<?> api = PacketEvents.getAPI();
            if (api == null || !api.isInitialized()) {
                return;
            }
            api.getPlayerManager().sendPacketSilently(player, wrapper);
        }
    }
}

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Verifies {@link PacketEventsLifecycle} external lifecycle guards:
 * refuses registration when API is missing or uninitialized, registers cleanly
 * when initialized, and unregisters every tracked listener on disable without
 * ever invoking setAPI/load/init/terminate.
 */
class PacketEventsLifecycleTest {

    private static final class FakeBackend implements PacketEventsLifecycle.Backend {
        boolean apiPresent;
        boolean initialized;
        String version = "2.15.1";
        final List<PacketListenerCommon> registered = new ArrayList<>();
        final List<PacketListenerCommon> unregistered = new ArrayList<>();

        @Override
        public boolean isApiPresent() {
            return apiPresent;
        }

        @Override
        public boolean isInitialized() {
            return initialized;
        }

        @Override
        public String version() {
            return version;
        }

        @Override
        public ClientVersion serverClientVersion() {
            return ClientVersion.V_1_21_11;
        }

        @Override
        public PacketListenerCommon registerListener(PacketListenerCommon listener) {
            registered.add(listener);
            return listener;
        }

        @Override
        public void unregisterListener(PacketListenerCommon listener) {
            unregistered.add(listener);
        }

        @Override
        public void sendPacket(Player player, PacketWrapper<?> wrapper) {
        }

        @Override
        public void sendPacketSilently(Player player, PacketWrapper<?> wrapper) {
        }
    }

    @Test
    void rejectsRegistrationWhenApiMissingOrNotInitialized() {
        FakeBackend backend = new FakeBackend();
        backend.apiPresent = false;
        backend.initialized = false;
        PacketEventsLifecycle lifecycle = new PacketEventsLifecycle(backend);

        PacketListenerAbstract dummy = new PacketListenerAbstract() {};
        assertFalse(lifecycle.isReady());
        assertEquals("missing", lifecycle.statusSummary());
        assertFalse(lifecycle.register(dummy));
        assertEquals(0, lifecycle.registeredCount());
        assertTrue(backend.registered.isEmpty());

        // Present but not initialized yet
        backend.apiPresent = true;
        backend.initialized = false;
        assertFalse(lifecycle.isReady());
        assertEquals("2.15.1 (not initialized)", lifecycle.statusSummary());
        assertFalse(lifecycle.register(dummy));
        assertEquals(0, lifecycle.registeredCount());
        assertTrue(backend.registered.isEmpty());
    }

    @Test
    void registersAndCleanlyUnregistersListenersWhenInitialized() {
        FakeBackend backend = new FakeBackend();
        backend.apiPresent = true;
        backend.initialized = true;
        PacketEventsLifecycle lifecycle = new PacketEventsLifecycle(backend);

        PacketListenerAbstract first = new PacketListenerAbstract() {};
        PacketListenerAbstract second = new PacketListenerAbstract() {};

        assertTrue(lifecycle.isReady());
        assertEquals("2.15.1 (initialized)", lifecycle.statusSummary());
        assertTrue(lifecycle.register(first));
        assertTrue(lifecycle.register(second));
        assertEquals(2, lifecycle.registeredCount());
        assertEquals(List.of(first, second), backend.registered);

        // Clean disable unregisters all tracked listeners idempotently
        lifecycle.unregisterAll();
        assertEquals(0, lifecycle.registeredCount());
        assertEquals(List.of(first, second), backend.unregistered);

        // Calling unregisterAll again is a safe no-op
        lifecycle.unregisterAll();
        assertEquals(2, backend.unregistered.size());
    }
}

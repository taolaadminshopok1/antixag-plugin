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

import com.comphenix.protocol.utility.MinecraftReflection;
import com.comphenix.protocol.wrappers.WrappedBlockData;

import org.bukkit.Material;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, Zero-GC bridge between Bukkit {@link Material}s and numeric
 * global block state IDs used on the wire.
 *
 * <p>On startup, precomputes dense primitive lookup arrays indexed directly by
 * global block state ID so chunk obfuscation can classify every block in L1
 * cache without boxing {@link Integer} keys, reflecting into NMS, or matching
 * only default block states (catching {@code redstone_ore[lit=true]}, rotated
 * {@code chest}/{@code barrel}/{@code shulker_box} states, and waterlogged
 * non-occluding blocks reliably).</p>
 */
public final class BlockStateRegistry {

    /** Bit 0: block exposes adjacent ores (air, liquids, glass, stairs, slabs, sculk vein, glow lichen, etc.). */
    public static final int FLAG_TRANSPARENT = 1;
    /** Bit 1: Overworld stone host rock (STONE, ANDESITE, DIORITE, GRANITE). */
    public static final int FLAG_OVERWORLD_STONE = 1 << 1;
    /** Bit 2: Deepslate host rock (DEEPSLATE). */
    public static final int FLAG_DEEPSLATE_HOST = 1 << 2;
    /** Bit 3: Tuff host rock (TUFF). */
    public static final int FLAG_TUFF_HOST = 1 << 3;
    /** Bit 4: Nether stone host rock (NETHERRACK, BASALT, BLACKSTONE). */
    public static final int FLAG_NETHER_HOST = 1 << 4;
    /** Bit 5: End stone host rock (END_STONE). */
    public static final int FLAG_END_HOST = 1 << 5;

    private static final int ANY_HOST_MASK = FLAG_OVERWORLD_STONE | FLAG_DEEPSLATE_HOST
            | FLAG_TUFF_HOST | FLAG_NETHER_HOST | FLAG_END_HOST;

    private final Class<?> blockClass;
    private final Class<?> blockStateClass;
    private final Method stateByIdMethod;
    private final Method getIdMethod;
    private final Method stateGetBlockMethod;
    private final Method magicNumbersGetBlockMethod;
    private final Method magicNumbersGetMaterialMethod;
    private final int registrySize;

    private final Map<Material, Integer> idCache = new ConcurrentHashMap<>(512);
    private final Map<Integer, Material> materialCache = new ConcurrentHashMap<>(2048);
    private final boolean inMemoryOnly;

    /** Precomputed O(1) lookup tables indexed by global block state ID (Zero-GC hot path). */
    private final Material[] materialTable;
    private final byte[] flagTable;

    private BlockStateRegistry(Class<?> blockClass,
                               Class<?> blockStateClass,
                               Method stateByIdMethod,
                               Method getIdMethod,
                               Method stateGetBlockMethod,
                               Method magicNumbersGetBlockMethod,
                               Method magicNumbersGetMaterialMethod,
                               int registrySize,
                               boolean inMemoryOnly,
                               Material[] materialTable,
                               byte[] flagTable) {
        this.blockClass = blockClass;
        this.blockStateClass = blockStateClass;
        this.stateByIdMethod = stateByIdMethod;
        this.getIdMethod = getIdMethod;
        this.stateGetBlockMethod = stateGetBlockMethod;
        this.magicNumbersGetBlockMethod = magicNumbersGetBlockMethod;
        this.magicNumbersGetMaterialMethod = magicNumbersGetMaterialMethod;
        this.registrySize = registrySize;
        this.inMemoryOnly = inMemoryOnly;
        this.materialTable = materialTable;
        this.flagTable = flagTable;
    }

    /**
     * Creates an in-memory registry for unit testing without a running server.
     *
     * @param mapping initial material-to-id mapping
     * @return a test registry instance
     */
    public static BlockStateRegistry inMemory(Map<Material, Integer> mapping) {
        int maxId = 0;
        for (int id : mapping.values()) {
            maxId = Math.max(maxId, id);
        }
        int tableLen = Math.max(mapping.size(), maxId + 1);
        Material[] matTable = new Material[tableLen];
        byte[] flags = new byte[tableLen];
        BlockStateRegistry reg = new BlockStateRegistry(
                null, null, null, null, null, null, null,
                tableLen, true, matTable, flags);
        for (Map.Entry<Material, Integer> entry : mapping.entrySet()) {
            int id = entry.getValue();
            Material mat = entry.getKey();
            reg.idCache.put(mat, id);
            reg.materialCache.put(id, mat);
            if (id >= 0 && id < tableLen) {
                matTable[id] = mat;
                flags[id] = (byte) computeFlags(mat);
            }
        }
        return reg;
    }

    /**
     * Creates an in-memory registry mapping multiple numeric block state IDs to
     * shared Bukkit {@link Material}s (for testing non-default block state
     * variants such as {@code redstone_ore[lit=true]} or rotated chests).
     */
    public static BlockStateRegistry inMemoryStates(Map<Integer, Material> states,
                                                    Map<Material, Integer> defaultIds) {
        int maxId = 0;
        for (int id : states.keySet()) {
            maxId = Math.max(maxId, id);
        }
        for (int id : defaultIds.values()) {
            maxId = Math.max(maxId, id);
        }
        int tableLen = Math.max(states.size(), maxId + 1);
        Material[] matTable = new Material[tableLen];
        byte[] flags = new byte[tableLen];
        BlockStateRegistry reg = new BlockStateRegistry(
                null, null, null, null, null, null, null,
                tableLen, true, matTable, flags);
        for (Map.Entry<Integer, Material> entry : states.entrySet()) {
            int id = entry.getKey();
            Material mat = entry.getValue();
            reg.materialCache.put(id, mat);
            reg.idCache.putIfAbsent(mat, id);
            if (id >= 0 && id < tableLen) {
                matTable[id] = mat;
                flags[id] = (byte) computeFlags(mat);
            }
        }
        for (Map.Entry<Material, Integer> entry : defaultIds.entrySet()) {
            reg.idCache.put(entry.getKey(), entry.getValue());
        }
        return reg;
    }

    /**
     * Creates a registry that talks to the block state registry of the
     * running server and precomputes all block state lookup tables.
     *
     * @throws IllegalStateException when the server internals cannot be found
     */
    public static BlockStateRegistry create() {
        Class<?> blockClass = MinecraftReflection.getBlockClass();
        if (blockClass == null) {
            throw new IllegalStateException("Unable to locate the Minecraft Block class");
        }

        Class<?> blockStateClass;
        try {
            blockStateClass = WrappedBlockData.createData(Material.STONE).getHandle().getClass();
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Unable to locate the Minecraft BlockState class", exception);
        }

        Method stateById = findStatic(blockClass,
                method -> method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == int.class
                        && isStateType(method.getReturnType(), blockStateClass),
                "stateById(int)");
        Method getId = findStatic(blockClass,
                method -> method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isAssignableFrom(blockStateClass)
                        && method.getReturnType() == int.class,
                "getId(BlockState)");

        Method stateGetBlock = findInstance(blockStateClass,
                method -> method.getParameterCount() == 0
                        && method.getReturnType() == blockClass,
                "BlockState.getBlock()");

        Class<?> magicNumbers = MinecraftReflection.getCraftBukkitClass("util.CraftMagicNumbers");
        Method magicGetBlock = findStatic(magicNumbers,
                method -> method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == Material.class
                        && method.getReturnType() == blockClass,
                "CraftMagicNumbers.getBlock(Material)");
        Method magicGetMaterial = findStatic(magicNumbers,
                method -> method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == blockClass
                        && method.getReturnType() == Material.class,
                "CraftMagicNumbers.getMaterial(Block)");

        int size = resolveRegistrySize(blockClass, stateById);
        int tableSize = Math.max(0, size);
        Material[] matTable = new Material[tableSize];
        byte[] flags = new byte[tableSize];

        BlockStateRegistry reg = new BlockStateRegistry(
                blockClass, blockStateClass, stateById, getId,
                stateGetBlock, magicGetBlock, magicGetMaterial,
                size, false, matTable, flags);
        reg.prewarmTables();
        return reg;
    }

    private void prewarmTables() {
        for (int id = 0; id < materialTable.length; id++) {
            Material mat = resolveUncachedMaterial(id);
            if (mat != null) {
                materialTable[id] = mat;
                flagTable[id] = (byte) computeFlags(mat);
                materialCache.putIfAbsent(id, mat);
            } else {
                flagTable[id] = FLAG_TRANSPARENT;
            }
        }
        // Prewarm common default material IDs as well.
        for (Material mat : Material.values()) {
            if (mat.isBlock()) {
                idOf(mat);
            }
        }
    }

    private Material resolveUncachedMaterial(int id) {
        try {
            Object state = stateByIdMethod.invoke(null, id);
            if (state == null) {
                return null;
            }
            Object block = stateGetBlockMethod.invoke(state);
            return (Material) magicNumbersGetMaterialMethod.invoke(null, block);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return null;
        }
    }

    /**
     * Computes preclassified property bitflags for a {@link Material}.
     */
    public static int computeFlags(Material material) {
        if (material == null) {
            return FLAG_TRANSPARENT;
        }
        int flags = 0;
        if (isTransparentMaterial(material)) {
            flags |= FLAG_TRANSPARENT;
        }
        switch (material) {
            case STONE, ANDESITE, DIORITE, GRANITE -> flags |= FLAG_OVERWORLD_STONE;
            case DEEPSLATE -> flags |= FLAG_DEEPSLATE_HOST;
            case TUFF -> flags |= FLAG_TUFF_HOST;
            case NETHERRACK, BASALT, BLACKSTONE -> flags |= FLAG_NETHER_HOST;
            case END_STONE -> flags |= FLAG_END_HOST;
            default -> {
                // Keep transparent/non-host bit only.
            }
        }
        return flags;
    }

    /**
     * Checks accurately whether {@code material} does not form a solid full cube
     * and therefore exposes adjacent ores in {@code GRADUALLY}/{@code FULL_VEIN} mode.
     *
     * <p>Excludes air, liquids, glass/tinted glass, stairs, slabs, sculk veins,
     * glow lichen, copper grates, leaves, spawners, chests, slime blocks, barriers,
     * and mangrove roots.</p>
     */
    public static boolean isTransparentMaterial(Material material) {
        if (material == null) {
            return true;
        }
        if (material == Material.AIR || material == Material.CAVE_AIR
                || material == Material.VOID_AIR || material == Material.WATER
                || material == Material.LAVA) {
            return true;
        }
        if (!material.isOccluding()) {
            return true;
        }
        String name = material.name();
        return "SPAWNER".equals(name)
                || "TRIAL_SPAWNER".equals(name)
                || "MANGROVE_ROOTS".equals(name)
                || "SLIME_BLOCK".equals(name)
                || "BARRIER".equals(name)
                || "FROSTED_ICE".equals(name)
                || "POWDER_SNOW".equals(name)
                || name.endsWith("_GRATE");
    }

    /**
     * Returns whether a global block state ID exposes adjacent blocks in O(1)
     * with zero heap allocations.
     */
    public boolean isTransparentId(int id) {
        if (id < 0) {
            return true;
        }
        byte[] table = this.flagTable;
        if (id < table.length) {
            return (table[id] & FLAG_TRANSPARENT) != 0;
        }
        return isTransparentMaterial(materialOf(id));
    }

    /**
     * Returns precomputed property bitflags for a global block state ID in O(1).
     */
    public int flagsOfId(int id) {
        if (id < 0) {
            return FLAG_TRANSPARENT;
        }
        byte[] table = this.flagTable;
        if (id < table.length) {
            return table[id] & 0xFF;
        }
        return computeFlags(materialOf(id));
    }

    /**
     * Returns whether the block state ID can act as a natural host rock for
     * fake decoy ores.
     */
    public boolean isHostId(int id) {
        return (flagsOfId(id) & ANY_HOST_MASK) != 0;
    }

    /**
     * Builds a compact bitset covering <b>every block state ID</b> belonging to
     * any material in {@code hiddenMaterials} (including non-default states like
     * {@code redstone_ore[lit=true]}, rotated chests, barrels, or shulkers).
     */
    public long[] buildHiddenStateMask(Set<Material> hiddenMaterials) {
        if (hiddenMaterials == null || hiddenMaterials.isEmpty()) {
            return new long[0];
        }
        int len = Math.max(materialTable.length, registrySize);
        if (len <= 0) {
            return new long[0];
        }
        long[] mask = new long[(len + 63) >>> 6];
        for (int id = 0; id < materialTable.length; id++) {
            Material mat = materialTable[id];
            if (mat != null && hiddenMaterials.contains(mat)) {
                mask[id >>> 6] |= (1L << (id & 63));
            }
        }
        for (Material mat : hiddenMaterials) {
            int defaultId = idOf(mat);
            if (defaultId >= 0 && (defaultId >>> 6) < mask.length) {
                mask[defaultId >>> 6] |= (1L << (defaultId & 63));
            }
        }
        return mask;
    }

    public static boolean matchesMask(long[] mask, int id) {
        if (mask == null || id < 0) {
            return false;
        }
        int word = id >>> 6;
        return word < mask.length && (mask[word] & (1L << (id & 63))) != 0L;
    }

    private static boolean isStateType(Class<?> candidate, Class<?> blockStateClass) {
        return candidate == blockStateClass || blockStateClass.isAssignableFrom(candidate);
    }

    private static Method findStatic(Class<?> owner,
                                     java.util.function.Predicate<Method> predicate,
                                     String description) {
        Method fallback = null;
        for (Method method : owner.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (!predicate.test(method)) {
                continue;
            }
            if (fallback == null) {
                fallback = method;
            }
        }
        if (fallback == null) {
            throw new IllegalStateException("Unable to locate the method " + description
                    + " on " + owner.getName());
        }
        fallback.setAccessible(true);
        return fallback;
    }

    private static Method findInstance(Class<?> owner,
                                       java.util.function.Predicate<Method> predicate,
                                       String description) {
        Method fallback = null;
        for (Method method : owner.getMethods()) {
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (!predicate.test(method)) {
                continue;
            }
            if (fallback == null) {
                fallback = method;
            }
        }
        if (fallback == null) {
            throw new IllegalStateException("Unable to locate the method " + description
                    + " on " + owner.getName());
        }
        fallback.setAccessible(true);
        return fallback;
    }

    /**
     * Resolves the size of the global block state registry across both
     * Mojang-mapped Paper and obfuscated Spigot servers.
     */
    private static int resolveRegistrySize(Class<?> blockClass, Method stateById) {
        for (Field field : blockClass.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            Class<?> type = field.getType();
            boolean hasGetId = false;
            for (Method method : type.getMethods()) {
                if (method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == Object.class
                        && method.getReturnType() == int.class) {
                    hasGetId = true;
                    break;
                }
            }
            if (!hasGetId) {
                continue;
            }
            try {
                field.setAccessible(true);
                Object mapper = field.get(null);
                if (mapper == null) {
                    continue;
                }
                // Try direct size() method (Mojang-mapped Paper 1.20.5+).
                try {
                    Method sizeMethod = type.getMethod("size");
                    if (sizeMethod.getReturnType() == int.class) {
                        sizeMethod.setAccessible(true);
                        int size = (Integer) sizeMethod.invoke(mapper);
                        if (size > 0) {
                            return size;
                        }
                    }
                } catch (NoSuchMethodException ignored) {
                    // Obfuscated Spigot: inspect backing List field on IdMapper.
                }
                for (Field mapperField : type.getDeclaredFields()) {
                    if (List.class.isAssignableFrom(mapperField.getType())) {
                        mapperField.setAccessible(true);
                        Object list = mapperField.get(mapper);
                        if (list instanceof List<?> && !((List<?>) list).isEmpty()) {
                            return ((List<?>) list).size();
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try next field.
            }
        }

        // Last-resort binary search over Block.stateById(int) when obfuscated.
        return probeRegistrySize(stateById);
    }

    private static boolean hasState(Method stateById, int id) {
        try {
            return stateById.invoke(null, id) != null;
        } catch (InvocationTargetException | IllegalAccessException | RuntimeException exception) {
            return false;
        }
    }

    private static int probeRegistrySize(Method stateById) {
        if (!hasState(stateById, 0)) {
            return 0;
        }
        int low = 1;
        int high = 1;
        while (high < (1 << 20)) {
            if (!hasState(stateById, high)) {
                break;
            }
            low = high;
            high <<= 1;
        }
        while (low + 1 < high) {
            int mid = (low + high) >>> 1;
            if (hasState(stateById, mid)) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return low + 1;
    }

    /**
     * Returns the global block state id of the default state of a material.
     *
     * @param material the material to look up
     * @return the protocol id, or {@code -1} when the material is unknown
     */
    public int idOf(Material material) {
        if (material == null) {
            return -1;
        }
        Integer cached = idCache.get(material);
        if (cached != null) {
            return cached;
        }
        if (inMemoryOnly) {
            return -1;
        }
        int id;
        try {
            Object state = WrappedBlockData.createData(material).getHandle();
            id = (Integer) getIdMethod.invoke(null, state);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return -1;
        }
        idCache.put(material, id);
        return id;
    }

    /**
     * Returns the material that belongs to a global block state id.
     *
     * @param id the protocol id
     * @return the material, or {@code null} when the id is unknown
     */
    public Material materialOf(int id) {
        if (id < 0) {
            return null;
        }
        Material[] table = this.materialTable;
        if (id < table.length) {
            Material entry = table[id];
            if (entry != null) {
                return entry;
            }
        }
        Material cached = materialCache.get(id);
        if (cached != null) {
            return cached;
        }
        if (inMemoryOnly) {
            return null;
        }
        Material material = resolveUncachedMaterial(id);
        if (material != null) {
            materialCache.put(id, material);
        }
        return material;
    }

    public int registrySize() {
        return registrySize;
    }

    /**
     * Returns the amount of bits that are required to address a single entry
     * of the global registry (minimum 15 for modern MC when size is unresolved).
     */
    public int globalBits() {
        if (registrySize <= 0) {
            return 15;
        }
        return ceilLog2(registrySize);
    }

    public static int ceilLog2(int value) {
        if (value <= 1) {
            return 1;
        }
        return 32 - Integer.numberOfLeadingZeros(value - 1);
    }

    public Class<?> blockStateClass() {
        return blockStateClass;
    }

    public Class<?> blockClass() {
        return blockClass;
    }
}

package dev.ehtid.thaumcraft.world;

import dev.ehtid.thaumcraft.port.core.LegacyCrystalWorldGenLogic;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Modern-key equivalent of BETA26 BiomeHandler.dimensionBlacklist.
 *
 * The source used numeric dimension IDs; integrations on 1.21.1 register the
 * corresponding ResourceKey<Level>. Ore and crystal generation is suppressed
 * only for blacklist levels 0 and 2, matching ThaumcraftWorldGenerator.generateAll.
 */
public final class LegacyDimensionBlacklist {
    private static final Map<ResourceKey<Level>, Integer> DIMENSIONS = new ConcurrentHashMap<>();

    private LegacyDimensionBlacklist() {}

    /** Registers the BETA26 dimension-blacklist value for a modern dimension key. */
    public static void addDimensionBlacklist(ResourceKey<Level> dimension, int level) {
        DIMENSIONS.put(Objects.requireNonNull(dimension, "dimension"), level);
    }

    /** Returns -1 when the dimension has no blacklist entry, as in BETA26. */
    public static int getDimensionBlacklist(ResourceKey<Level> dimension) {
        return dimension == null ? -1 : DIMENSIONS.getOrDefault(dimension, -1);
    }

    /** Removes a registration; primarily useful for scoped integrations and tests. */
    static void removeDimensionBlacklist(ResourceKey<Level> dimension) {
        if (dimension != null) DIMENSIONS.remove(dimension);
    }

    /** BETA26 generateAll calls generateOres unless the value is 0 or 2. */
    static boolean shouldSkipOreGeneration(ResourceKey<Level> dimension) {
        return LegacyCrystalWorldGenLogic.shouldSkipOreGeneration(getDimensionBlacklist(dimension));
    }
}

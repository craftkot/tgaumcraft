package dev.ehtid.thaumcraft.world;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ResourceLocation-keyed equivalent of BETA26 BiomeHandler.biomeBlacklist.
 *
 * BETA26 stores an integer value per biome and treats every value other than
 * -1 as blacklisted by AuraHandler.generateAura. The value is retained for
 * compatibility with callers; aura population checks presence, not the value.
 */
public final class LegacyBiomeBlacklist {
    private static final Map<ResourceLocation, Integer> BIOMES = new ConcurrentHashMap<>();

    private LegacyBiomeBlacklist() {}

    /** Registers the BETA26 biome-blacklist value for a modern biome key. */
    public static void addBiomeBlacklist(ResourceLocation biome, int level) {
        BIOMES.put(Objects.requireNonNull(biome, "biome"), level);
    }

    /** Returns -1 when the biome has no blacklist entry, as in BETA26. */
    public static int getBiomeBlacklist(ResourceLocation biome) {
        return biome == null ? -1 : BIOMES.getOrDefault(biome, -1);
    }

    /**
     * Checks only an already-loaded center chunk. This is safe to call from
     * the deferred population queue before its four cardinal samples load.
     */
    static boolean isBlacklisted(ServerLevel level, BlockPos sample) {
        if (level.getChunkSource().getChunkNow(sample.getX() >> 4, sample.getZ() >> 4) == null) {
            return false;
        }
        return level.getBiome(sample).unwrapKey()
                .map(key -> getBiomeBlacklist(key.location()) != -1)
                .orElse(false);
    }
}

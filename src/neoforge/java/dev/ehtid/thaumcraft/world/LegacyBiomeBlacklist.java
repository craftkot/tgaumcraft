package dev.ehtid.thaumcraft.world;

import dev.ehtid.thaumcraft.port.core.AuraGenerationLogic;
import dev.ehtid.thaumcraft.port.core.LegacyCrystalWorldGenLogic;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ResourceLocation-keyed equivalent of BETA26 BiomeHandler.biomeBlacklist.
 *
 * BETA26 stores an integer value per biome. AuraHandler.generateAura treats
 * every value other than -1 as blacklisted; ThaumcraftWorldGenerator.generateOres
 * suppresses ore/crystal generation only for values 0 and 2.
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

    /** Removes a registration; primarily useful for scoped integrations and tests. */
    static void removeBiomeBlacklist(ResourceLocation biome) {
        if (biome != null) BIOMES.remove(biome);
    }

    /**
     * Checks only an already-loaded center chunk. This is safe to call from
     * the deferred population queue before its four cardinal samples load.
     */
    static boolean isBlacklisted(ServerLevel level, BlockPos sample) {
        return blacklistValue(level, sample) != -1;
    }

    /**
     * BETA26 generateOres samples the chunk-center biome at y=50 and returns
     * for blacklist levels 0 or 2. The center must already be loaded: this
     * adapter never requests a chunk while deciding whether to discard work.
     */
    static boolean shouldSkipOreGeneration(ServerLevel level, ChunkPos chunkPos) {
        BlockPos sample = new BlockPos(
                chunkPos.getMinBlockX() + 8,
                AuraGenerationLogic.SOURCE_BIOME_SAMPLE_Y,
                chunkPos.getMinBlockZ() + 8);
        return LegacyCrystalWorldGenLogic.shouldSkipOreGeneration(blacklistValue(level, sample));
    }

    private static int blacklistValue(ServerLevel level, BlockPos sample) {
        if (level.getChunkSource().getChunkNow(sample.getX() >> 4, sample.getZ() >> 4) == null) {
            return -1;
        }
        return level.getBiome(sample).unwrapKey()
                .map(key -> getBiomeBlacklist(key.location()))
                .orElse(-1);
    }
}

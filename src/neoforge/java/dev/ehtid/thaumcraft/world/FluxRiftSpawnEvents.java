package dev.ehtid.thaumcraft.world;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.entity.FluxRiftEntity;
import dev.ehtid.thaumcraft.port.core.LegacyFluxRiftSpawnCadence;
import dev.ehtid.thaumcraft.registry.FluxRiftRegistration;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Consumes BETA26 aura rift triggers after the level tick.
 *
 * Aura processing runs from ServerTickEvent.Post; LevelTickEvent.Post on the
 * following tick consumes its transient trigger. No shared tick dispatcher or
 * common registry is modified by this subscriber.
 */
@EventBusSubscriber(modid = ThaumcraftPort.MOD_ID)
public final class FluxRiftSpawnEvents {
    private static final Map<ResourceKey<Level>, LegacyFluxRiftSpawnCadence> DIMENSION_CADENCE =
            new HashMap<>();

    private FluxRiftSpawnEvents() {}

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        onLevelTick(event, DIMENSION_CADENCE, null);
    }

    /**
     * Shared BETA26 level-tick consumer. The package-private overload lets the
     * native GameTest supply isolated cadence/aura state while exercising the
     * exact production decision and spawn path without mutating global state.
     *
     * @return the spawned Rift when this due tick consumes a successful trigger; otherwise null
     */
    static FluxRiftEntity onLevelTick(
            LevelTickEvent.Post event,
            Map<ResourceKey<Level>, LegacyFluxRiftSpawnCadence> cadenceByDimension,
            ThaumcraftAuraSavedData auraOverride
    ) {
        if (!(event.getLevel() instanceof ServerLevel level)) return null;

        // BETA26 ServerEvents.tick increments a counter per dimension and only
        // consumes AuraHandler.riftTrigger when that counter is divisible by 20.
        // Advance even before aura data exists so each dimension keeps its own
        // source-era cadence from the first level tick.
        LegacyFluxRiftSpawnCadence cadence = cadenceByDimension.computeIfAbsent(
                level.dimension(), ignored -> new LegacyFluxRiftSpawnCadence());
        if (!cadence.advanceAndShouldConsume()) return null;

        ThaumcraftAuraSavedData aura = auraOverride != null
                ? auraOverride
                : ThaumcraftAuraSavedData.getIfPresent(level);
        return aura == null ? null : consumePendingTriggerEntity(level, aura);
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        DIMENSION_CADENCE.clear();
    }

    /** Returns true only when a pending trigger produced and paid for a Rift. */
    public static boolean consumePendingTrigger(ServerLevel level, ThaumcraftAuraSavedData aura) {
        return consumePendingTriggerEntity(level, aura) != null;
    }

    /** Returns the actual spawned instance for server-side acceptance diagnostics. */
    static FluxRiftEntity consumePendingTriggerEntity(ServerLevel level, ThaumcraftAuraSavedData aura) {
        BlockPos trigger = aura.takePendingRiftTrigger();
        return trigger == null ? null : trySpawnRiftEntity(level, aura, trigger);
    }

    /** Package-visible boolean facade retained for the nearby-rift regression. */
    static boolean trySpawnRift(ServerLevel level, ThaumcraftAuraSavedData aura, BlockPos trigger) {
        return trySpawnRiftEntity(level, aura, trigger) != null;
    }

    /** Package-visible for the native GameTest; this is the production spawn transaction. */
    static FluxRiftEntity trySpawnRiftEntity(ServerLevel level, ThaumcraftAuraSavedData aura, BlockPos trigger) {
        return trySpawnRiftEntity(level, aura, trigger, level.getRandom());
    }

    /** Deterministic RNG seam for native GameTests; production delegates the level RNG above. */
    static FluxRiftEntity trySpawnRiftEntity(
            ServerLevel level, ThaumcraftAuraSavedData aura, BlockPos trigger, RandomSource random) {
        int triggerChunkX = trigger.getX() >> 4;
        int triggerChunkZ = trigger.getZ() >> 4;
        // Never force-load a trigger chunk after its transient request has aged.
        if (level.getChunkSource().getChunkNow(triggerChunkX, triggerChunkZ) == null) return null;

        int x = trigger.getX() + random.nextInt(16);
        int z = trigger.getZ() + random.nextInt(16);
        BlockPos spawnPos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, new BlockPos(x, 0, z));

        if (!level.dimensionType().hasSkyLight()) {
            spawnPos = new BlockPos(x, 10, z);
            while (!level.isEmptyBlock(spawnPos)) {
                int nextY = spawnPos.getY() + random.nextInt(5) + 1;
                if (nextY > level.getMaxBuildHeight() - 5) return null;
                spawnPos = new BlockPos(x, nextY, z);
            }
        }

        if (spawnPos.getY() >= level.getMaxBuildHeight() - 4) return null;
        if (hasNearbyRift(level, spawnPos)) return null;

        // BETA26 constructs and positions the candidate before reading Flux.
        // Its seed and yaw draws are therefore consumed even when size <= 5.
        FluxRiftEntity rift = new FluxRiftEntity(FluxRiftRegistration.get(), level);
        rift.setRiftSeed(random.nextInt());
        rift.moveTo(
                spawnPos.getX() + 0.5D,
                spawnPos.getY() + 0.5D,
                spawnPos.getZ() + 0.5D,
                random.nextInt(360),
                0.0F
        );

        float flux = aura.getFlux(spawnPos);
        double size = Math.sqrt(flux * 3.0F);
        if (!(size > 5.0D)) return null;

        float cost = (float) size;
        if (aura.drainFlux(spawnPos, cost, true) < cost) return null;
        // BETA26 only debits Flux after the entity has been accepted by the world.
        if (!level.addFreshEntity(rift)) return null;

        rift.setRiftSize((int) size);
        float drained = aura.drainFlux(spawnPos, cost, false);
        if (Float.compare(drained, cost) != 0) {
            // EntityJoinLevelEvent handlers can run during addFreshEntity. Roll
            // back both sides if one of them changed the aura before the debit.
            if (drained > 0.0F) aura.polluteFlux(spawnPos, drained);
            rift.discard();
            return null;
        }

        // The BETA26 f_toomuchflux research reward is intentionally deferred
        // until the M07 research API is integrated; do not fake an unlock here.
        return rift;
    }

    /**
     * BETA26 EntityUtils.getEntitiesInRange(World, BlockPos, ..., 32) grows
     * an AABB around the block center. AABB(BlockPos).inflate(32) is half a
     * block wider on every face and can suppress a valid Rift spawn.
     */
    static AABB nearbyRiftBounds(BlockPos pos) {
        double x = pos.getX() + 0.5D;
        double y = pos.getY() + 0.5D;
        double z = pos.getZ() + 0.5D;
        return new AABB(
                x - 32.0D, y - 32.0D, z - 32.0D,
                x + 32.0D, y + 32.0D, z + 32.0D
        );
    }

    static boolean hasNearbyRift(ServerLevel level, BlockPos pos) {
        return !level.getEntitiesOfClass(FluxRiftEntity.class, nearbyRiftBounds(pos)).isEmpty();
    }
}

package dev.ehtid.thaumcraft.entity;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import net.minecraft.util.RandomSource;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Native regression for the two distinct random streams used by BETA26 Rift event 0. */
@GameTestHolder(ThaumcraftPort.MOD_ID)
public final class FluxRiftWispEventGameTests {
    private FluxRiftWispEventGameTests() {}

    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 5
    )
    public static void rollsFluxAspectFromWorldRandom(GameTestHelper helper) {
        long entitySeed = -1L;
        int entityRoll = -1;
        for (long seed = 0; seed < 10_000L; seed++) {
            RandomSource probe = RandomSource.create(seed);
            probe.nextGaussian();
            probe.nextGaussian();
            probe.nextGaussian();
            int roll = probe.nextInt(5);
            if (roll != 0) {
                entitySeed = seed;
                entityRoll = roll;
                break;
            }
        }

        long worldSeed = -1L;
        for (long seed = 0; seed < 10_000L; seed++) {
            if (RandomSource.create(seed).nextInt(5) == 0) {
                worldSeed = seed;
                break;
            }
        }
        if (entitySeed < 0L || worldSeed < 0L) {
            throw new AssertionError("Unable to find deterministic seeds separating BETA26 Rift/WORLD RNG rolls");
        }

        RandomSource entityRandom = RandomSource.create(entitySeed);
        RandomSource worldRandom = RandomSource.create(worldSeed);
        RandomSource expectedEntity = RandomSource.create(entitySeed);
        double expectedX = 10.25D + expectedEntity.nextGaussian() * 5.0D;
        double expectedY = 20.5D + expectedEntity.nextGaussian() * 5.0D;
        double expectedZ = -4.75D + expectedEntity.nextGaussian() * 5.0D;
        int expectedEntityNext = expectedEntity.nextInt(5);

        RandomSource expectedWorld = RandomSource.create(worldSeed);
        boolean expectedFluxType = expectedWorld.nextInt(5) == 0;
        int expectedWorldNext = expectedWorld.nextInt();

        FluxRiftEntity.WispSpawnRoll actual = FluxRiftEntity.rollWispSpawn(
                10.25D, 20.5D, -4.75D, entityRandom, worldRandom);
        if (!expectedFluxType
                || expectedEntityNext != entityRoll
                || entityRoll == 0
                || Double.compare(actual.x(), expectedX) != 0
                || Double.compare(actual.y(), expectedY) != 0
                || Double.compare(actual.z(), expectedZ) != 0
                || !actual.fluxType()
                || entityRandom.nextInt(5) != expectedEntityNext
                || worldRandom.nextInt() != expectedWorldNext) {
            throw new AssertionError("BETA26 Rift Wisp event must use entity RNG only for Gaussian offsets and world RNG for Flux 1-in-5 roll");
        }

        System.out.println("TC_GAMETEST_FLUX_RIFT_WISP_WORLD_RANDOM=PASS entity_gaussians=3 entity_roll="
                + entityRoll + " world_roll=0 forced_vitium=YES");
        helper.succeed();
    }
}

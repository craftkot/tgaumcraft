package dev.ehtid.thaumcraft.entity;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.port.core.LegacyFluxRiftSpawnCadence;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Native NeoForge regression for the BETA26 per-dimension rift-trigger cadence. */
@GameTestHolder(ThaumcraftPort.MOD_ID)
public final class FluxRiftSpawnCadenceGameTests {
    private FluxRiftSpawnCadenceGameTests() {}

    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 5
    )
    public static void consumesOnlyAtBETA26TwentyTickBoundaries(GameTestHelper helper) {
        LegacyFluxRiftSpawnCadence firstDimension = new LegacyFluxRiftSpawnCadence();
        for (int tick = 0; tick <= 60; tick++) {
            boolean expected = tick % LegacyFluxRiftSpawnCadence.INTERVAL_TICKS == 0;
            boolean actual = firstDimension.advanceAndShouldConsume();
            if (actual != expected) {
                throw new AssertionError("BETA26 rift trigger cadence mismatch at level tick "
                        + tick + ": expected=" + expected + " actual=" + actual);
            }
        }

        // Every dimension starts its own source-era counter at zero.
        LegacyFluxRiftSpawnCadence secondDimension = new LegacyFluxRiftSpawnCadence();
        if (!secondDimension.advanceAndShouldConsume()
                || firstDimension.advanceAndShouldConsume()) {
            throw new AssertionError("Rift trigger cadence must be independent per dimension");
        }

        System.out.println("TC_GAMETEST_FLUX_RIFT_TRIGGER_CADENCE=PASS "
                + "interval=20 ticks=0,20,40,60 independent_dimensions=YES");
        helper.succeed();
    }
}

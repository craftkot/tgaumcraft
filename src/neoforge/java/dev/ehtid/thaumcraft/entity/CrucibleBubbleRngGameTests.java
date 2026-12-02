package dev.ehtid.thaumcraft.entity;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.port.core.visual.LegacyCrucibleBubbleRules;
import net.minecraft.util.RandomSource;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Native regression for the otherwise-unused BETA26 crucible delay RNG draw. */
@GameTestHolder(ThaumcraftPort.MOD_ID)
public final class CrucibleBubbleRngGameTests {
    private CrucibleBubbleRngGameTests() {}

    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 5
    )
    public static void preservesLegacyDelayDraw(GameTestHelper helper) {
        long seed = -1L;
        for (long candidate = 0; candidate < 10_000L; candidate++) {
            if (RandomSource.create(candidate).nextInt(6) == 0) {
                seed = candidate;
                break;
            }
        }
        if (seed < 0L) {
            throw new AssertionError("Unable to find a deterministic BETA26 1-in-6 bubble seed");
        }

        RandomSource original = RandomSource.create(seed);
        RandomSource port = RandomSource.create(seed);

        int originalChance = original.nextInt(6);
        int portChance = port.nextInt(6);
        if (originalChance != 0 || portChance != 0
                || !LegacyCrucibleBubbleRules.shouldSpawn(portChance, 3)) {
            throw new AssertionError("BETA26 bubble branch was not selected");
        }

        int originalAspect = original.nextInt(3);
        int portAspect = port.nextInt(3);
        int originalXCell = original.nextInt(22);
        int portXCell = port.nextInt(22);
        int originalZCell = original.nextInt(22);
        int portZCell = port.nextInt(22);

        int originalDelay = original.nextInt(10);
        int portDelay = LegacyCrucibleBubbleRules.consumeLegacyDelayRoll(port::nextInt);
        int originalLifetime = original.nextInt(10);
        int portLifetime = port.nextInt(10);
        float originalScale = original.nextFloat();
        float portScale = port.nextFloat();

        int[] requestedBound = {-1};
        LegacyCrucibleBubbleRules.consumeLegacyDelayRoll(bound -> {
            requestedBound[0] = bound;
            return 0;
        });

        if (originalAspect != portAspect
                || originalXCell != portXCell
                || originalZCell != portZCell
                || originalDelay != portDelay
                || originalLifetime != portLifetime
                || Float.compare(originalScale, portScale) != 0
                || requestedBound[0] != 10) {
            throw new AssertionError("Crucible bubble RNG stream diverged after the legacy delay draw"
                    + " seed=" + seed
                    + " aspect=" + originalAspect + "/" + portAspect
                    + " x=" + originalXCell + "/" + portXCell
                    + " z=" + originalZCell + "/" + portZCell
                    + " delay=" + originalDelay + "/" + portDelay
                    + " lifetime=" + originalLifetime + "/" + portLifetime
                    + " scale=" + originalScale + "/" + portScale
                    + " bound=" + requestedBound[0]);
        }

        System.out.println("TC_GAMETEST_CRUCIBLE_BUBBLE_DELAY_RNG=PASS seed=" + seed
                + " delay=nextInt(10) lifetime=aligned scale=aligned");
        helper.succeed();
    }
}

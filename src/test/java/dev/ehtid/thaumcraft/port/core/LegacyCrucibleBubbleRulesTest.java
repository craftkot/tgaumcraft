package dev.ehtid.thaumcraft.port.core;

import dev.ehtid.thaumcraft.port.core.visual.LegacyCrucibleBubbleRules;

import java.util.Random;

/** Standalone Java 21 regression for BETA26 FXDispatcher.crucibleBubble. */
public final class LegacyCrucibleBubbleRulesTest {
    private static int assertions;

    private static void expect(boolean actual, boolean expected, String scenario) {
        assertions++;
        if (actual != expected)
            throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
    }

    private static void expect(int actual, int expected, String scenario) {
        assertions++;
        if (actual != expected)
            throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
    }

    private static void close(double actual, double expected, double epsilon, String scenario) {
        assertions++;
        if (!Double.isFinite(actual) || Math.abs(actual - expected) > epsilon)
            throw new AssertionError(scenario + ": expected " + expected + ", got " + actual);
    }

    private static void expectThrows(Runnable action, String scenario) {
        assertions++;
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(scenario + ": expected IllegalArgumentException");
    }

    private static void verifyLegacyRandomStream() {
        long seed = 0x544341554D424C45L;
        Random original = new Random(seed);
        Random port = new Random(seed);

        // BETA26 TileCrucible.drawEffects consumes the chance, aspect,
        // x-cell and z-cell rolls before assigning its unused delay.
        int[] precedingBounds = {6, 3, 22, 22};
        for (int i = 0; i < precedingBounds.length; i++) {
            int expected = original.nextInt(precedingBounds[i]);
            int actual = port.nextInt(precedingBounds[i]);
            expect(actual, expected, "pre-delay RNG draw " + i);
        }

        int expectedDelay = original.nextInt(10);
        int actualDelay = LegacyCrucibleBubbleRules.consumeLegacyDelayRoll(port::nextInt);
        expect(actualDelay, expectedDelay, "unused BETA26 delay value");
        expect(port.nextInt(10), original.nextInt(10),
                "FXDispatcher bubble lifetime draw remains aligned");
        close(port.nextFloat(), original.nextFloat(), 0.0D,
                "FXDispatcher bubble scale draw remains aligned");

        int[] seenBound = {-1};
        LegacyCrucibleBubbleRules.consumeLegacyDelayRoll(bound -> {
            seenBound[0] = bound;
            return 0;
        });
        expect(seenBound[0], 10, "legacy delay requests nextInt(10)");
        expectThrows(() -> LegacyCrucibleBubbleRules.consumeLegacyDelayRoll(bound -> -1),
                "negative legacy delay roll");
        expectThrows(() -> LegacyCrucibleBubbleRules.consumeLegacyDelayRoll(bound -> bound),
                "legacy delay roll upper bound");
    }

    public static void main(String[] args) {
        verifyLegacyRandomStream();
        for (int roll = 0; roll < 6; roll++) {
            expect(LegacyCrucibleBubbleRules.shouldSpawn(roll, 1), roll == 0,
                    "one-in-six aspect bubble roll " + roll);
            expect(LegacyCrucibleBubbleRules.shouldSpawn(roll, 0), false,
                    "empty aspect list never bubbles " + roll);
        }
        expect(LegacyCrucibleBubbleRules.lifetime(0), 15, "minimum BETA26 bubble lifetime");
        expect(LegacyCrucibleBubbleRules.lifetime(4), 19, "middle BETA26 bubble lifetime");
        expect(LegacyCrucibleBubbleRules.lifetime(9), 24, "maximum BETA26 bubble lifetime");
        expect(Double.doubleToRawLongBits(LegacyCrucibleBubbleRules.DEFAULT_SLOW_DOWN)
                        == 0x3fef5c2900000000L,
                true, "exact BETA26 FXGeneric default slowdown IEEE-754 bits");
        close(LegacyCrucibleBubbleRules.scale(0.0F), 0.3D, 0.000001D, "minimum bubble scale");
        close(LegacyCrucibleBubbleRules.scale(0.999999F), 0.5999997D,
                0.000001D, "maximum bubble scale");

        expect(LegacyCrucibleBubbleRules.frame(0, 15), 64, "initial atlas cell");
        expect(LegacyCrucibleBubbleRules.frame(12, 15), 64, "base frame before final frames");
        expect(LegacyCrucibleBubbleRules.frame(13, 15), 66, "first repeated final frame");
        expect(LegacyCrucibleBubbleRules.frame(14, 15), 66, "second repeated final frame");
        expect(LegacyCrucibleBubbleRules.frame(15, 15), 65, "last final-frame index");
        expect(LegacyCrucibleBubbleRules.frame(16, 15), 65, "final-frame lower clamp");

        expectThrows(() -> LegacyCrucibleBubbleRules.shouldSpawn(6, 1), "roll upper bound");
        expectThrows(() -> LegacyCrucibleBubbleRules.shouldSpawn(0, -1), "negative aspect count");
        expectThrows(() -> LegacyCrucibleBubbleRules.lifetime(10), "lifetime random upper bound");
        expectThrows(() -> LegacyCrucibleBubbleRules.scale(-0.1F), "negative scale random");
        expectThrows(() -> LegacyCrucibleBubbleRules.frame(-1, 15), "negative particle age");
        System.out.println("BETA26 Crucible FXDispatcher.crucibleBubble: OK (" + assertions + " assertions)");
    }
}

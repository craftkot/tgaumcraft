package dev.ehtid.thaumcraft.port.core;

/**
 * BETA26 ServerEvents.tick consumes a pending AuraHandler.riftTrigger once
 * every 20 ticks per dimension. The source counter starts at zero and is
 * advanced after the modulo check.
 */
public final class LegacyFluxRiftSpawnCadence {
    public static final int INTERVAL_TICKS = 20;

    private long levelTicks;

    /**
     * Advances one level tick and reports whether the source-era rift trigger
     * consumer should run on this tick (0, 20, 40, ...).
     */
    public boolean advanceAndShouldConsume() {
        boolean due = Math.floorMod(levelTicks, (long) INTERVAL_TICKS) == 0L;
        levelTicks++;
        return due;
    }
}

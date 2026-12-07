package dev.ehtid.thaumcraft.gametest;

import dev.ehtid.thaumcraft.blockentity.EssentiaJarBlockEntity;
import dev.ehtid.thaumcraft.blockentity.EssentiaTubeBlockEntity;
import dev.ehtid.thaumcraft.port.core.LegacyEssentiaJarLogic;
import dev.ehtid.thaumcraft.port.core.LegacyEssentiaMirrorLogic;
import dev.ehtid.thaumcraft.registry.ThaumcraftBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.gametest.GameTestHolder;

/** Native server tests: real placed BlockEntities, not a pure-core proxy. */
@GameTestHolder("thaumcraft")
public final class AlchemyRegistrationGameTests {
    private AlchemyRegistrationGameTests() {}
    private record Fixture(ServerLevel level, BlockPos jarPos, BlockPos tubePos,
                           EssentiaJarBlockEntity jar, EssentiaTubeBlockEntity tube) {}

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static Fixture fixture(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos jarPos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos tubePos = jarPos.above();
        level.setBlockAndUpdate(jarPos, ThaumcraftBlocks.JAR_NORMAL.get().defaultBlockState());
        level.setBlockAndUpdate(tubePos, ThaumcraftBlocks.TUBE.get().defaultBlockState());
        require(level.getBlockEntity(jarPos) instanceof EssentiaJarBlockEntity, "Missing live jar");
        require(level.getBlockEntity(tubePos) instanceof EssentiaTubeBlockEntity, "Missing live tube");
        return new Fixture(level, jarPos, tubePos,
                (EssentiaJarBlockEntity) level.getBlockEntity(jarPos),
                (EssentiaTubeBlockEntity) level.getBlockEntity(tubePos));
    }

    // Invoke the exact normal server ticker on placed, registered world BEs.
    // Five calls guarantee one pull cycle without a fixture timing race.
    private static void tickJar(Fixture f, int ticks) {
        for (int i = 0; i < ticks; i++)
            EssentiaJarBlockEntity.serverTick(f.level(), f.jarPos(),
                    f.level().getBlockState(f.jarPos()), f.jar());
    }

    private static void seedTube(Fixture f) {
        require(f.tube().addTransport("aer", 1, Direction.UP) == 1, "Could not seed fixture tube");
    }

    private static void amounts(Fixture f, int jarAmount, int tubeAmount, String phase) {
        require(f.jar().snapshot().amount() == jarAmount, phase + ": wrong jar amount " + f.jar().snapshot().amount());
        require(f.tube().snapshot().amount() == tubeAmount, phase + ": wrong tube amount " + f.tube().snapshot().amount());
        if (tubeAmount != 0) require("aer".equals(f.tube().snapshot().aspect()), phase + ": wrong tube aspect");
    }

    @GameTest(template = "empty", templateNamespace = "thaumcraft")
    public static void mirrorCoreCanary(GameTestHelper helper) {
        var left = new LegacyEssentiaMirrorLogic.Endpoint("minecraft:overworld", 0, 64, 0);
        var right = new LegacyEssentiaMirrorLogic.Endpoint("minecraft:overworld", 10, 64, 0);
        require(LegacyEssentiaMirrorLogic.reciprocal(left, new LegacyEssentiaMirrorLogic.Link(right, true),
                right, new LegacyEssentiaMirrorLogic.Link(left, true), true), "Mirror reciprocal link");
        require(!LegacyEssentiaMirrorLogic.canTransfer(2, true, true, true)
                && LegacyEssentiaMirrorLogic.conservedOneUnit(2, 1, 0, 1)
                && !LegacyEssentiaMirrorLogic.conservedOneUnit(2, 2, 0, 1)
                && !LegacyEssentiaMirrorLogic.conservedOneUnit(1, 0, Integer.MAX_VALUE, Integer.MIN_VALUE)
                && !LegacyEssentiaMirrorLogic.conservedOneUnit(1, 0, 0, -1), "Mirror conservation invariant");
        helper.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "thaumcraft")
    public static void jarLastUnitAndFullRejection(GameTestHelper helper) {
        Fixture f = fixture(helper);
        int capacity = LegacyEssentiaJarLogic.CAPACITY;
        require(f.jar().addFromTransport("aer", capacity - 1, Direction.UP) == capacity - 1,
                "Could not seed near-full jar");
        seedTube(f);
        amounts(f, capacity - 1, 1, "before transfer");
        tickJar(f, 5);
        amounts(f, capacity, 0, "last unit");
        require("aer".equals(f.jar().snapshot().aspect()), "Jar aspect changed");
        seedTube(f);
        tickJar(f, 15);
        amounts(f, capacity, 1, "full jar must not debit tube");
        helper.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "thaumcraft")
    public static void jarRejectsWrongLabelAndBrace(GameTestHelper helper) {
        Fixture f = fixture(helper);
        require(f.jar().applyLabel("ignis", Direction.NORTH), "Could not label jar");
        seedTube(f);
        tickJar(f, 10);
        amounts(f, 0, 1, "wrong aspect filter");
        require(f.jar().removeLabel(Direction.NORTH), "Could not remove label");
        require(f.jar().applyBrace(), "Could not brace jar");
        tickJar(f, 10);
        amounts(f, 0, 1, "braced jar");
        helper.succeed();
    }

    @GameTest(template = "empty", templateNamespace = "thaumcraft")
    public static void jarRejectsMixedAspect(GameTestHelper helper) {
        Fixture f = fixture(helper);
        require(f.jar().addFromTransport("ignis", 1, Direction.UP) == 1, "Could not seed jar");
        seedTube(f);
        tickJar(f, 10);
        amounts(f, 1, 1, "mixed aspect");
        require("ignis".equals(f.jar().snapshot().aspect()), "Existing jar aspect replaced");
        helper.succeed();
    }
}

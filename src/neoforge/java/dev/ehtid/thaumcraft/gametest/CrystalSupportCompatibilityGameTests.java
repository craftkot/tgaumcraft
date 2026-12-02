package dev.ehtid.thaumcraft.gametest;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.block.CrystalClusterBlock;
import dev.ehtid.thaumcraft.registry.ThaumcraftBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(ThaumcraftPort.MOD_ID)
public final class CrystalSupportCompatibilityGameTests {
    private static final int TEST_Y = 80;

    private CrystalSupportCompatibilityGameTests() {}

    /**
     * BETA26 BlockCrystal accepts a Material.ROCK neighbour only on a legacy
     * side-solid face. A bottom slab is solid on DOWN; a top slab is solid on UP.
     * The opposite half-slab faces must remain rejected.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void cobblestoneStairsAndSlabsSupportBETA26Crystals(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        CrystalClusterBlock crystal = ThaumcraftBlocks.CRYSTAL_AER.get();
        BlockPos origin = helper.absolutePos(new BlockPos(4, TEST_Y, 4));

        BlockState bottomStair = Blocks.COBBLESTONE_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.NORTH)
                .setValue(StairBlock.HALF, Half.BOTTOM)
                .setValue(StairBlock.SHAPE, StairsShape.STRAIGHT);
        assertSupport(level, crystal, origin, bottomStair, origin.north(), Direction.SOUTH,
                "bottom cobblestone stair facing side");

        BlockPos bottomSlabPos = origin.east(4);
        BlockState bottomSlab = Blocks.COBBLESTONE_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        assertSupport(level, crystal, bottomSlabPos, bottomSlab,
                bottomSlabPos.below(), Direction.UP, "bottom cobblestone slab underside");

        BlockPos topSlabPos = origin.east(8);
        BlockState topSlab = Blocks.COBBLESTONE_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.TOP);
        assertSupport(level, crystal, topSlabPos, topSlab,
                topSlabPos.above(), Direction.DOWN, "top cobblestone slab upper face");

        BlockPos unsupportedBottomSlabPos = origin.east(12);
        assertUnsupported(level, crystal, unsupportedBottomSlabPos, bottomSlab,
                unsupportedBottomSlabPos.above(), Direction.DOWN,
                "bottom cobblestone slab upper face");

        BlockPos unsupportedTopSlabPos = origin.east(12).above(3);
        assertUnsupported(level, crystal, unsupportedTopSlabPos, topSlab,
                unsupportedTopSlabPos.below(), Direction.UP,
                "top cobblestone slab lower face");

        System.out.println("TC_GAMETEST_CRYSTAL_COBBLESTONE_SUPPORT=PASS stair_facing=YES bottom_slab_bottom=YES top_slab_top=YES invalid_faces=REJECTED");
        helper.succeed();
    }

    private static void assertSupport(
            ServerLevel level,
            CrystalClusterBlock crystal,
            BlockPos supportPos,
            BlockState support,
            BlockPos crystalPos,
            Direction directionToSupport,
            String label
    ) {
        if (!level.setBlock(supportPos, support, 3)) {
            throw new AssertionError("Unable to place " + label);
        }
        if (!CrystalClusterBlock.hasCrystalSupport(level, crystalPos, directionToSupport)) {
            throw new AssertionError("BETA26 Material.ROCK support was rejected: " + label);
        }
        BlockState crystalState = crystal.defaultBlockState();
        if (!crystalState.canSurvive(level, crystalPos)) {
            throw new AssertionError("Crystal canSurvive rejected " + label);
        }
        if (!level.setBlock(crystalPos, crystalState, 3)
                || !level.getBlockState(crystalPos).is(crystal)) {
            throw new AssertionError("Real crystal placement failed on " + label);
        }
    }

    private static void assertUnsupported(
            ServerLevel level,
            CrystalClusterBlock crystal,
            BlockPos supportPos,
            BlockState support,
            BlockPos crystalPos,
            Direction directionToSupport,
            String label
    ) {
        if (!level.setBlock(supportPos, support, 3)) {
            throw new AssertionError("Unable to place " + label);
        }
        if (CrystalClusterBlock.hasCrystalSupport(level, crystalPos, directionToSupport)) {
            throw new AssertionError("BETA26 rejected face was accepted: " + label);
        }
        if (crystal.defaultBlockState().canSurvive(level, crystalPos)) {
            throw new AssertionError("Crystal survived on a non-solid legacy slab face: " + label);
        }
    }
}

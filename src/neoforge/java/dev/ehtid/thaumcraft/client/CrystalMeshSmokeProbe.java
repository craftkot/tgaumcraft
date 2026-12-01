package dev.ehtid.thaumcraft.client;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.block.CrystalClusterBlock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.List;

/**
 * Real-client acceptance probe for the BETA26 fully-supported crystal case.
 *
 * The target block is deliberately enclosed by six solid supports, so a
 * screenshot cannot observe its model. Query the actual registered baked
 * model on the render thread instead and require the production wrapper to
 * return zero shard quads.
 */
@EventBusSubscriber(
        modid = ThaumcraftPort.MOD_ID,
        bus = EventBusSubscriber.Bus.GAME,
        value = Dist.CLIENT
)
public final class CrystalMeshSmokeProbe {
    private static final boolean ENABLED = Boolean.getBoolean("thaumcraft.crystalOutlineDebug");
    private static final BlockPos TARGET = new BlockPos(
            Integer.getInteger("thaumcraft.crystalOutlineX", 250),
            Integer.getInteger("thaumcraft.crystalOutlineY", 151),
            Integer.getInteger("thaumcraft.crystalOutlineZ", 251));
    private static boolean reported;

    private CrystalMeshSmokeProbe() {}

    @SubscribeEvent
    public static void afterWorldRender(RenderLevelStageEvent event) {
        if (!ENABLED || reported || event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }

        BlockState state = level.getBlockState(TARGET);
        if (!(state.getBlock() instanceof CrystalClusterBlock)) {
            return;
        }

        int supportCount = 0;
        for (Direction direction : Direction.values()) {
            if (CrystalClusterBlock.hasCrystalSupport(level, TARGET, direction)) {
                supportCount++;
            }
        }
        if (supportCount != 6) {
            return;
        }

        reported = true;
        BakedModel model = minecraft.getBlockRenderer().getBlockModel(state);
        if (!(model instanceof SeededCrystalBakedModel)) {
            System.err.println("TC_SMOKE_CRYSTAL_MESH_ALL_SIX_SUPPORTS=FAIL"
                    + " reason=unexpected-model class=" + model.getClass().getName());
            return;
        }

        ModelData data = model.getModelData(level, TARGET, state, ModelData.EMPTY);
        List<BakedQuad> quads = model.getQuads(
                state, null, RandomSource.create(0L), data, null);
        if (quads.isEmpty()) {
            System.out.println("TC_SMOKE_CRYSTAL_MESH_ALL_SIX_SUPPORTS=PASS"
                    + " supports=6 quads=0 model=" + model.getClass().getSimpleName());
        } else {
            System.err.println("TC_SMOKE_CRYSTAL_MESH_ALL_SIX_SUPPORTS=FAIL"
                    + " supports=6 quads=" + quads.size()
                    + " model=" + model.getClass().getSimpleName());
        }
    }
}

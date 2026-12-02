package dev.ehtid.thaumcraft.client;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.block.CrystalClusterBlock;
import dev.ehtid.thaumcraft.port.core.LegacyCrystalMeshSelection;
import dev.ehtid.thaumcraft.port.core.LegacyCrystalMeshSelection.Face;
import dev.ehtid.thaumcraft.port.core.LegacyCrystalMeshSelection.Point;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Real-client acceptance probes for BETA26 crystal mesh selection and orientation.
 *
 * The all-six case cannot be observed in a screenshot because the supports hide
 * the block, so it queries the registered model directly. The 7x6 matrix then
 * places each crystal variant against exactly one support face and compares the
 * production quads with the selected original OBJ group models.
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
    private static final List<String> VARIANTS = List.of(
            "aer", "ignis", "aqua", "terra", "ordo", "perditio", "vitium");
    private static final List<Face> FACES = LegacyCrystalMeshSelection.sourceFaceOrder();
    private static final Set<String> REPORTED_CASES = new HashSet<>();
    private static boolean allSixReported;
    private static boolean matrixReported;
    private static boolean matrixFailed;

    private CrystalMeshSmokeProbe() {}

    @SubscribeEvent
    public static void afterWorldRender(RenderLevelStageEvent event) {
        if (!ENABLED || event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }

        BlockState state = level.getBlockState(TARGET);
        if (!(state.getBlock() instanceof CrystalClusterBlock crystal)) {
            return;
        }

        int supportCount = 0;
        for (Direction direction : Direction.values()) {
            if (CrystalClusterBlock.hasCrystalSupport(level, TARGET, direction)) {
                supportCount++;
            }
        }

        if (supportCount == 6) {
            if (!allSixReported) {
                allSixReported = true;
                verifyAllSixSupports(minecraft, level, state);
            }
            return;
        }
        if (supportCount != 1) {
            return;
        }

        String variant = crystal.aspectTag();
        if (!VARIANTS.contains(variant)) {
            return;
        }
        Face face = singleSupportFace(level);
        if (face == null) {
            return;
        }

        String faceName = face.name().toLowerCase(Locale.ROOT);
        String caseKey = variant + "/" + faceName;
        if (!REPORTED_CASES.add(caseKey)) {
            return;
        }

        if (state.getValue(CrystalClusterBlock.SIZE) != 3
                || state.getValue(CrystalClusterBlock.GENERATION) != 4) {
            failVariantFace(variant, faceName, "unexpected-state-size-or-generation");
            reportMatrixIfComplete();
            return;
        }

        try {
            verifyVariantFace(minecraft, level, state, variant, face, faceName);
        } catch (RuntimeException exception) {
            matrixFailed = true;
            failVariantFace(variant, faceName,
                    "exception-" + exception.getClass().getSimpleName()
                            + "-" + String.valueOf(exception.getMessage()).replace(' ', '_'));
        }
        reportMatrixIfComplete();
    }

    private static void verifyAllSixSupports(
            Minecraft minecraft, ClientLevel level, BlockState state) {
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

    private static void verifyVariantFace(
            Minecraft minecraft, ClientLevel level, BlockState state,
            String variant, Face face, String faceName) {
        BakedModel model = minecraft.getBlockRenderer().getBlockModel(state);
        if (!(model instanceof SeededCrystalBakedModel)) {
            failVariantFace(variant, faceName,
                    "unexpected-model-" + model.getClass().getSimpleName());
            return;
        }

        ModelData data = model.getModelData(level, TARGET, state, ModelData.EMPTY);
        List<BakedQuad> actual = model.getQuads(
                state, null, RandomSource.create(0L), data, null);
        if (actual.isEmpty()) {
            failVariantFace(variant, faceName, "no-visible-shard-quads");
            return;
        }

        int size = state.getValue(CrystalClusterBlock.SIZE);
        long positionSeed = state.getSeed(TARGET);
        List<String> groups = LegacyCrystalMeshSelection.selectForFace(size, positionSeed, face);
        if (groups.size() != size + 1) {
            failVariantFace(variant, faceName,
                    "wrong-selected-group-count-" + groups.size());
            return;
        }

        Map<String, Integer> expectedSignatures = expectedQuadSignatures(
                minecraft, state, face, groups);
        Map<String, Integer> actualSignatures = quadSignatures(actual, null, false);
        if (!expectedSignatures.equals(actualSignatures)) {
            failVariantFace(variant, faceName,
                    "source-OBJ-group-orientation-mismatch-expected="
                            + expectedSignatures.size() + "-actual=" + actualSignatures.size());
            return;
        }

        Bounds bounds = boundsOf(actual);
        if (bounds == null || !boundsMatchFace(bounds, face)) {
            failVariantFace(variant, faceName,
                    "wrong-face-bounds-" + String.valueOf(bounds));
            return;
        }
        for (BakedQuad quad : actual) {
            if (quad.getTintIndex() != 0) {
                failVariantFace(variant, faceName, "non-source-tint-index-" + quad.getTintIndex());
                return;
            }
        }

        System.out.println("TC_SMOKE_CRYSTAL_VARIANT_FACE=PASS"
                + " variant=" + variant
                + " face=" + faceName
                + " size=" + size
                + " generation=" + state.getValue(CrystalClusterBlock.GENERATION)
                + " groups=" + String.join(",", groups)
                + " quads=" + actual.size()
                + " bounds=" + bounds);
    }

    private static Map<String, Integer> expectedQuadSignatures(
            Minecraft minecraft, BlockState state, Face face, List<String> groups) {
        Map<String, Integer> expected = new TreeMap<>();
        for (String group : groups) {
            ModelResourceLocation location = ModelResourceLocation.standalone(
                    ResourceLocation.fromNamespaceAndPath(
                            ThaumcraftPort.MOD_ID, "block/crystal_shard_" + group));
            BakedModel sourcePart = minecraft.getModelManager().getModel(location);
            List<BakedQuad> sourceQuads = sourcePart.getQuads(
                    state, null, RandomSource.create(0L), ModelData.EMPTY, null);
            if (sourceQuads.isEmpty()) {
                throw new IllegalStateException("empty-source-OBJ-group-" + group);
            }
            for (BakedQuad quad : sourceQuads) {
                expected.merge(quadSignature(quad, face, true), 1, Integer::sum);
            }
        }
        return expected;
    }

    private static Map<String, Integer> quadSignatures(
            List<BakedQuad> quads, Face transformFace, boolean forceLegacyTint) {
        Map<String, Integer> signatures = new TreeMap<>();
        for (BakedQuad quad : quads) {
            signatures.merge(quadSignature(quad, transformFace, forceLegacyTint), 1, Integer::sum);
        }
        return signatures;
    }

    /**
     * Canonicalise each quad as an unordered set of four vertex records.
     * Expected source-part quads are transformed with the BETA26 face matrix;
     * actual quads are already transformed by SeededCrystalBakedModel.
     */
    private static String quadSignature(BakedQuad quad, Face transformFace, boolean forceLegacyTint) {
        int[] vertices = quad.getVertices();
        if (vertices.length % 4 != 0 || vertices.length / 4 < 3) {
            return "invalid-vertex-layout-" + vertices.length;
        }
        int stride = vertices.length / 4;
        List<String> vertexRecords = new ArrayList<>(4);
        for (int vertex = 0; vertex < 4; vertex++) {
            int offset = vertex * stride;
            Point position = new Point(
                    Float.intBitsToFloat(vertices[offset]),
                    Float.intBitsToFloat(vertices[offset + 1]),
                    Float.intBitsToFloat(vertices[offset + 2]));
            if (transformFace != null) {
                position = LegacyCrystalMeshSelection.orient(transformFace, position);
            }
            String record = quantize(position.x()) + "," + quantize(position.y())
                    + "," + quantize(position.z());

            if (stride == 8) {
                int packed = vertices[offset + 7];
                Point normal = new Point((byte) packed / 127.0,
                        (byte) (packed >>> 8) / 127.0,
                        (byte) (packed >>> 16) / 127.0);
                if (transformFace != null) {
                    normal = LegacyCrystalMeshSelection.orientNormal(transformFace, normal);
                }
                record += "/n" + packNormal(normal.x()) + ","
                        + packNormal(normal.y()) + "," + packNormal(normal.z());
            }
            vertexRecords.add(record);
        }
        vertexRecords.sort(String::compareTo);

        Direction direction = quad.getDirection();
        if (transformFace != null && direction != null) {
            Point rotated = LegacyCrystalMeshSelection.orientNormal(transformFace,
                    new Point(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
            direction = Direction.getNearest(
                    (float) rotated.x(), (float) rotated.y(), (float) rotated.z());
        }
        int tint = forceLegacyTint ? 0 : quad.getTintIndex();
        return String.join(";", vertexRecords)
                + "|direction=" + (direction == null ? "null" : direction.name())
                + "|tint=" + tint
                + "|shade=" + quad.isShade();
    }

    private static int quantize(double value) {
        return Math.round((float) value * 100000.0F);
    }

    private static int packNormal(double value) {
        return Math.max(-127, Math.min(127, (int) Math.round(value * 127.0)));
    }

    private static Bounds boundsOf(List<BakedQuad> quads) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (BakedQuad quad : quads) {
            int[] vertices = quad.getVertices();
            if (vertices.length % 4 != 0 || vertices.length / 4 < 3) return null;
            int stride = vertices.length / 4;
            for (int vertex = 0; vertex < 4; vertex++) {
                int offset = vertex * stride;
                double x = Float.intBitsToFloat(vertices[offset]);
                double y = Float.intBitsToFloat(vertices[offset + 1]);
                double z = Float.intBitsToFloat(vertices[offset + 2]);
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                maxZ = Math.max(maxZ, z);
            }
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)) return null;
        return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean boundsMatchFace(Bounds bounds, Face face) {
        double tolerance = 0.005;
        if (bounds.minX < -tolerance || bounds.minY < -tolerance || bounds.minZ < -tolerance
                || bounds.maxX > 1.0 + tolerance || bounds.maxY > 1.0 + tolerance
                || bounds.maxZ > 1.0 + tolerance) {
            return false;
        }
        return switch (face) {
            case UP -> bounds.minY >= 0.49 && bounds.maxY >= 1.0 - tolerance;
            case DOWN -> bounds.maxY <= 0.51 && bounds.minY <= tolerance;
            case EAST -> bounds.minX >= 0.49 && bounds.maxX >= 1.0 - tolerance;
            case WEST -> bounds.maxX <= 0.51 && bounds.minX <= tolerance;
            case NORTH -> bounds.maxZ <= 0.51 && bounds.minZ <= tolerance;
            case SOUTH -> bounds.minZ >= 0.49 && bounds.maxZ >= 1.0 - tolerance;
        };
    }

    private static Face singleSupportFace(ClientLevel level) {
        Face found = null;
        for (Face face : FACES) {
            if (!CrystalClusterBlock.hasCrystalSupport(level, TARGET, modernDirection(face))) {
                continue;
            }
            if (found != null) return null;
            found = face;
        }
        return found;
    }

    private static Direction modernDirection(Face face) {
        return switch (face) {
            case UP -> Direction.UP;
            case DOWN -> Direction.DOWN;
            case EAST -> Direction.EAST;
            case WEST -> Direction.WEST;
            case NORTH -> Direction.NORTH;
            case SOUTH -> Direction.SOUTH;
        };
    }

    private static String quantizedBounds(Bounds bounds) {
        return String.format(Locale.ROOT, "%.4f,%.4f,%.4f..%.4f,%.4f,%.4f",
                bounds.minX, bounds.minY, bounds.minZ,
                bounds.maxX, bounds.maxY, bounds.maxZ);
    }

    private static void failVariantFace(String variant, String face, String reason) {
        matrixFailed = true;
        System.err.println("TC_SMOKE_CRYSTAL_VARIANT_FACE=FAIL"
                + " variant=" + variant + " face=" + face + " reason=" + reason);
    }

    private static void reportMatrixIfComplete() {
        int expected = VARIANTS.size() * FACES.size();
        if (matrixReported || REPORTED_CASES.size() != expected) return;
        matrixReported = true;
        if (matrixFailed) {
            System.err.println("TC_SMOKE_CRYSTAL_VARIANT_FACE_MATRIX=FAIL"
                    + " cases=" + REPORTED_CASES.size()
                    + " variants=" + VARIANTS.size() + " faces=" + FACES.size());
        } else {
            System.out.println("TC_SMOKE_CRYSTAL_VARIANT_FACE_MATRIX=PASS"
                    + " cases=" + REPORTED_CASES.size()
                    + " variants=" + VARIANTS.size() + " faces=" + FACES.size());
        }
    }

    private record Bounds(
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ) {
        @Override
        public String toString() {
            return quantizedBounds(this);
        }
    }
}

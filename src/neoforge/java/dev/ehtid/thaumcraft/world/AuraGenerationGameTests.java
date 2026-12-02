package dev.ehtid.thaumcraft.world;

import com.mojang.authlib.GameProfile;
import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.entity.FluxRiftEntity;
import dev.ehtid.thaumcraft.block.EssentiaMirrorBlock;
import dev.ehtid.thaumcraft.registry.FluxRiftRegistration;
import dev.ehtid.thaumcraft.registry.ThaumcraftBlocks;
import dev.ehtid.thaumcraft.port.core.AuraGenerationLogic;
import dev.ehtid.thaumcraft.port.core.LegacyCrystalWorldGenLogic;
import dev.ehtid.thaumcraft.port.core.LegacyFluxRiftSpawnCadence;
import dev.ehtid.thaumcraft.port.core.LegacyFluxRiftTriggerLogic;
import dev.ehtid.thaumcraft.port.core.LegacyFluxRiftGeometry;
import dev.ehtid.thaumcraft.port.core.LegacyModernBiomeCompatibility;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.common.IOUtilities;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Exercises the production aura population helper against five real
 * ServerLevel biome samples and the production SavedData serializer/loader.
 * The test fixture explicitly preloads its five sample chunks; the production
 * helper is separately checked against an unloaded distant target.
 */
@GameTestHolder(ThaumcraftPort.MOD_ID)
public final class AuraGenerationGameTests {
    private static final TicketType<ChunkPos> FLUX_RIFT_TEST_TICKET =
            TicketType.create("thaumcraft_flux_rift_gametest", Comparator.comparingLong(ChunkPos::toLong), 200);

    private AuraGenerationGameTests() {}

    /**
     * BETA26 BlockMirror is a 2/16-thick face-mounted plate, not a full cube.
     * Keep outline and collision bounds identical for all six mounting faces.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 180,
            required = true
    )
    public static void essentiaMirrorUsesBETA26FaceBounds(GameTestHelper helper) {
        EssentiaMirrorBlock mirror = ThaumcraftBlocks.MIRROR_ESSENTIA.get();
        if (mirror.defaultBlockState().getValue(EssentiaMirrorBlock.FACING) != Direction.UP) {
            throw new AssertionError("BETA26 mirror default facing must be UP");
        }

        Direction[] directions = {
                Direction.DOWN, Direction.UP, Direction.NORTH,
                Direction.SOUTH, Direction.WEST, Direction.EAST
        };
        double[][] expected = {
                {0.0D, 0.875D, 0.0D, 1.0D, 1.0D, 1.0D},
                {0.0D, 0.0D, 0.0D, 1.0D, 0.125D, 1.0D},
                {0.0D, 0.0D, 0.875D, 1.0D, 1.0D, 1.0D},
                {0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 0.125D},
                {0.875D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D},
                {0.0D, 0.0D, 0.0D, 0.125D, 1.0D, 1.0D}
        };
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        for (int i = 0; i < directions.length; i++) {
            var state = mirror.defaultBlockState().setValue(EssentiaMirrorBlock.FACING, directions[i]);
            AABB outline = mirror.getShape(state, helper.getLevel(), pos, CollisionContext.empty()).bounds();
            AABB collision = state.getCollisionShape(helper.getLevel(), pos, CollisionContext.empty()).bounds();
            assertMirrorBounds("outline " + directions[i], outline, expected[i]);
            assertMirrorBounds("collision " + directions[i], collision, expected[i]);
        }

        System.out.println("TC_GAMETEST_MIRROR_FACE_BOUNDS=PASS facings=6 thickness=2/16 collision=YES");
        helper.succeed();
    }

    private static void assertMirrorBounds(String label, AABB actual, double[] expected) {
        double[] values = {
                actual.minX, actual.minY, actual.minZ,
                actual.maxX, actual.maxY, actual.maxZ
        };
        for (int i = 0; i < values.length; i++) {
            if (Math.abs(values[i] - expected[i]) > 1.0E-6D) {
                throw new AssertionError("BETA26 mirror " + label + " mismatch at bound " + i
                        + ": expected=" + expected[i] + " actual=" + values[i]);
            }
        }
    }

    /**
     * BETA26 EntityUtils.getEntitiesInRange(BlockPos, ..., 32) centers its
     * query on block center. The former AABB(BlockPos).inflate(32) falsely
     * included a half-block shell outside that source query.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void usesBETA26CenteredAabbForNearbyRiftGuard(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos sample = helper.absolutePos(new BlockPos(8, 2, 8));
        AABB exact = FluxRiftSpawnEvents.nearbyRiftBounds(sample);
        AABB former = new AABB(sample).inflate(32.0D);

        double centerX = sample.getX() + 0.5D;
        double centerY = sample.getY() + 0.5D;
        double centerZ = sample.getZ() + 0.5D;
        FluxRiftEntity edge = new FluxRiftEntity(FluxRiftRegistration.get(), level);
        edge.setRiftSeed(1);
        edge.setRiftSize(10);
        edge.moveTo(centerX, centerY, centerZ, 0.0F, 0.0F);

        AABB base = edge.getBoundingBox();
        double minYOffset = base.minY - centerY;
        double outsideY = exact.maxY + 0.1D - minYOffset;
        edge.moveTo(centerX, outsideY, centerZ, 0.0F, 0.0F);
        AABB edgeBounds = edge.getBoundingBox();

        if (!(edgeBounds.minY > exact.maxY && edgeBounds.minY < former.maxY)
                || !former.intersects(edgeBounds)
                || exact.intersects(edgeBounds)) {
            throw new AssertionError("Boundary fixture must be inside the old shifted AABB but outside BETA26 bounds"
                    + " exact=" + exact + " former=" + former + " entity=" + edgeBounds);
        }
        if (!level.addFreshEntity(edge)) {
            throw new AssertionError("Unable to add boundary Flux Rift fixture");
        }

        helper.runAfterDelay(1L, () -> {
            try {
                if (FluxRiftSpawnEvents.hasNearbyRift(level, sample)) {
                    throw new AssertionError("A Rift in the former half-block shell must not block BETA26 spawn");
                }
                System.out.println(
                        "TC_GAMETEST_FLUX_RIFT_NEARBY_AABB=PASS centered=YES half_block_false_positive=REJECTED"
                );
            } finally {
                edge.discard();
            }
            helper.succeed();
        });
    }

    /**
     * BETA26 EntityFluxRift.createRift debits Flux only after World.spawnEntity
     * accepts the Rift. NeoForge exposes that rejection through a cancellable
     * EntityJoinLevelEvent; cancellation must leave the aura unchanged.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void rejectedFluxRiftInsertionDoesNotDebitAura(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_FLUX_RIFT_REJECTED_INSERTION_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        // Keep this production RNG exercise out of the Overworld and End RNG
        // streams used by other GameTests. Nether also exercises BETA26's
        // no-skylight spawn-height branch.
        ServerLevel level = helper.getLevel().getServer().getLevel(Level.NETHER);
        if (level == null || level.dimensionType().hasSkyLight()) {
            throw new AssertionError("Flux Rift rejection fixture requires the Nether no-skylight dimension");
        }

        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int chunkX = (anchor.getX() >> 4) + 768;
        int chunkZ = (anchor.getZ() >> 4) + 768;
        ChunkPos fixtureChunk = new ChunkPos(chunkX, chunkZ);
        level.getChunkSource().addRegionTicket(
                FLUX_RIFT_TEST_TICKET, fixtureChunk, 2, fixtureChunk, true);
        try {
            level.getChunk(chunkX, chunkZ);

            // BETA26 starts at Y=10 in dimensions without skylight. Clear that
            // candidate layer so all 256 possible random X/Z positions are air.
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    level.setBlock(
                            new BlockPos(chunkX * 16 + dx, 10, chunkZ * 16 + dz),
                            Blocks.AIR.defaultBlockState(),
                            2
                    );
                }
            }

            BlockPos trigger = new BlockPos(chunkX * 16, 10, chunkZ * 16);
            BlockPos sample = new BlockPos(chunkX * 16 + 8, 10, chunkZ * 16 + 8);
            ThaumcraftAuraSavedData aura = new ThaumcraftAuraSavedData();
            aura.putChunk(sample, (short) 100, 0.0F, 1000.0F);
            float fluxBefore = aura.getFlux(sample);
            if (Float.compare(fluxBefore, 1000.0F) != 0
                    || FluxRiftSpawnEvents.hasNearbyRift(level, trigger)) {
                throw new AssertionError("Flux Rift rejection fixture did not start with isolated 1000 Flux");
            }

            AtomicBoolean rejectedJoin = new AtomicBoolean();
            java.util.function.Consumer<EntityJoinLevelEvent> rejector = event -> {
                if (event.getLevel() == level && event.getEntity() instanceof FluxRiftEntity) {
                    rejectedJoin.set(true);
                    event.setCanceled(true);
                }
            };
            NeoForge.EVENT_BUS.addListener(rejector);
            FluxRiftEntity spawned;
            try {
                spawned = FluxRiftSpawnEvents.trySpawnRiftEntity(level, aura, trigger);
            } finally {
                NeoForge.EVENT_BUS.unregister(rejector);
            }

            float fluxAfter = aura.getFlux(sample);
            boolean riftPresent = FluxRiftSpawnEvents.hasNearbyRift(level, trigger);
            if (spawned != null || !rejectedJoin.get()
                    || Float.compare(fluxAfter, fluxBefore) != 0 || riftPresent) {
                throw new AssertionError("Rejected Flux Rift insertion must be an unpaid no-op: spawned="
                        + (spawned != null) + " joinCanceled=" + rejectedJoin.get()
                        + " flux=" + fluxBefore + "->" + fluxAfter + " riftPresent=" + riftPresent);
            }

            System.out.println("TC_GAMETEST_FLUX_RIFT_REJECTED_INSERTION=PASS "
                    + "join_event_cancelled=YES flux=1000_to_1000 no_entity=YES");
        } finally {
            level.getChunkSource().removeRegionTicket(
                    FLUX_RIFT_TEST_TICKET, fixtureChunk, 2, fixtureChunk);
        }
        helper.succeed();
    }

    /**
     * BETA26 EntityFluxRift.createRift uses World.getPrecipitationHeight in
     * skylight dimensions, then starts at Y=10 and advances by random 1..5
     * steps in no-skylight dimensions. Both branches must keep X/Z inside the
     * trigger chunk and reject a Nether column that never clears below the cap.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 180,
            required = true
    )
    public static void spawnsFluxRiftsAtBETA26Coordinates(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_FLUX_RIFT_COORDINATES_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel overworld = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int overworldChunkX = (anchor.getX() >> 4) + 1024;
        int overworldChunkZ = (anchor.getZ() >> 4) + 1024;
        ChunkPos overworldChunk = new ChunkPos(overworldChunkX, overworldChunkZ);
        overworld.getChunkSource().addRegionTicket(
                FLUX_RIFT_TEST_TICKET, overworldChunk, 2, overworldChunk, true);
        FakePlayer overworldTickingPlayer = null;
        float expectedRemainingFlux = 1000.0F - (float) Math.sqrt(3000.0D);
        try {
            overworld.getChunk(overworldChunkX, overworldChunkZ);
            overworldTickingPlayer = spawnChunkTickingPlayer(
                    overworld, overworldChunkX, overworldChunkZ, "rift-overworld-coordinate-gametest");
            BlockPos overworldTrigger = new BlockPos(overworldChunkX * 16, 0, overworldChunkZ * 16);
            long overworldSeed = 0x4245544132365052L;
        RandomSource overworldExpected = RandomSource.create(overworldSeed);
        int expectedOverworldX = overworldTrigger.getX() + overworldExpected.nextInt(16);
        int expectedOverworldZ = overworldTrigger.getZ() + overworldExpected.nextInt(16);

        // BETA26 getPrecipitationHeight stops at either a movement-blocking
        // block or a liquid. Water at Y=100 must therefore win over stone at
        // Y=50; OCEAN_FLOOR would incorrectly ignore the liquid.
        int solidY = 50;
        int fluidY = 100;
        for (int y = fluidY + 1; y < overworld.getMaxBuildHeight(); y++) {
            overworld.setBlock(new BlockPos(expectedOverworldX, y, expectedOverworldZ),
                    Blocks.AIR.defaultBlockState(), 3);
        }
        for (int y = solidY + 1; y < fluidY; y++) {
            overworld.setBlock(new BlockPos(expectedOverworldX, y, expectedOverworldZ),
                    Blocks.AIR.defaultBlockState(), 3);
        }
        overworld.setBlock(new BlockPos(expectedOverworldX, solidY, expectedOverworldZ),
                Blocks.STONE.defaultBlockState(), 3);
        overworld.setBlock(new BlockPos(expectedOverworldX, fluidY, expectedOverworldZ),
                Blocks.WATER.defaultBlockState(), 3);

        int motionBlockingHeight = overworld.getHeight(
                Heightmap.Types.MOTION_BLOCKING, expectedOverworldX, expectedOverworldZ);
        int oceanFloorHeight = overworld.getHeight(
                Heightmap.Types.OCEAN_FLOOR, expectedOverworldX, expectedOverworldZ);
        if (motionBlockingHeight != fluidY + 1 || oceanFloorHeight != solidY + 1) {
            throw new AssertionError("BETA26 precipitation-height fixture must distinguish liquid from solid: "
                    + "motionBlocking=" + motionBlockingHeight + " oceanFloor=" + oceanFloorHeight);
        }

        BlockPos overworldSample = new BlockPos(overworldChunkX * 16 + 8, 0, overworldChunkZ * 16 + 8);
        ThaumcraftAuraSavedData overworldAura = new ThaumcraftAuraSavedData();
        overworldAura.putChunk(overworldSample, (short) 100, 0.0F, 1000.0F);
        FluxRiftEntity overworldRift = FluxRiftSpawnEvents.trySpawnRiftEntity(
                overworld, overworldAura, overworldTrigger, RandomSource.create(overworldSeed));
        if (overworldRift == null) {
            throw new AssertionError("BETA26 Overworld Flux Rift did not spawn above the size threshold");
        }
        BlockPos overworldActual = overworldRift.blockPosition();
        if (overworldActual.getX() != expectedOverworldX
                || overworldActual.getZ() != expectedOverworldZ
                || overworldActual.getY() != fluidY + 1
                || overworldRift.getRiftSize() != 54
                || Math.abs(overworldAura.getFlux(overworldSample) - expectedRemainingFlux) > 0.001F) {
            throw new AssertionError("BETA26 Overworld Rift coordinates/debit mismatch: expected="
                    + expectedOverworldX + "," + (fluidY + 1) + "," + expectedOverworldZ
                    + " actual=" + overworldActual + " size=" + overworldRift.getRiftSize()
                    + " flux=" + overworldAura.getFlux(overworldSample));
        }
            overworldRift.discard();
            System.out.println("TC_GAMETEST_FLUX_RIFT_COORDINATE_OVERWORLD=PASS "
                    + "x=" + expectedOverworldX + " z=" + expectedOverworldZ
                    + " precipitationY=" + (fluidY + 1) + " liquidIncluded=YES");
        } finally {
            if (overworldTickingPlayer != null) {
                overworldTickingPlayer.discard();
            }
            overworld.getChunkSource().removeRegionTicket(
                    FLUX_RIFT_TEST_TICKET, overworldChunk, 2, overworldChunk, true);
        }

        ServerLevel nether = overworld.getServer().getLevel(Level.NETHER);
        if (nether == null || nether.dimensionType().hasSkyLight()) {
            throw new AssertionError("BETA26 no-skylight coordinate fixture requires the Nether");
        }

        int netherChunkX = overworldChunkX + 768;
        int netherChunkZ = overworldChunkZ + 768;
        ChunkPos netherChunk = new ChunkPos(netherChunkX, netherChunkZ);
        nether.getChunkSource().addRegionTicket(
                FLUX_RIFT_TEST_TICKET, netherChunk, 2, netherChunk, true);
        FakePlayer netherTickingPlayer = null;
        try {
            nether.getChunk(netherChunkX, netherChunkZ);
            netherTickingPlayer = spawnChunkTickingPlayer(
                    nether, netherChunkX, netherChunkZ, "rift-coordinate-gametest");

            BlockPos netherTrigger = new BlockPos(netherChunkX * 16, 10, netherChunkZ * 16);
            long netherSeed = 0x4245544132364E45L;
            RandomSource netherExpected = RandomSource.create(netherSeed);
            int expectedNetherX = netherTrigger.getX() + netherExpected.nextInt(16);
            int expectedNetherZ = netherTrigger.getZ() + netherExpected.nextInt(16);
            int firstRise = netherExpected.nextInt(5) + 1;
            int secondRise = netherExpected.nextInt(5) + 1;
            int expectedNetherY = 10 + firstRise + secondRise;

            nether.setBlock(new BlockPos(expectedNetherX, 10, expectedNetherZ),
                    Blocks.STONE.defaultBlockState(), 3);
            nether.setBlock(new BlockPos(expectedNetherX, 10 + firstRise, expectedNetherZ),
                    Blocks.STONE.defaultBlockState(), 3);
            nether.setBlock(new BlockPos(expectedNetherX, expectedNetherY, expectedNetherZ),
                    Blocks.AIR.defaultBlockState(), 3);

            BlockPos netherSample = new BlockPos(netherChunkX * 16 + 8, 10, netherChunkZ * 16 + 8);
            ThaumcraftAuraSavedData netherAura = new ThaumcraftAuraSavedData();
            netherAura.putChunk(netherSample, (short) 100, 0.0F, 1000.0F);
            FluxRiftEntity netherRift = FluxRiftSpawnEvents.trySpawnRiftEntity(
                    nether, netherAura, netherTrigger, RandomSource.create(netherSeed));
            if (netherRift == null) {
                throw new AssertionError("BETA26 Nether Flux Rift did not reach the first air block");
            }
            BlockPos netherActual = netherRift.blockPosition();
            if (netherActual.getX() != expectedNetherX
                    || netherActual.getZ() != expectedNetherZ
                    || netherActual.getY() != expectedNetherY
                    || netherRift.getRiftSize() != 54
                    || Math.abs(netherAura.getFlux(netherSample) - expectedRemainingFlux) > 0.001F) {
                throw new AssertionError("BETA26 Nether Y=10 ascent mismatch: expected="
                        + expectedNetherX + "," + expectedNetherY + "," + expectedNetherZ
                        + " actual=" + netherActual + " rises=" + firstRise + "," + secondRise
                        + " flux=" + netherAura.getFlux(netherSample));
            }
            netherRift.discard();
            System.out.println("TC_GAMETEST_FLUX_RIFT_COORDINATE_NETHER=PASS "
                    + "x=" + expectedNetherX + " z=" + expectedNetherZ
                    + " y10_rises=" + firstRise + "," + secondRise + " finalY=" + expectedNetherY);
        } finally {
            if (netherTickingPlayer != null) {
                netherTickingPlayer.discard();
            }
            nether.getChunkSource().removeRegionTicket(
                    FLUX_RIFT_TEST_TICKET, netherChunk, 2, netherChunk, true);
        }

        int cappedChunkX = netherChunkX + 64;
        ChunkPos cappedChunk = new ChunkPos(cappedChunkX, netherChunkZ);
        nether.getChunkSource().addRegionTicket(
                FLUX_RIFT_TEST_TICKET, cappedChunk, 2, cappedChunk, true);
        try {
            nether.getChunk(cappedChunkX, netherChunkZ);
            BlockPos cappedTrigger = new BlockPos(cappedChunkX * 16, 10, netherChunkZ * 16);
            long cappedSeed = 0x4245544132364341L;
            RandomSource cappedExpected = RandomSource.create(cappedSeed);
            int cappedX = cappedTrigger.getX() + cappedExpected.nextInt(16);
            int cappedZ = cappedTrigger.getZ() + cappedExpected.nextInt(16);
            int upperCandidate = nether.getMaxBuildHeight() - 5;
            for (int y = 10; y <= upperCandidate; y++) {
                nether.setBlock(new BlockPos(cappedX, y, cappedZ),
                        Blocks.STONE.defaultBlockState(), 3);
            }

            BlockPos cappedSample = new BlockPos(cappedChunkX * 16 + 8, 10, netherChunkZ * 16 + 8);
            ThaumcraftAuraSavedData cappedAura = new ThaumcraftAuraSavedData();
            cappedAura.putChunk(cappedSample, (short) 100, 0.0F, 1000.0F);
            FluxRiftEntity cappedRift = FluxRiftSpawnEvents.trySpawnRiftEntity(
                    nether, cappedAura, cappedTrigger, RandomSource.create(cappedSeed));
            if (cappedRift != null
                    || Math.abs(cappedAura.getFlux(cappedSample) - 1000.0F) > 0.001F
                    || FluxRiftSpawnEvents.hasNearbyRift(nether, cappedTrigger)) {
                if (cappedRift != null) cappedRift.discard();
                throw new AssertionError("BETA26 Nether height cap must reject without spawning or debiting Flux");
            }
            System.out.println("TC_GAMETEST_FLUX_RIFT_COORDINATE_UPPER_BOUND=PASS "
                    + "maxY=" + upperCandidate + " no_spawn=YES no_debit=YES");
        } finally {
            nether.getChunkSource().removeRegionTicket(
                    FLUX_RIFT_TEST_TICKET, cappedChunk, 2, cappedChunk, true);
        }

        System.out.println("TC_GAMETEST_FLUX_RIFT_COORDINATES=PASS "
                + "overworld=fluid-aware nether=y10-random-ascent chunk_offsets=bounded upper_bound=no_spawn_no_debit");
        helper.succeed();
    }

    /**
     * BETA26 creates the Rift candidate and consumes its seed/yaw RNG draws
     * before checking whether sqrt(Flux * 3) is strictly greater than five.
     * A rejected size==5 candidate must still advance the supplied RNG by
     * X, Z, seed and yaw draws, while leaving aura and world entities untouched.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void subthresholdFluxRiftPreservesBETA26RandomDraws(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_FLUX_RIFT_SUBTHRESHOLD_RNG_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel level = helper.getLevel().getServer().getLevel(Level.NETHER);
        if (level == null || level.dimensionType().hasSkyLight()) {
            throw new AssertionError("BETA26 subthreshold RNG fixture requires the Nether");
        }

        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int chunkX = (anchor.getX() >> 4) + 1536;
        int chunkZ = (anchor.getZ() >> 4) + 1536;
        ChunkPos fixtureChunk = new ChunkPos(chunkX, chunkZ);
        level.getChunkSource().addRegionTicket(
                FLUX_RIFT_TEST_TICKET, fixtureChunk, 2, fixtureChunk, true);
        try {
            level.getChunk(chunkX, chunkZ);
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    level.setBlock(new BlockPos(chunkX * 16 + dx, 10, chunkZ * 16 + dz),
                            Blocks.AIR.defaultBlockState(), 2);
                }
            }

            BlockPos trigger = new BlockPos(chunkX * 16, 10, chunkZ * 16);
            BlockPos sample = new BlockPos(chunkX * 16 + 8, 10, chunkZ * 16 + 8);
            float exactThresholdFlux = 25.0F / 3.0F;
            ThaumcraftAuraSavedData aura = new ThaumcraftAuraSavedData();
            aura.putChunk(sample, (short) 100, 0.0F, exactThresholdFlux);

            long seed = 0x424554413236524EL;
            RandomSource expected = RandomSource.create(seed);
            expected.nextInt(16); // candidate X
            expected.nextInt(16); // candidate Z
            expected.nextInt();   // Flux Rift seed
            expected.nextInt(360); // yaw
            int expectedNext = expected.nextInt();

            RandomSource actual = RandomSource.create(seed);
            FluxRiftEntity spawned = FluxRiftSpawnEvents.trySpawnRiftEntity(
                    level, aura, trigger, actual);
            int actualNext = actual.nextInt();
            float fluxAfter = aura.getFlux(sample);
            boolean riftPresent = FluxRiftSpawnEvents.hasNearbyRift(level, trigger);

            if (spawned != null
                    || actualNext != expectedNext
                    || Math.abs(fluxAfter - exactThresholdFlux) > 0.00001F
                    || riftPresent) {
                if (spawned != null) spawned.discard();
                throw new AssertionError("BETA26 size==5 rejection must consume X/Z/seed/yaw draws without spawning or debit: "
                        + "next=" + actualNext + " expectedNext=" + expectedNext
                        + " flux=" + fluxAfter + " expectedFlux=" + exactThresholdFlux
                        + " riftPresent=" + riftPresent);
            }

            System.out.println("TC_GAMETEST_FLUX_RIFT_SUBTHRESHOLD_RNG=PASS "
                    + "size=5 draws=xy,seed,yaw consumed=YES no_spawn=YES no_debit=YES");
        } finally {
            level.getChunkSource().removeRegionTicket(
                    FLUX_RIFT_TEST_TICKET, fixtureChunk, 2, fixtureChunk, true);
        }
        helper.succeed();
    }

    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 180
    )
    public static void spawnsBETA26FluxRiftFromPendingTrigger(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_FLUX_RIFT_SPAWN_SKIPPED_PHASE=read");
            System.out.println("TC_GAMETEST_FLUX_RIFT_LEVEL_TICK_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int chunkX = (anchor.getX() >> 4) + 512;
        int chunkZ = (anchor.getZ() >> 4) + 512;
        ChunkPos riftChunk = new ChunkPos(chunkX, chunkZ);
        // GameTest has no player keeping this remote fixture chunk in simulation
        // range. Use a bounded, non-persistent test ticket with forceTicks=true;
        // production Rift spawning must never force-load chunks.
        level.getChunkSource().addRegionTicket(FLUX_RIFT_TEST_TICKET, riftChunk, 2, riftChunk, true);
        level.getChunk(chunkX, chunkZ);
        // A loaded chunk outside every player's simulation range does not tick entities.
        // Keep this deliberately remote fixture entity-ticking, as a real nearby player would.
        FakePlayer riftChunkPlayer = spawnChunkTickingPlayer(
                level, chunkX, chunkZ, "rift-spawn-gametest");
        BlockPos sample = new BlockPos(chunkX * 16 + 8, 0, chunkZ * 16 + 8);

        ThaumcraftAuraSavedData successful = new ThaumcraftAuraSavedData();
        successful.putChunk(sample, (short) 100, 0.0F, 1000.0F);
        successful.processAuraChunks(level, 2, bound -> 0, () -> 0.0D);
        Map<ResourceKey<Level>, LegacyFluxRiftSpawnCadence> isolatedCadence = new HashMap<>();
        LevelTickEvent.Post levelTickPost = new LevelTickEvent.Post(() -> true, level);
        FluxRiftEntity spawnAttempt = null;
        for (int tick = 0; tick < LegacyFluxRiftSpawnCadence.INTERVAL_TICKS; tick++) {
            FluxRiftEntity candidate = FluxRiftSpawnEvents.onLevelTick(
                    levelTickPost, isolatedCadence, successful);
            if (candidate != null) {
                if (spawnAttempt != null) {
                    candidate.discard();
                    throw new AssertionError("One BETA26 transient trigger spawned more than one Rift");
                }
                spawnAttempt = candidate;
            }
        }
        if (spawnAttempt == null) {
            throw new AssertionError("BETA26 LevelTickEvent.Post did not consume the pending Flux trigger");
        }
        if (successful.takePendingRiftTrigger() != null) {
            throw new AssertionError("BETA26 LevelTickEvent.Post left the consumed trigger pending");
        }
        for (int tick = 0; tick < LegacyFluxRiftSpawnCadence.INTERVAL_TICKS; tick++) {
            if (FluxRiftSpawnEvents.onLevelTick(levelTickPost, isolatedCadence, successful) != null) {
                throw new AssertionError("A consumed BETA26 Flux trigger was replayed on the next cadence boundary");
            }
        }
        System.out.println("TC_GAMETEST_FLUX_RIFT_LEVEL_TICK=PASS "
                + "source=processAuraChunks event=LevelTickEvent.Post cadence=20 spawned_once=YES no_replay=YES");

        AABB successArea = new AABB(
                chunkX * 16 - 32.0D, level.getMinBuildHeight(), chunkZ * 16 - 32.0D,
                chunkX * 16 + 48.0D, level.getMaxBuildHeight(), chunkZ * 16 + 48.0D
        );
        // ServerLevel.addFreshEntity may be called while the GameTest ticker is
        // running. Do not assume the entity manager has published the new UUID
        // into its query index on the very next scheduled callback.
        final FluxRiftEntity acceptedRift = spawnAttempt;
        awaitFluxRiftRegistration(helper, level, successArea, acceptedRift, 20, () -> {
            if (riftChunkPlayer.tickCount <= 0) {
                throw new AssertionError("Remote Flux Rift fixture player did not enter entity ticking");
            }
            System.out.println("TC_GAMETEST_FLUX_RIFT_TICKING_PLAYER=PASS role=spawn ticks="
                    + riftChunkPlayer.tickCount);
            var spawned = level.getEntitiesOfClass(FluxRiftEntity.class, successArea);
            var registered = level.getEntity(acceptedRift.getUUID());
            boolean directPresent = registered == acceptedRift;
            boolean chunkLoaded = level.getChunkSource().getChunkNow(
                    acceptedRift.blockPosition().getX() >> 4,
                    acceptedRift.blockPosition().getZ() >> 4) != null;
            int expectedSize = (int) Math.sqrt(3000.0D);
            float expectedFlux = 1000.0F - (float) Math.sqrt(3000.0D);
            if (!directPresent || acceptedRift.isRemoved() || spawned.size() != 1
                    || spawned.get(0) != acceptedRift
                    || acceptedRift.getRiftSize() != expectedSize
                    || Math.abs(successful.getFlux(sample) - expectedFlux) > 0.001F) {
                AABB bounds = acceptedRift.getBoundingBox();
                throw new AssertionError("Flux Rift spawn/debit transaction mismatch after entity-manager registration: entities="
                        + spawned.size() + " directPresent=" + directPresent + " removed=" + acceptedRift.isRemoved()
                        + " chunkLoaded=" + chunkLoaded + " pos=" + acceptedRift.position()
                        + " bounds=" + bounds + " intersectsQuery=" + successArea.intersects(bounds)
                        + " uuid=" + acceptedRift.getUUID()
                        + " flux=" + successful.getFlux(sample) + " expected=" + expectedFlux);
            }

            FluxRiftEntity rift = acceptedRift;
            int expectedPoints = ((int) Math.ceil(expectedSize / 3.0F)) * 2 + 2;
            var geometry = rift.getGeometry();
            if (geometry.size() != expectedPoints
                    || geometry.get(0).width() != 0.0F
                    || geometry.get(geometry.size() - 1).width() != 0.0F
                    || !geometry.equals(rift.getGeometry())) {
                throw new AssertionError("BETA26 seeded Flux Rift polycone geometry mismatch: points=" + geometry.size());
            }

            assertFluxRiftBoundsMatchGeometry(rift, "spawn");
            int originalSize = rift.getRiftSize();
            rift.setRiftSize(originalSize + 3);
            assertFluxRiftBoundsMatchGeometry(rift, "size-change");
            rift.setRiftSize(originalSize);
            assertFluxRiftBoundsMatchGeometry(rift, "size-restore");
            rift.setRiftSeed(1234567);
            assertFluxRiftBoundsMatchGeometry(rift, "seed-change");
            rift.setRiftSeed(1234568);
            assertFluxRiftBoundsMatchGeometry(rift, "seed-change-again");
            // Keep the live entity in the already-loaded trigger chunk while
            // exercising position-dependent geometry. The former +7/-5 offset
            // could cross into an unloaded neighboring chunk, stopping Entity.tick
            // and making the 120-tick stability assertion a test-fixture failure.
            rift.moveTo(
                    chunkX * 16 + 8.5D,
                    rift.getY() + 2.0D,
                    chunkZ * 16 + 8.5D,
                    rift.getYRot(),
                    rift.getXRot()
            );
            if (level.getChunkSource().getChunkNow(
                    rift.blockPosition().getX() >> 4,
                    rift.blockPosition().getZ() >> 4) == null) {
                throw new AssertionError("Flux Rift relocation fixture left the loaded trigger chunk");
            }
            assertFluxRiftBoundsMatchGeometry(rift, "position-change");
            System.out.println("TC_GAMETEST_FLUX_RIFT_GEOMETRY_BOUNDS=PASS size=YES seed=YES position=YES");

            double anchoredX = rift.getX();
            double anchoredY = rift.getY();
            double anchoredZ = rift.getZ();
            AABB anchoredBounds = rift.getBoundingBox();
            rift.move(MoverType.SELF, new Vec3(16.0D, 8.0D, -16.0D));
            AABB afterMoveBounds = rift.getBoundingBox();
            if (Double.compare(rift.getX(), anchoredX) != 0
                    || Double.compare(rift.getY(), anchoredY) != 0
                    || Double.compare(rift.getZ(), anchoredZ) != 0
                    || Double.compare(afterMoveBounds.minX, anchoredBounds.minX) != 0
                    || Double.compare(afterMoveBounds.minY, anchoredBounds.minY) != 0
                    || Double.compare(afterMoveBounds.minZ, anchoredBounds.minZ) != 0
                    || Double.compare(afterMoveBounds.maxX, anchoredBounds.maxX) != 0
                    || Double.compare(afterMoveBounds.maxY, anchoredBounds.maxY) != 0
                    || Double.compare(afterMoveBounds.maxZ, anchoredBounds.maxZ) != 0) {
                throw new AssertionError("BETA26 Flux Rift must ignore Entity.move and retain its anchored AABB");
            }
            System.out.println("TC_GAMETEST_FLUX_RIFT_IMMOBILE=PASS move=ignored position=stable");
            assertFluxRiftSegmentEntityEffects(level, rift);

            rift.setRiftStability(10.0F);
            int initialStabilityBucket = Math.floorDiv(rift.tickCount, 120);
            System.out.println("TC_GAMETEST_FLUX_RIFT_SPAWN=PASS size=54 flux=1000_to_945.23 geometry=38");

            int lowChunkX = chunkX + 64;
            level.getChunk(lowChunkX, chunkZ);
            BlockPos lowSample = new BlockPos(lowChunkX * 16 + 8, 0, chunkZ * 16 + 8);
            float exactBoundaryFlux = 25.0F / 3.0F;
            ThaumcraftAuraSavedData threshold = new ThaumcraftAuraSavedData();
            threshold.putChunk(lowSample, (short) 1, 0.0F, exactBoundaryFlux);
            threshold.processAuraChunks(level, 2, bound -> 0, () -> 0.0D);
            if (FluxRiftSpawnEvents.consumePendingTrigger(level, threshold)
                    || Math.abs(threshold.getFlux(lowSample) - exactBoundaryFlux) > 0.00001F) {
                throw new AssertionError("Flux Rift must reject size == 5 without consuming Flux");
            }
            System.out.println("TC_GAMETEST_FLUX_RIFT_THRESHOLD=PASS exact_size=5 no_spawn=YES no_debit=YES");

            // Reuse the already accepted production Rift as the nearby blocker.
            // A second remote chunk and FakePlayer duplicated coverage and introduced
            // a separate entity-manager fixture unrelated to this guard assertion.
            ThaumcraftAuraSavedData nearby = new ThaumcraftAuraSavedData();
            nearby.putChunk(sample, (short) 100, 0.0F, 1000.0F);
            BlockPos duplicateTrigger = new BlockPos(chunkX * 16, 0, chunkZ * 16);
            long duplicateSeed = 0x4245544132364E42L;
            RandomSource expectedDuplicateRandom = RandomSource.create(duplicateSeed);
            int duplicateX = duplicateTrigger.getX() + expectedDuplicateRandom.nextInt(16);
            int duplicateZ = duplicateTrigger.getZ() + expectedDuplicateRandom.nextInt(16);
            BlockPos duplicateCandidate = level.getHeightmapPos(
                    Heightmap.Types.MOTION_BLOCKING, new BlockPos(duplicateX, 0, duplicateZ));
            if (!FluxRiftSpawnEvents.nearbyRiftBounds(duplicateCandidate).intersects(rift.getBoundingBox())
                    || !FluxRiftSpawnEvents.hasNearbyRift(level, duplicateCandidate)) {
                throw new AssertionError("Accepted production Rift must be visible inside the BETA26 32-block nearby query");
            }
            int expectedNextRandom = expectedDuplicateRandom.nextInt();
            RandomSource actualDuplicateRandom = RandomSource.create(duplicateSeed);
            FluxRiftEntity duplicate = FluxRiftSpawnEvents.trySpawnRiftEntity(
                    level, nearby, duplicateTrigger, actualDuplicateRandom);
            int actualNextRandom = actualDuplicateRandom.nextInt();
            if (duplicate != null
                    || actualNextRandom != expectedNextRandom
                    || Math.abs(nearby.getFlux(sample) - 1000.0F) > 0.001F) {
                if (duplicate != null) {
                    duplicate.discard();
                }
                throw new AssertionError("BETA26 nearby Rift guard must reject before seed/yaw draws and Flux debit: "
                        + "duplicate=" + (duplicate != null)
                        + " nextRandom=" + actualNextRandom + " expectedNextRandom=" + expectedNextRandom
                        + " flux=" + nearby.getFlux(sample));
            }
            System.out.println("TC_GAMETEST_FLUX_RIFT_NEARBY_GUARD=PASS radius=32 no_spawn=YES no_debit=YES");
            System.out.println("TC_GAMETEST_FLUX_RIFT_SPAWN_ACCEPTED=YES");
            awaitFluxRiftStabilityDecay(
                    helper, level, riftChunk, rift, riftChunkPlayer, initialStabilityBucket, 10.0F, 130);
        });
    }

    private static void assertFluxRiftSegmentEntityEffects(ServerLevel level, FluxRiftEntity rift) {
        List<Pig> pigs = new ArrayList<>();
        List<ItemEntity> itemEntities = new ArrayList<>();
        List<LegacyFluxRiftGeometry.Point> points = rift.getGeometry();
        if (points.size() < 2) {
            throw new AssertionError("Flux Rift fixture has no adjacent geometry points");
        }

        // The production tick chooses any point except the final endpoint.
        // Place one living target and one item at every eligible point so the
        // random choice is deterministic in outcome without replacing RNG.
        for (int index = 0; index < points.size() - 1; index++) {
            LegacyFluxRiftGeometry.Point point = points.get(index);
            double x = rift.getX() + point.x();
            double y = rift.getY() + point.y();
            double z = rift.getZ() + point.z();

            Pig pig = EntityType.PIG.create(level);
            if (pig == null) {
                throw new AssertionError("Unable to create Flux Rift living-target fixture");
            }
            pig.setNoAi(true);
            pig.setNoGravity(true);
            pig.setPos(x, y - 0.45D, z);
            if (!level.addFreshEntity(pig)) {
                throw new AssertionError("Unable to register Flux Rift living-target fixture");
            }
            pigs.add(pig);

            ItemEntity item = new ItemEntity(level, x, y, z, new ItemStack(Items.DIAMOND));
            item.setNoGravity(true);
            if (!level.addFreshEntity(item)) {
                throw new AssertionError("Unable to register Flux Rift item-target fixture");
            }
            itemEntities.add(item);
        }

        // Exercise the actual production Entity.tick path and its random
        // segment selection rather than a test-only helper.
        rift.tick();

        int damagedPigs = 0;
        for (Pig pig : pigs) {
            if (pig.getHealth() < pig.getMaxHealth()) {
                damagedPigs++;
            }
            pig.discard();
        }
        int removedItems = 0;
        for (ItemEntity item : itemEntities) {
            if (item.isRemoved()) {
                removedItems++;
            }
            item.discard();
        }
        if (damagedPigs == 0 || removedItems == 0) {
            throw new AssertionError("BETA26 Flux Rift segment must damage living entities and delete item entities: damagedPigs="
                    + damagedPigs + " removedItems=" + removedItems);
        }
        System.out.println("TC_GAMETEST_FLUX_RIFT_SEGMENT_ENTITY_EFFECTS=PASS damaged=YES items=REMOVED");
    }


    /**
     * Exercises the complete registered event path: the server-tick aura
     * processor creates the transient BETA26 trigger, then the level-tick
     * subscriber consumes it and inserts the paid Rift. No event handler or
     * aura-processing helper is called directly by this test.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 160,
            required = true
    )
    public static void spawnsFluxRiftThroughRegisteredAuraAndLevelTickEvents(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_FLUX_RIFT_EVENT_BUS_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        ThaumcraftAuraSavedData aura = ThaumcraftAuraSavedData.get(level);

        int chunkX = 0;
        int chunkZ = 0;
        BlockPos sample = null;
        for (int attempt = 0; attempt < 32; attempt++) {
            int candidateX = (anchor.getX() >> 4) + 4096 + attempt * 256;
            int candidateZ = (anchor.getZ() >> 4) + 4096 + attempt * 256;
            BlockPos candidate = new BlockPos(candidateX * 16 + 8, 0, candidateZ * 16 + 8);
            if (!aura.hasChunk(candidate)) {
                chunkX = candidateX;
                chunkZ = candidateZ;
                sample = candidate;
                break;
            }
        }
        if (sample == null) {
            throw new AssertionError("Unable to find an unused persisted aura chunk for the event-bus fixture");
        }

        final int fixtureChunkX = chunkX;
        final int fixtureChunkZ = chunkZ;
        final BlockPos fixtureSample = sample;
        ChunkPos fixtureChunk = new ChunkPos(fixtureChunkX, fixtureChunkZ);
        BlockPos trigger = new BlockPos(fixtureChunkX * 16, 0, fixtureChunkZ * 16);
        if (FluxRiftSpawnEvents.hasNearbyRift(level, trigger)) {
            throw new AssertionError("Event-bus Flux Rift fixture must start without a nearby Rift");
        }

        level.getChunkSource().addRegionTicket(
                FLUX_RIFT_TEST_TICKET, fixtureChunk, 2, fixtureChunk, true);
        level.getChunk(fixtureChunkX, fixtureChunkZ);
        FakePlayer tickingPlayer = spawnChunkTickingPlayer(
                level, fixtureChunkX, fixtureChunkZ, "rift-event-bus-gametest");

        // 5040 Flux keeps the original strict probability roll above 1.0 even
        // after one normal aura update, while the source Rift size remains 122.
        aura.putChunk(fixtureSample, (short) 100, 0.0F, 5040.0F);
        level.setDayTime(level.getDayTime() + 1L);

        AtomicReference<FluxRiftEntity> spawned = new AtomicReference<>();
        AtomicReference<BlockPos> spawnAtJoin = new AtomicReference<>();
        AtomicReference<BlockPos> heightmapAtJoin = new AtomicReference<>();
        java.util.function.Consumer<EntityJoinLevelEvent> observer = event -> {
            if (event.getLevel() == level
                    && event.getEntity() instanceof FluxRiftEntity rift
                    && (rift.blockPosition().getX() >> 4) == fixtureChunkX
                    && (rift.blockPosition().getZ() >> 4) == fixtureChunkZ) {
                if (spawned.compareAndSet(null, rift)) {
                    BlockPos joinedPos = rift.blockPosition();
                    spawnAtJoin.set(joinedPos);
                    heightmapAtJoin.set(level.getHeightmapPos(
                            Heightmap.Types.MOTION_BLOCKING,
                            new BlockPos(joinedPos.getX(), 0, joinedPos.getZ())
                    ));
                }
            }
        };
        NeoForge.EVENT_BUS.addListener(observer);
        awaitFluxRiftEventBusAcceptance(
                helper, level, fixtureChunk, aura, fixtureSample,
                tickingPlayer, spawned, spawnAtJoin, heightmapAtJoin, observer, 80);
    }

    @SuppressWarnings("deprecation")
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 100
    )
    public static void samplesFiveBETA26BiomesAtY50AndPersistsAura(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        assertCrystalWorldGenQueueWaitsForCardinalNeighbors(level, anchor);
        assertCrystalWorldGenQueueDefersReentrantEnqueue(level, anchor);
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_AURA_GENERATION_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }
        assertCrystalWorldGenUsesLiveSurfaceHeightmap(level, anchor);
        // Use a fresh remote cross rather than the GameTest template chunk:
        // the production ChunkEvent.Load queue may already have populated the
        // template's aura before this test method starts.
        int chunkX = (anchor.getX() >> 4) + 256;
        int chunkZ = (anchor.getZ() >> 4) + 256;
        for (ChunkPos sampleChunk : new ChunkPos[]{
                new ChunkPos(chunkX, chunkZ),
                new ChunkPos(chunkX, chunkZ - 1),
                new ChunkPos(chunkX, chunkZ + 1),
                new ChunkPos(chunkX - 1, chunkZ),
                new ChunkPos(chunkX + 1, chunkZ)
        }) {
            level.getChunk(sampleChunk.x, sampleChunk.z);
        }
        BlockPos center = sampleCenter(chunkX, chunkZ);
        BlockPos north = center.north(16);
        BlockPos south = center.south(16);
        BlockPos west = center.west(16);
        BlockPos east = center.east(16);

        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> plains = biomes.getOrThrow(Biomes.PLAINS);
        Holder<Biome> desert = biomes.getOrThrow(Biomes.DESERT);
        Holder<Biome> forest = biomes.getOrThrow(Biomes.FOREST);
        Holder<Biome> ocean = biomes.getOrThrow(Biomes.OCEAN);
        Holder<Biome> swamp = biomes.getOrThrow(Biomes.SWAMP);

        // The fixture explicitly loads the five chunks required by the
        // production precondition. The production helper itself uses only
        // hasChunk and must not load chunks while checking that precondition.
        setBiomeLayers(level, center, plains, desert);
        setBiomeLayers(level, north, desert, desert);
        setBiomeLayers(level, south, forest, desert);
        setBiomeLayers(level, west, ocean, desert);
        setBiomeLayers(level, east, swamp, desert);

        assertLoaded(level, center);
        assertLoaded(level, north);
        assertLoaded(level, south);
        assertLoaded(level, west);
        assertLoaded(level, east);
        assertBiome(level, center, "minecraft:plains");
        assertBiome(level, north, "minecraft:desert");
        assertBiome(level, south, "minecraft:forest");
        assertBiome(level, west, "minecraft:ocean");
        assertBiome(level, east, "minecraft:swamp");

        int seaLevel = level.getSeaLevel();
        if (seaLevel < 56 || seaLevel > 83 || seaLevel == AuraGenerationLogic.SOURCE_BIOME_SAMPLE_Y) {
            throw new AssertionError("Test requires a distinct sea-level sample, got " + seaLevel);
        }
        assertBiome(level, center.atY(seaLevel), "minecraft:desert");

        System.out.println("TC_GAMETEST_AURA_SAMPLE=center biome=minecraft:plains y=50");
        System.out.println("TC_GAMETEST_AURA_SAMPLE=north biome=minecraft:desert y=50");
        System.out.println("TC_GAMETEST_AURA_SAMPLE=south biome=minecraft:forest y=50");
        System.out.println("TC_GAMETEST_AURA_SAMPLE=west biome=minecraft:ocean y=50");
        System.out.println("TC_GAMETEST_AURA_SAMPLE=east biome=minecraft:swamp y=50");
        System.out.println("TC_GAMETEST_AURA_SEALEVEL=center biome=minecraft:desert y=" + seaLevel);

        int expectedBase = AuraGenerationLogic.generatedBase(
                LegacyModernBiomeCompatibility.auraModifier("minecraft:plains"),
                LegacyModernBiomeCompatibility.auraModifier("minecraft:desert"),
                LegacyModernBiomeCompatibility.auraModifier("minecraft:forest"),
                LegacyModernBiomeCompatibility.auraModifier("minecraft:ocean"),
                LegacyModernBiomeCompatibility.auraModifier("minecraft:swamp"),
                0.0D
        );
        if (expectedBase != 181) {
            throw new AssertionError("BETA26 biome fixture changed unexpectedly: " + expectedBase);
        }

        ThaumcraftAuraSavedData aura = ThaumcraftAuraSavedData.get(level);
        if (aura.hasChunk(center)) {
            throw new AssertionError("Aura fixture chunk was already initialized before the test");
        }
        boolean initialized = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                level, aura, chunkX, chunkZ, () -> 0.0D);
        if (!initialized
                || aura.getBase(center) != expectedBase
                || aura.getVis(center) != expectedBase
                || aura.getFlux(center) != 0.0F) {
            throw new AssertionError("Five-biome aura initialization mismatch: base="
                    + aura.getBase(center) + " vis=" + aura.getVis(center)
                    + " flux=" + aura.getFlux(center));
        }
        System.out.println("TC_GAMETEST_AURA_GENERATION base=181 vis=181.0 flux=0.0");

        aura.setVis(center, 73.0F);
        aura.polluteFlux(center, 4.5F);
        AtomicInteger reentryRandomCalls = new AtomicInteger();
        boolean reinitialized = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                level, aura, chunkX, chunkZ, () -> {
                    reentryRandomCalls.incrementAndGet();
                    return -0.75D;
                });
        if (reinitialized || reentryRandomCalls.get() != 0
                || aura.getBase(center) != 181
                || aura.getVis(center) != 73.0F
                || aura.getFlux(center) != 4.5F) {
            throw new AssertionError("Existing aura was re-seeded or consumed RNG on re-entry");
        }
        System.out.println("TC_GAMETEST_AURA_REENTRY_PRESERVED=YES");
        assertDrainVisAndFluxSemantics(aura, center.offset(32, 0, 0));
        assertFluxPollutionBounds(aura, center.offset(48, 0, 0));
        assertSetVisClampsToLegacyCeiling();
        assertMoonPhaseRegeneration(level, center);
        assertVisNeighborRedistribution(level, center);
        assertFluxNeighborRedistribution(level, center);
        assertVisFluxConversion(level, center);
        assertFluxRiftTriggerQueue(level, center);

        CompoundTag serialized = aura.save(new CompoundTag(), level.registryAccess());
        ThaumcraftAuraSavedData restored = ThaumcraftAuraSavedData.load(serialized, level.registryAccess());
        if (!restored.hasChunk(center)
                || restored.getBase(center) != 181
                || restored.getVis(center) != 73.0F
                || restored.getFlux(center) != 4.5F) {
            throw new AssertionError("Aura SavedData NBT round-trip lost base/vis/flux");
        }
        System.out.println("TC_GAMETEST_AURA_SAVE_LOAD base=181 vis=73.0 flux=4.5");

        // Flush the real GameTest world's DimensionDataStorage, then discard
        // the in-memory object boundary by opening a second storage instance
        // against the same on-disk data directory.
        if (!level.dimension().equals(Level.OVERWORLD)) {
            throw new AssertionError("Disk persistence fixture requires the Overworld data directory");
        }
        var server = level.getServer();
        Path dataDirectory = server.getWorldPath(LevelResource.ROOT).resolve("data");
        Path auraFile = dataDirectory.resolve("thaumcraft_aura.dat");
        boolean dirtyBeforeSave = aura.isDirty();
        if (!dirtyBeforeSave || ThaumcraftAuraSavedData.get(level) != aura) {
            throw new AssertionError("Aura SavedData is not dirty or is not attached to this level's DimensionDataStorage"
                    + " dirty=" + dirtyBeforeSave);
        }
        System.out.println("TC_GAMETEST_AURA_DISK_DIAGNOSTIC root=" + server.getWorldPath(LevelResource.ROOT)
                + " data=" + dataDirectory + " isServerOverworld=" + (level == server.overworld())
                + " dirtyBeforeSave=" + dirtyBeforeSave);
        level.getDataStorage().save();
        // NeoForge 21.1.1 queues SavedData writes on IOUtilities' worker and clears dirty immediately.
        // Join that queue before asserting that the atomic temp-file rename reached disk.
        IOUtilities.waitUntilIOWorkerComplete();
        System.out.println("TC_GAMETEST_AURA_DISK_IO_FLUSH=COMPLETE");
        System.out.println("TC_GAMETEST_AURA_DISK_DIAGNOSTIC dirtyAfterSave=" + aura.isDirty());
        System.out.println("TC_GAMETEST_AURA_DISK_DIAGNOSTIC rootExists="
                + Files.isDirectory(server.getWorldPath(LevelResource.ROOT))
                + " dataDirectoryExists=" + Files.isDirectory(dataDirectory)
                + " auraFileExists=" + Files.isRegularFile(auraFile));
        if (Files.isDirectory(dataDirectory)) {
            try (var paths = Files.list(dataDirectory)) {
                paths.limit(50).forEach(path -> System.out.println("TC_GAMETEST_AURA_DISK_PATH=" + path));
            } catch (IOException exception) {
                throw new AssertionError("Unable to inspect the bounded aura data directory", exception);
            }
        }
        try {
            if (!Files.isRegularFile(auraFile) || Files.size(auraFile) <= 0L) {
                throw new AssertionError("DimensionDataStorage.save() did not create a non-empty thaumcraft_aura.dat"
                        + " at " + auraFile);
            }
            try (var input = Files.newInputStream(auraFile)) {
                if (input.read() != 0x1f || input.read() != 0x8b) {
                    throw new AssertionError("thaumcraft_aura.dat is not a gzip-compressed NBT file");
                }
            }
        } catch (IOException exception) {
            throw new AssertionError("Unable to inspect the physical aura SavedData file", exception);
        }
        System.out.println("TC_GAMETEST_AURA_DISK_SAVE file=thaumcraft_aura.dat bytes=" + safeFileSize(auraFile));

        DimensionDataStorage reopenedStorage = new DimensionDataStorage(
                dataDirectory.toFile(), server.getFixerUpper(), level.registryAccess());
        SavedData.Factory<ThaumcraftAuraSavedData> factory =
                new SavedData.Factory<>(ThaumcraftAuraSavedData::new, ThaumcraftAuraSavedData::load);
        ThaumcraftAuraSavedData diskRestored = reopenedStorage.computeIfAbsent(factory, "thaumcraft_aura");
        if (diskRestored == aura
                || !diskRestored.hasChunk(center)
                || diskRestored.getBase(center) != 181
                || diskRestored.getVis(center) != 73.0F
                || diskRestored.getFlux(center) != 4.5F) {
            throw new AssertionError("Fresh DimensionDataStorage did not reload physical aura state: base="
                    + diskRestored.getBase(center) + " vis=" + diskRestored.getVis(center)
                    + " flux=" + diskRestored.getFlux(center));
        }
        System.out.println("TC_GAMETEST_AURA_DISK_RELOAD base=181 vis=73.0 flux=4.5");

        AtomicInteger diskReentryRandomCalls = new AtomicInteger();
        boolean diskReinitialized = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                level, diskRestored, chunkX, chunkZ, () -> {
                    diskReentryRandomCalls.incrementAndGet();
                    return 0.75D;
                });
        if (diskReinitialized || diskReentryRandomCalls.get() != 0
                || diskRestored.getBase(center) != 181
                || diskRestored.getVis(center) != 73.0F
                || diskRestored.getFlux(center) != 4.5F) {
            throw new AssertionError("Disk-restored aura was re-seeded on production re-entry");
        }
        System.out.println("TC_GAMETEST_AURA_DISK_REENTRY_PRESERVED=YES");

        int unloadedX = chunkX + 64;
        int unloadedZ = chunkZ + 64;
        if (level.hasChunk(unloadedX, unloadedZ)) {
            throw new AssertionError("No-force-load fixture unexpectedly starts loaded");
        }
        AtomicInteger unloadedRandomCalls = new AtomicInteger();
        boolean initializedUnloaded = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                level, aura, unloadedX, unloadedZ, () -> {
                    unloadedRandomCalls.incrementAndGet();
                    return 0.0D;
                });
        if (initializedUnloaded || level.hasChunk(unloadedX, unloadedZ)
                || unloadedRandomCalls.get() != 0) {
            throw new AssertionError("Aura initialization loaded a missing chunk or consumed RNG");
        }
        System.out.println("TC_GAMETEST_AURA_NO_FORCE_LOAD=YES");
        assertDeepFrozenOceanAuraProjection(level, aura, center, chunkX, chunkZ, plains, desert);
        assertCherryGroveAuraProjection(level, aura, center, chunkX, chunkZ, plains, desert);
        System.out.println("TC_GAMETEST_AURA_GENERATION_ACCEPTED=YES");
        helper.succeed();
    }

    /**
     * 1.21 deep_frozen_ocean has no 1.12 BETA26 biome constant. Its nearest
     * source-era aura projection is FROZEN_OCEAN, not DEEP_OCEAN: the latter
     * loses the COLD and SNOWY BiomeDictionary types.
     */
    private static void assertDeepFrozenOceanAuraProjection(
            ServerLevel level,
            ThaumcraftAuraSavedData aura,
            BlockPos center,
            int chunkX,
            int chunkZ,
            Holder<Biome> plains,
            Holder<Biome> desert
    ) {
        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> deepFrozenOcean = biomes.getOrThrow(Biomes.DEEP_FROZEN_OCEAN);
        ThaumcraftAuraSavedData.AuraChunk previous = aura.getChunk(center);
        if (previous == null) {
            throw new AssertionError("Deep-frozen projection fixture requires the persisted aura record");
        }

        try {
            setBiomeLayers(level, center, deepFrozenOcean, desert);
            assertBiome(level, center, "minecraft:deep_frozen_ocean");
            if (!"FROZEN_OCEAN".equals(
                    LegacyModernBiomeCompatibility.originalConstant("minecraft:deep_frozen_ocean"))) {
                throw new AssertionError("Deep-frozen ocean lost the BETA26 frozen-ocean type projection");
            }

            int expectedBase = AuraGenerationLogic.generatedBase(
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:deep_frozen_ocean"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:desert"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:forest"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:ocean"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:swamp"),
                    0.0D
            );
            if (expectedBase != 180) {
                throw new AssertionError("Unexpected BETA26 deep-frozen five-biome base: " + expectedBase);
            }

            aura.removeChunkForGameTest(center);
            boolean initialized = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                    level, aura, chunkX, chunkZ, () -> 0.0D);
            if (!initialized
                    || aura.getBase(center) != expectedBase
                    || aura.getVis(center) != expectedBase
                    || aura.getFlux(center) != 0.0F) {
                throw new AssertionError("Production deep-frozen aura projection mismatch: initialized="
                        + initialized + " base=" + aura.getBase(center)
                        + " vis=" + aura.getVis(center) + " flux=" + aura.getFlux(center));
            }
            System.out.println(
                    "TC_GAMETEST_AURA_DEEP_FROZEN_OCEAN_PROJECTION=PASS source=FROZEN_OCEAN base=180");
        } finally {
            // Restore the original persisted fixture so this extra projection
            // assertion cannot perturb later aura simulation or restart tests.
            aura.removeChunkForGameTest(center);
            aura.putChunk(center, previous.base(), previous.vis(), previous.flux());
            setBiomeLayers(level, center, plains, desert);
        }
    }

    /**
     * Cherry Grove is a modern mountain-slope/plateau forest with no BETA26
     * biome constant. Project it to the nearest source-era mountain forest:
     * EXTREME_HILLS_WITH_TREES (MOUNTAIN + FOREST + SPARSE), not the generic
     * 0.5 unknown-biome fallback.
     */
    private static void assertCherryGroveAuraProjection(
            ServerLevel level,
            ThaumcraftAuraSavedData aura,
            BlockPos center,
            int chunkX,
            int chunkZ,
            Holder<Biome> plains,
            Holder<Biome> desert
    ) {
        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> cherryGrove = biomes.getOrThrow(Biomes.CHERRY_GROVE);
        ThaumcraftAuraSavedData.AuraChunk previous = aura.getChunk(center);
        if (previous == null) {
            throw new AssertionError("Cherry Grove projection fixture requires the persisted aura record");
        }

        try {
            setBiomeLayers(level, center, cherryGrove, desert);
            assertBiome(level, center, "minecraft:cherry_grove");
            if (!"EXTREME_HILLS_WITH_TREES".equals(
                    LegacyModernBiomeCompatibility.originalConstant("minecraft:cherry_grove"))) {
                throw new AssertionError("Cherry Grove lost the BETA26 mountain-forest projection");
            }

            int expectedBase = AuraGenerationLogic.generatedBase(
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:cherry_grove"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:desert"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:forest"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:ocean"),
                    LegacyModernBiomeCompatibility.auraModifier("minecraft:swamp"),
                    0.0D
            );
            if (expectedBase != 184) {
                throw new AssertionError("Unexpected BETA26 Cherry Grove five-biome base: " + expectedBase);
            }

            aura.removeChunkForGameTest(center);
            boolean initialized = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                    level, aura, chunkX, chunkZ, () -> 0.0D);
            if (!initialized
                    || aura.getBase(center) != expectedBase
                    || aura.getVis(center) != expectedBase
                    || aura.getFlux(center) != 0.0F) {
                throw new AssertionError("Production Cherry Grove aura projection mismatch: initialized="
                        + initialized + " base=" + aura.getBase(center)
                        + " vis=" + aura.getVis(center) + " flux=" + aura.getFlux(center));
            }
            System.out.println(
                    "TC_GAMETEST_AURA_CHERRY_GROVE_PROJECTION=PASS source=EXTREME_HILLS_WITH_TREES base=184");
        } finally {
            aura.removeChunkForGameTest(center);
            aura.putChunk(center, previous.base(), previous.vis(), previous.flux());
            setBiomeLayers(level, center, plains, desert);
        }
    }

    @SuppressWarnings("deprecation")
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80
    )
    public static void auraSurvivesColdServerRestart(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (!level.dimension().equals(Level.OVERWORLD)) {
            throw new AssertionError("Cold-restart fixture requires the Overworld");
        }

        String phase = System.getenv("TC_AURA_COLD_RESTART_PHASE");
        String markerValue = System.getenv("TC_AURA_COLD_RESTART_MARKER");
        if (phase == null || markerValue == null || markerValue.isBlank()) {
            throw new AssertionError("Cold-restart phase and marker environment are required");
        }
        Path marker = Path.of(markerValue);
        long currentPid = ProcessHandle.current().pid();

        if ("write".equals(phase)) {
            if (Files.exists(marker)) {
                throw new AssertionError("Cold-restart marker must be absent before the write process");
            }
            BlockPos persistentChunk = new BlockPos(64_008, 50, 64_008);
            ThaumcraftAuraSavedData aura = ThaumcraftAuraSavedData.get(level);
            if (aura.hasChunk(persistentChunk)) {
                throw new AssertionError("Cold-restart fixture chunk already contains aura data");
            }
            aura.putChunk(persistentChunk, (short) 137, 91.25F, 12.5F);

            // Persist a genuinely deferred new-chunk request: its center is loaded,
            // but at least one cardinal support chunk is not. The second JVM must
            // restore this request without relying on ChunkEvent.Load firing again.
            ChunkPos pendingCrystalChunk = findCrystalWorldgenColdRestartChunk(
                    level, helper.absolutePos(new BlockPos(8, 2, 8)));
            CrystalClusterWorldGen.PENDING.enqueue(
                    new CrystalClusterWorldGen.Pending(level, pendingCrystalChunk));
            CrystalClusterWorldGen.savePending(level.getServer());
            ThaumcraftCrystalWorldGenSavedData crystalWorldgen =
                    ThaumcraftCrystalWorldGenSavedData.getIfPresent(level.getServer());
            if (crystalWorldgen == null
                    || !crystalWorldgen.contains(level.dimension(), pendingCrystalChunk)
                    || level.getChunkSource().getChunkNow(pendingCrystalChunk.x - 1, pendingCrystalChunk.z) != null) {
                throw new AssertionError("Cold-restart fixture did not persist a deferred crystal request");
            }

            level.getDataStorage().save();
            IOUtilities.waitUntilIOWorkerComplete();

            Path auraFile = level.getServer().getWorldPath(LevelResource.ROOT)
                    .resolve("data").resolve("thaumcraft_aura.dat");
            Path crystalWorldgenFile = level.getServer().getWorldPath(LevelResource.ROOT)
                    .resolve("data").resolve("thaumcraft_crystal_worldgen.dat");
            try {
                if (!Files.isRegularFile(auraFile) || Files.size(auraFile) <= 0L) {
                    throw new AssertionError("Cold-restart write did not flush thaumcraft_aura.dat");
                }
                if (!Files.isRegularFile(crystalWorldgenFile) || Files.size(crystalWorldgenFile) <= 0L) {
                    throw new AssertionError("Cold-restart write did not flush thaumcraft_crystal_worldgen.dat");
                }
                if (marker.getParent() != null) {
                    Files.createDirectories(marker.getParent());
                }
                Files.writeString(marker, currentPid + "\n" + level.getSeed() + "\n"
                        + persistentChunk.getX() + "\n" + persistentChunk.getZ() + "\n"
                        + pendingCrystalChunk.x + "\n" + pendingCrystalChunk.z + "\n");
            } catch (IOException exception) {
                throw new AssertionError("Unable to persist cold-restart marker", exception);
            }
            System.out.println("TC_GAMETEST_AURA_COLD_RESTART_WRITE pid=" + currentPid
                    + " seed=" + level.getSeed()
                    + " x=" + persistentChunk.getX() + " z=" + persistentChunk.getZ()
                    + " base=137 vis=91.25 flux=12.5");
            System.out.println("TC_GAMETEST_CRYSTAL_WORLDGEN_COLD_RESTART_WRITE=PASS "
                    + "dimension=" + level.dimension().location()
                    + " chunk=" + pendingCrystalChunk.x + "," + pendingCrystalChunk.z
                    + " center_loaded=YES west_unloaded=YES persisted=YES");
        } else if ("read".equals(phase)) {
            if (!Files.isRegularFile(marker)) {
                throw new AssertionError("Cold-restart marker from the first process is missing");
            }
            try {
                var lines = Files.readAllLines(marker);
                if (lines.size() != 6) {
                    throw new AssertionError("Cold-restart marker must contain PID, seed, aura X/Z and crystal X/Z");
                }
                long previousPid = Long.parseLong(lines.get(0));
                long previousSeed = Long.parseLong(lines.get(1));
                int x = Integer.parseInt(lines.get(2));
                int z = Integer.parseInt(lines.get(3));
                int pendingCrystalX = Integer.parseInt(lines.get(4));
                int pendingCrystalZ = Integer.parseInt(lines.get(5));
                if (previousPid <= 0L || previousPid == currentPid) {
                    throw new AssertionError("Cold-restart phase did not use a distinct JVM process");
                }
                if (ProcessHandle.of(previousPid).map(ProcessHandle::isAlive).orElse(false)) {
                    throw new AssertionError("First GameTest JVM is still alive during the reload phase");
                }
                if (level.getSeed() != previousSeed) {
                    throw new AssertionError("Second process opened a different world seed: expected "
                            + previousSeed + " but got " + level.getSeed());
                }

                BlockPos persistentChunk = new BlockPos(x, 50, z);
                ThaumcraftAuraSavedData aura = ThaumcraftAuraSavedData.get(level);
                if (!aura.hasChunk(persistentChunk)
                        || aura.getBase(persistentChunk) != 137
                        || aura.getVis(persistentChunk) != 91.25F
                        || aura.getFlux(persistentChunk) != 12.5F) {
                    throw new AssertionError("New server process did not restore aura SavedData: base="
                            + aura.getBase(persistentChunk) + " vis=" + aura.getVis(persistentChunk)
                            + " flux=" + aura.getFlux(persistentChunk));
                }
                System.out.println("TC_GAMETEST_AURA_COLD_RESTART_RESTORED pid=" + currentPid
                        + " previousPid=" + previousPid + " seed=" + previousSeed
                        + " base=137 vis=91.25 flux=12.5");
                assertPersistedAuraSurvivesChunkLoad(level, persistentChunk);
                assertPersistedCrystalWorldgenPending(level, new ChunkPos(pendingCrystalX, pendingCrystalZ));
            } catch (IOException exception) {
                throw new AssertionError("Unable to read cold-restart marker", exception);
            }
        } else {
            throw new AssertionError("Unknown cold-restart phase: " + phase);
        }

        helper.succeed();
    }

    private static void assertMoonPhaseRegeneration(ServerLevel level, BlockPos loadedPos) {
        int chunkX = loadedPos.getX() >> 4;
        int chunkZ = loadedPos.getZ() >> 4;
        if (!level.hasChunk(chunkX, chunkZ)) {
            throw new AssertionError("Moon-phase fixture chunk must already be loaded");
        }

        float[] phaseVis = {0.25F, 0.15F, 0.10F, 0.05F, 0.00F, 0.05F, 0.10F, 0.15F};
        float[] phaseMax = {1.15F, 1.05F, 1.00F, 0.95F, 0.85F, 0.95F, 1.00F, 1.05F};
        ThaumcraftAuraSavedData isolated = new ThaumcraftAuraSavedData();

        for (int phase = 0; phase < 8; phase++) {
            isolated.putChunk(loadedPos, (short) 100, 0.0F, 0.0F);
            int changed = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, isolated, phase);
            float expected = phaseVis[phase];
            int expectedChanges = expected > 0.0F ? 1 : 0;
            if (changed != expectedChanges || Math.abs(isolated.getVis(loadedPos) - expected) > 0.00001F
                    || isolated.getBase(loadedPos) != 100 || isolated.getFlux(loadedPos) != 0.0F) {
                throw new AssertionError("BETA26 moon phase " + phase + " recovery mismatch: changed="
                        + changed + " base=" + isolated.getBase(loadedPos) + " vis=" + isolated.getVis(loadedPos)
                        + " flux=" + isolated.getFlux(loadedPos));
            }
        }

        // phaseMax controls the recovery ceiling, not only the increment.
        for (int phase = 0; phase < 8; phase++) {
            isolated.putChunk(loadedPos, (short) 100, 100.5F, 0.0F);
            int changed = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, isolated, phase);
            float expected = 100.5F;
            float target = 100.0F * phaseMax[phase];
            if (expected < target && phaseVis[phase] > 0.0F) {
                expected += Math.min(target - expected, phaseVis[phase]);
            }
            int expectedChanges = expected > 100.5F ? 1 : 0;
            if (changed != expectedChanges || Math.abs(isolated.getVis(loadedPos) - expected) > 0.0001F) {
                throw new AssertionError("BETA26 moon phase " + phase + " ceiling mismatch: changed="
                        + changed + " expectedVis=" + expected + " actualVis=" + isolated.getVis(loadedPos));
            }
        }

        isolated.putChunk(loadedPos, (short) 100, 100.5F, 0.25F);
        int fluxChanged = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, isolated, 0);
        if (fluxChanged != 1 || Math.abs(isolated.getVis(loadedPos) - 100.75F) > 0.0001F
                || isolated.getFlux(loadedPos) != 0.25F) {
            throw new AssertionError("Vis recovery must account for total Vis+Flux and preserve Flux");
        }

        // Valid BETA26 base is at most 500, so the full-moon recovery target is at most 575.
        // A record already above that target must not be changed by the recovery branch.
        isolated.putChunk(loadedPos, (short) 500, 32_765.9F, 0.0F);
        int aboveTarget = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, isolated, 0);
        if (aboveTarget != 0 || Math.abs(isolated.getVis(loadedPos) - 32_765.9F) > 0.001F) {
            throw new AssertionError("Moon-phase recovery changed a chunk already above its phase target");
        }

        // At the valid maximum base, recovery stops exactly at the phase target (575 Vis).
        isolated.putChunk(loadedPos, (short) 500, 574.9F, 0.0F);
        int nearTarget = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, isolated, 0);
        if (nearTarget != 1 || Math.abs(isolated.getVis(loadedPos) - 575.0F) > 0.001F) {
            throw new AssertionError("Moon-phase recovery overshot the valid maximum-base target");
        }

        int farChunkX = chunkX + 10_000;
        int farChunkZ = chunkZ + 10_000;
        BlockPos unloadedPos = new BlockPos(farChunkX * 16 + 8, 50, farChunkZ * 16 + 8);
        if (level.hasChunk(farChunkX, farChunkZ)) {
            throw new AssertionError("Distant moon-phase fixture unexpectedly starts loaded");
        }

        ThaumcraftAuraSavedData unloadedOnly = new ThaumcraftAuraSavedData();
        unloadedOnly.putChunk(unloadedPos, (short) 100, 0.0F, 0.0F);
        int unloadedChanges = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, unloadedOnly, 0);
        if (unloadedChanges != 0 || level.hasChunk(farChunkX, farChunkZ)
                || unloadedOnly.getVis(unloadedPos) != 0.0F) {
            throw new AssertionError("Moon-phase recovery loaded or modified an unloaded chunk");
        }

        ThaumcraftAuraSavedData mixed = new ThaumcraftAuraSavedData();
        mixed.putChunk(loadedPos, (short) 100, 0.0F, 0.0F);
        mixed.putChunk(unloadedPos, (short) 100, 0.0F, 0.0F);
        int mixedChanges = ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, mixed, 0);
        if (mixedChanges != 1 || Math.abs(mixed.getVis(loadedPos) - 0.25F) > 0.00001F
                || mixed.getVis(unloadedPos) != 0.0F || level.hasChunk(farChunkX, farChunkZ)) {
            throw new AssertionError("Loaded-only aura recovery did not isolate the distant unloaded record");
        }

        ThaumcraftAuraSavedData wrapped = new ThaumcraftAuraSavedData();
        wrapped.putChunk(loadedPos, (short) 100, 0.0F, 0.0F);
        ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, wrapped, -1);
        if (Math.abs(wrapped.getVis(loadedPos) - 0.15F) > 0.00001F) {
            throw new AssertionError("Negative moon phase must wrap to BETA26 phase 7");
        }
        wrapped.putChunk(loadedPos, (short) 100, 0.0F, 0.0F);
        ThaumcraftAuraWorldEvents.regenerateLoadedAuraChunks(level, wrapped, 8);
        if (Math.abs(wrapped.getVis(loadedPos) - 0.25F) > 0.00001F) {
            throw new AssertionError("Moon phase 8 must wrap to BETA26 phase 0");
        }

        // BETA26 AuraThread only processes aura when world time changes;
        // the 20-server-tick gate is the modern scheduler approximation.
        if (ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTime(0L, 0L)
                || !ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTime(0L, 1L)
                || ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTime(1L, 1L)
                || !ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTime(1L, 0L)) {
            throw new AssertionError("Aura recovery must follow BETA26 lastWorldTime gating");
        }
        if (!ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTick(0L)
                || ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTick(1L)
                || ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTick(19L)
                || !ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTick(20L)
                || ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTick(21L)
                || !ThaumcraftAuraWorldEvents.shouldProcessAuraWorldTick(40L)) {
            throw new AssertionError("Aura scheduler must retain its one-second server-tick throttle");
        }
        System.out.println("TC_GAMETEST_AURA_WORLD_TIME_GATE=PASS frozen=0 advanced=1 reverse=1");
        System.out.println("TC_GAMETEST_AURA_SERVER_TICK_GATE=PASS ticks=0,20,40 interval=20");
        System.out.println("TC_GAMETEST_AURA_MOON_PHASE_REGEN=PASS phases=8 loaded=1 unloaded=0");
    }

    private static void assertVisNeighborRedistribution(ServerLevel level, BlockPos loadedPos) {
        int chunkX = loadedPos.getX() >> 4;
        int chunkZ = loadedPos.getZ() >> 4;
        BlockPos source = sampleCenter(chunkX, chunkZ);
        BlockPos north = sampleCenter(chunkX, chunkZ - 1);
        BlockPos south = sampleCenter(chunkX, chunkZ + 1);
        BlockPos west = sampleCenter(chunkX - 1, chunkZ);
        BlockPos east = sampleCenter(chunkX + 1, chunkZ);

        ThaumcraftAuraSavedData selected = new ThaumcraftAuraSavedData();
        selected.putChunk(source, (short) 100, 10.0F, 0.0F);
        selected.putChunk(north, (short) 100, 5.0F, 0.0F);
        selected.putChunk(south, (short) 100, 2.0F, 0.0F);
        selected.putChunk(west, (short) 100, 3.0F, 0.0F);
        selected.putChunk(east, (short) 100, 1.0F, 0.0F);
        float beforeTotal = selected.getVis(source) + selected.getVis(north)
                + selected.getVis(south) + selected.getVis(west) + selected.getVis(east);
        if (!selected.redistributeVisFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || selected.getVis(source) != 9.0F
                || selected.getVis(east) != 2.0F
                || selected.getVis(north) != 5.0F
                || selected.getVis(south) != 2.0F
                || selected.getVis(west) != 3.0F) {
            throw new AssertionError("BETA26 aura flow must select the lowest eligible neighbor and cap one transfer at 1 Vis");
        }
        float afterTotal = selected.getVis(source) + selected.getVis(north)
                + selected.getVis(south) + selected.getVis(west) + selected.getVis(east);
        if (beforeTotal != afterTotal) {
            throw new AssertionError("BETA26 neighbor Vis transfer must conserve total Vis");
        }

        ThaumcraftAuraSavedData threshold = new ThaumcraftAuraSavedData();
        threshold.putChunk(source, (short) 100, 10.0F, 0.0F);
        threshold.putChunk(east, (short) 100, 7.5F, 0.0F);
        if (threshold.redistributeVisFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || threshold.getVis(source) != 10.0F || threshold.getVis(east) != 7.5F) {
            throw new AssertionError("BETA26 neighbor flow threshold is strict: neighborVis/currentVis must be below 0.75");
        }

        ThaumcraftAuraSavedData partial = new ThaumcraftAuraSavedData();
        partial.putChunk(source, (short) 100, 1.0F, 0.0F);
        partial.putChunk(east, (short) 100, 0.5F, 0.0F);
        if (!partial.redistributeVisFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || partial.getVis(source) != 0.5F || partial.getVis(east) != 1.0F) {
            throw new AssertionError("BETA26 neighbor flow must equalize a sub-unit difference without over-transferring");
        }

        ThaumcraftAuraSavedData capacity = new ThaumcraftAuraSavedData();
        capacity.putChunk(source, (short) 100, 10.0F, 0.0F);
        capacity.putChunk(east, (short) 100, 100.0F, 15.0F);
        if (capacity.redistributeVisFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || capacity.getVis(source) != 10.0F || capacity.getVis(east) != 100.0F
                || capacity.getFlux(east) != 15.0F) {
            throw new AssertionError("A neighbor at its Vis+Flux phase ceiling must not receive Vis");
        }

        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null
                || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) == null) {
            throw new AssertionError("Loaded Vis-flow fixture requires its source and east chunks to be loaded");
        }
        ThaumcraftAuraSavedData runtime = new ThaumcraftAuraSavedData();
        runtime.putChunk(source, (short) 100, 10.0F, 0.0F);
        runtime.putChunk(east, (short) 100, 0.0F, 0.0F);
        int runtimeChanges = runtime.processAuraChunks(level, 0, bound -> 0, () -> 1.0D);
        if (runtimeChanges != 3
                || Math.abs(runtime.getVis(source) - 9.25F) > 0.0001F
                || Math.abs(runtime.getVis(east) - 1.25F) > 0.0001F) {
            throw new AssertionError("Production aura pass must run Vis transfer before loaded moon recovery: changes="
                    + runtimeChanges + " source=" + runtime.getVis(source) + " neighbor=" + runtime.getVis(east));
        }

        int farX = chunkX + 64;
        int farZ = chunkZ + 64;
        if (level.getChunkSource().getChunkNow(farX, farZ) != null
                || level.getChunkSource().getChunkNow(farX + 1, farZ) != null) {
            throw new AssertionError("Unloaded neighbor-flow fixture unexpectedly starts loaded");
        }
        BlockPos farSource = sampleCenter(farX, farZ);
        BlockPos farEast = sampleCenter(farX + 1, farZ);
        ThaumcraftAuraSavedData unloaded = new ThaumcraftAuraSavedData();
        unloaded.putChunk(farSource, (short) 100, 10.0F, 0.0F);
        unloaded.putChunk(farEast, (short) 100, 0.0F, 0.0F);
        AtomicInteger unloadedShuffleCalls = new AtomicInteger();
        AtomicInteger unloadedFloatCalls = new AtomicInteger();
        int unloadedChanges = unloaded.processAuraChunks(level, 0, bound -> {
            unloadedShuffleCalls.incrementAndGet();
            return 0;
        }, () -> {
            unloadedFloatCalls.incrementAndGet();
            return 1.0D;
        });
        if (unloadedChanges != 0
                || unloaded.getVis(farSource) != 10.0F
                || unloaded.getVis(farEast) != 0.0F
                || unloadedShuffleCalls.get() != 0
                || unloadedFloatCalls.get() != 0
                || level.getChunkSource().getChunkNow(farX, farZ) != null
                || level.getChunkSource().getChunkNow(farX + 1, farZ) != null) {
            throw new AssertionError("BETA26 loaded-aura cache must skip both unloaded Vis-flow records without RNG or force-load");
        }

        ThaumcraftAuraSavedData loadedSourceUnloadedTarget = new ThaumcraftAuraSavedData();
        loadedSourceUnloadedTarget.putChunk(source, (short) 100, 10.0F, 0.0F);
        loadedSourceUnloadedTarget.putChunk(farEast, (short) 100, 0.0F, 0.0F);
        int loadedToUnloadedChanges = loadedSourceUnloadedTarget.processAuraChunks(
                level, 0, bound -> 0, () -> 1.0D);
        if (loadedToUnloadedChanges != 1
                || Math.abs(loadedSourceUnloadedTarget.getVis(source) - 10.25F) > 0.00001F
                || loadedSourceUnloadedTarget.getVis(farEast) != 0.0F
                || level.getChunkSource().getChunkNow(farX + 1, farZ) != null) {
            throw new AssertionError("A loaded Vis source must not transfer into a persisted but unloaded neighbor");
        }

        System.out.println("TC_GAMETEST_AURA_VIS_NEIGHBOR=PASS lowest=2.0 transfer=1.0 conserved=YES threshold=0.75 ceiling=115 unloaded=skipped loaded_source_unloaded_target=skipped no_force_load=YES");
    }

    private static void assertFluxNeighborRedistribution(ServerLevel level, BlockPos loadedPos) {
        int chunkX = loadedPos.getX() >> 4;
        int chunkZ = loadedPos.getZ() >> 4;
        BlockPos source = sampleCenter(chunkX, chunkZ);
        BlockPos north = sampleCenter(chunkX, chunkZ - 1);
        BlockPos south = sampleCenter(chunkX, chunkZ + 1);
        BlockPos west = sampleCenter(chunkX - 1, chunkZ);
        BlockPos east = sampleCenter(chunkX + 1, chunkZ);

        ThaumcraftAuraSavedData selected = new ThaumcraftAuraSavedData();
        selected.putChunk(source, (short) 100, 10.0F, 20.0F);
        selected.putChunk(north, (short) 100, 10.0F, 12.0F);
        selected.putChunk(south, (short) 100, 10.0F, 2.0F);
        selected.putChunk(west, (short) 100, 10.0F, 3.0F);
        selected.putChunk(east, (short) 100, 10.0F, 1.0F);
        float beforeTotal = selected.getFlux(source) + selected.getFlux(north)
                + selected.getFlux(south) + selected.getFlux(west) + selected.getFlux(east);
        if (!selected.redistributeFluxFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || selected.getFlux(source) != 19.0F
                || selected.getFlux(east) != 2.0F
                || selected.getFlux(north) != 12.0F
                || selected.getFlux(south) != 2.0F
                || selected.getFlux(west) != 3.0F) {
            throw new AssertionError("BETA26 Flux flow must select the lowest-Flux neighbor and cap one transfer at 1");
        }
        float afterTotal = selected.getFlux(source) + selected.getFlux(north)
                + selected.getFlux(south) + selected.getFlux(west) + selected.getFlux(east);
        if (beforeTotal != afterTotal) {
            throw new AssertionError("BETA26 neighbor Flux transfer must conserve total Flux");
        }

        ThaumcraftAuraSavedData sourceThreshold = new ThaumcraftAuraSavedData();
        sourceThreshold.putChunk(source, (short) 100, 10.0F, 10.0F);
        sourceThreshold.putChunk(east, (short) 100, 10.0F, 0.0F);
        if (sourceThreshold.redistributeFluxFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || sourceThreshold.getFlux(source) != 10.0F
                || sourceThreshold.getFlux(east) != 0.0F) {
            throw new AssertionError("BETA26 Flux source threshold is strict: currentFlux must exceed max(5, base/10)");
        }

        ThaumcraftAuraSavedData ratioThreshold = new ThaumcraftAuraSavedData();
        ratioThreshold.putChunk(source, (short) 100, 10.0F, 17.5F);
        ratioThreshold.putChunk(east, (short) 100, 10.0F, 10.0F);
        if (ratioThreshold.redistributeFluxFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || ratioThreshold.getFlux(source) != 17.5F
                || ratioThreshold.getFlux(east) != 10.0F) {
            throw new AssertionError("BETA26 Flux neighbor ratio is strict: lowestFlux must be below currentFlux/1.75");
        }

        ThaumcraftAuraSavedData noVisCeiling = new ThaumcraftAuraSavedData();
        noVisCeiling.putChunk(source, (short) 100, 10.0F, 20.0F);
        noVisCeiling.putChunk(north, (short) 100, 10.0F, 5.0F);
        noVisCeiling.putChunk(south, (short) 100, 10.0F, 6.0F);
        noVisCeiling.putChunk(west, (short) 100, 10.0F, 7.0F);
        noVisCeiling.putChunk(east, (short) 10, 10.0F, 4.0F);
        if (!noVisCeiling.redistributeFluxFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || noVisCeiling.getFlux(source) != 19.0F
                || noVisCeiling.getFlux(east) != 5.0F) {
            throw new AssertionError("BETA26 Flux target selection must not apply the Vis+Flux phase ceiling");
        }

        ThaumcraftAuraSavedData upperClamp = new ThaumcraftAuraSavedData();
        upperClamp.putChunk(source, (short) 100, 10.0F, 40_000.0F);
        upperClamp.putChunk(east, (short) 100, 10.0F, 0.0F);
        if (!upperClamp.redistributeFluxFromChunk(chunkX, chunkZ, 1.15F, bound -> 0)
                || upperClamp.getFlux(source) != 32_766.0F
                || upperClamp.getFlux(east) != 1.0F) {
            throw new AssertionError("BETA26 AuraChunk.setFlux clamps both transfer endpoints to [0, 32766]");
        }

        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null
                || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) == null) {
            throw new AssertionError("Loaded Flux-flow fixture requires its source and east chunks to be loaded");
        }
        ThaumcraftAuraSavedData runtime = new ThaumcraftAuraSavedData();
        runtime.putChunk(source, (short) 100, 10.0F, 20.0F);
        runtime.putChunk(east, (short) 100, 0.0F, 0.0F);
        AtomicInteger runtimeShuffleCalls = new AtomicInteger();
        int runtimeChanges = runtime.processAuraChunks(level, 0, bound -> {
            runtimeShuffleCalls.incrementAndGet();
            return 0;
        }, () -> 1.0D);
        if (runtimeChanges != 4 || runtimeShuffleCalls.get() != 6
                || Math.abs(runtime.getVis(source) - 9.25F) > 0.0001F
                || Math.abs(runtime.getVis(east) - 1.25F) > 0.0001F
                || runtime.getFlux(source) != 19.0F
                || runtime.getFlux(east) != 1.0F) {
            throw new AssertionError("Production aura pass must share one direction shuffle, transfer Vis+Flux, then recover loaded chunks: changes="
                    + runtimeChanges + " shuffleCalls=" + runtimeShuffleCalls.get()
                    + " sourceVis=" + runtime.getVis(source)
                    + " neighborVis=" + runtime.getVis(east)
                    + " sourceFlux=" + runtime.getFlux(source)
                    + " neighborFlux=" + runtime.getFlux(east));
        }

        int farX = chunkX + 80;
        int farZ = chunkZ + 80;
        if (level.getChunkSource().getChunkNow(farX, farZ) != null
                || level.getChunkSource().getChunkNow(farX + 1, farZ) != null) {
            throw new AssertionError("Unloaded Flux-flow fixture unexpectedly starts loaded");
        }
        BlockPos farSource = sampleCenter(farX, farZ);
        BlockPos farEast = sampleCenter(farX + 1, farZ);
        ThaumcraftAuraSavedData unloaded = new ThaumcraftAuraSavedData();
        unloaded.putChunk(farSource, (short) 100, 10.0F, 20.0F);
        unloaded.putChunk(farEast, (short) 100, 10.0F, 0.0F);
        AtomicInteger unloadedShuffleCalls = new AtomicInteger();
        AtomicInteger unloadedFloatCalls = new AtomicInteger();
        int unloadedChanges = unloaded.processAuraChunks(level, 0, bound -> {
            unloadedShuffleCalls.incrementAndGet();
            return 0;
        }, () -> {
            unloadedFloatCalls.incrementAndGet();
            return 1.0D;
        });
        if (unloadedChanges != 0
                || unloaded.getVis(farSource) != 10.0F
                || unloaded.getFlux(farSource) != 20.0F
                || unloaded.getFlux(farEast) != 0.0F
                || unloadedShuffleCalls.get() != 0
                || unloadedFloatCalls.get() != 0
                || level.getChunkSource().getChunkNow(farX, farZ) != null
                || level.getChunkSource().getChunkNow(farX + 1, farZ) != null) {
            throw new AssertionError("BETA26 loaded-aura cache must skip both unloaded Flux-flow records without RNG or force-load");
        }

        ThaumcraftAuraSavedData loadedSourceUnloadedTarget = new ThaumcraftAuraSavedData();
        loadedSourceUnloadedTarget.putChunk(source, (short) 100, 10.0F, 20.0F);
        loadedSourceUnloadedTarget.putChunk(farEast, (short) 100, 10.0F, 0.0F);
        int loadedToUnloadedChanges = loadedSourceUnloadedTarget.processAuraChunks(
                level, 0, bound -> 0, () -> 1.0D);
        if (loadedToUnloadedChanges != 1
                || Math.abs(loadedSourceUnloadedTarget.getVis(source) - 10.25F) > 0.00001F
                || loadedSourceUnloadedTarget.getFlux(source) != 20.0F
                || loadedSourceUnloadedTarget.getFlux(farEast) != 0.0F
                || level.getChunkSource().getChunkNow(farX + 1, farZ) != null) {
            throw new AssertionError("A loaded Flux source must not transfer into a persisted but unloaded neighbor");
        }

        System.out.println("TC_GAMETEST_AURA_FLUX_NEIGHBOR=PASS lowest=1.0 transfer=1.0 conserved=YES sourceThreshold=10 ratio=1.75 no_phase_ceiling=YES unloaded=skipped loaded_source_unloaded_target=skipped no_force_load=YES");
    }

    private static void assertVisFluxConversion(ServerLevel level, BlockPos loadedPos) {
        int chunkX = loadedPos.getX() >> 4;
        int chunkZ = loadedPos.getZ() >> 4;
        BlockPos source = sampleCenter(chunkX, chunkZ);
        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
            throw new AssertionError("Vis-to-Flux conversion fixture chunk must be loaded");
        }

        ThaumcraftAuraSavedData highVis = new ThaumcraftAuraSavedData();
        highVis.putChunk(source, (short) 100, 110.0F, 1.0F);
        AtomicInteger shuffleCalls = new AtomicInteger();
        AtomicInteger floatCalls = new AtomicInteger();
        StringBuilder randomOrder = new StringBuilder();
        int highChanges = highVis.processAuraChunks(level, 4, bound -> {
            shuffleCalls.incrementAndGet();
            randomOrder.append('I').append(bound).append(';');
            return 0;
        }, () -> {
            floatCalls.incrementAndGet();
            randomOrder.append("F;");
            return 0.099D;
        });
        if (highChanges != 1
                || highVis.getVis(source) != 109.75F
                || highVis.getFlux(source) != 1.25F
                || highVis.getVis(source) + highVis.getFlux(source) != 111.0F
                || shuffleCalls.get() != 3
                || floatCalls.get() != 1
                || !"I4;I3;I2;F;".contentEquals(randomOrder)) {
            throw new AssertionError("BETA26 high-Vis conversion must conserve Vis+Flux and draw after the single direction shuffle: "
                    + "changes=" + highChanges + " vis=" + highVis.getVis(source)
                    + " flux=" + highVis.getFlux(source) + " order=" + randomOrder);
        }

        ThaumcraftAuraSavedData highChanceBoundary = new ThaumcraftAuraSavedData();
        highChanceBoundary.putChunk(source, (short) 100, 110.0F, 1.0F);
        AtomicInteger highBoundaryCalls = new AtomicInteger();
        if (highChanceBoundary.processAuraChunks(level, 4, bound -> 0, () -> {
                    highBoundaryCalls.incrementAndGet();
                    return 0.1D;
                }) != 0
                || highChanceBoundary.getVis(source) != 110.0F
                || highChanceBoundary.getFlux(source) != 1.0F
                || highBoundaryCalls.get() != 1) {
            throw new AssertionError("BETA26 high-Vis conversion probability must use strict nextFloat < 0.1");
        }

        ThaumcraftAuraSavedData highVisThreshold = new ThaumcraftAuraSavedData();
        highVisThreshold.putChunk(source, (short) 100, 106.25F, 0.0F);
        AtomicInteger highThresholdCalls = new AtomicInteger();
        if (highVisThreshold.processAuraChunks(level, 4, bound -> 0, () -> {
                    highThresholdCalls.incrementAndGet();
                    return 0.0D;
                }) != 0
                || highVisThreshold.getVis(source) != 106.25F
                || highThresholdCalls.get() != 0) {
            throw new AssertionError("BETA26 high-Vis threshold must be strict: currentVis > base * 1.25");
        }

        float[] expectedPhaseFlux = {0.0F, 0.10F, 0.15F, 0.20F, 0.25F, 0.20F, 0.15F, 0.10F};
        for (int phase = 0; phase < expectedPhaseFlux.length; phase++) {
            int expectedRandomCalls = expectedPhaseFlux[phase] > 0.0F ? 2 : 1;
            ThaumcraftAuraSavedData lowVis = new ThaumcraftAuraSavedData();
            lowVis.putChunk(source, (short) 0, 0.0F, 0.0F);
            AtomicInteger lowCalls = new AtomicInteger();
            int lowChanges = lowVis.processAuraChunks(level, phase, bound -> 0, () -> {
                lowCalls.incrementAndGet();
                return 0.099D;
            });
            if (lowChanges != 1
                    || lowVis.getVis(source) != 0.0F
                    || Math.abs(lowVis.getFlux(source) - expectedPhaseFlux[phase]) > 0.00001F
                    || lowCalls.get() != expectedRandomCalls
                    || lowVis.takePendingRiftTrigger() != null) {
                throw new AssertionError("BETA26 low-Vis Flux accumulation mismatch at moon phase " + phase
                        + ": changes=" + lowChanges + " vis=" + lowVis.getVis(source)
                        + " flux=" + lowVis.getFlux(source) + " expectedFlux=" + expectedPhaseFlux[phase]);
            }
        }

        ThaumcraftAuraSavedData lowChanceBoundary = new ThaumcraftAuraSavedData();
        lowChanceBoundary.putChunk(source, (short) 0, 0.0F, 0.0F);
        AtomicInteger lowBoundaryCalls = new AtomicInteger();
        if (lowChanceBoundary.processAuraChunks(level, 4, bound -> 0, () -> {
                    lowBoundaryCalls.incrementAndGet();
                    return 0.1D;
                }) != 0
                || lowChanceBoundary.getFlux(source) != 0.0F
                || lowBoundaryCalls.get() != 1) {
            throw new AssertionError("BETA26 low-Vis accumulation probability must use strict nextFloat < 0.1");
        }

        ThaumcraftAuraSavedData lowVisGuard = new ThaumcraftAuraSavedData();
        lowVisGuard.putChunk(source, (short) 0, 0.0F, 0.1F);
        AtomicInteger lowGuardCalls = new AtomicInteger();
        if (lowVisGuard.processAuraChunks(level, 4, bound -> 0, () -> {
                    lowGuardCalls.incrementAndGet();
                    return 0.0D;
                }) != 0
                || lowVisGuard.getFlux(source) != 0.1F
                || lowGuardCalls.get() != 1
                || !new BlockPos(chunkX * 16, 0, chunkZ * 16).equals(lowVisGuard.takePendingRiftTrigger())) {
            throw new AssertionError("BETA26 low-Vis conversion must be guarded while the independent post-pass rift roll remains active");
        }

        ThaumcraftAuraSavedData recoveryPrecedence = new ThaumcraftAuraSavedData();
        recoveryPrecedence.putChunk(source, (short) 100, 0.0F, 0.0F);
        AtomicInteger recoveryRandomCalls = new AtomicInteger();
        if (recoveryPrecedence.processAuraChunks(level, 0, bound -> 0, () -> {
                    recoveryRandomCalls.incrementAndGet();
                    return 0.0D;
                }) != 1
                || recoveryPrecedence.getVis(source) != 0.25F
                || recoveryPrecedence.getFlux(source) != 0.0F
                || recoveryRandomCalls.get() != 0) {
            throw new AssertionError("BETA26 recovery branch must precede both Vis-to-Flux probability branches");
        }

        int farX = chunkX + 96;
        int farZ = chunkZ + 96;
        if (level.getChunkSource().getChunkNow(farX, farZ) != null) {
            throw new AssertionError("Unloaded conversion fixture unexpectedly starts loaded");
        }
        BlockPos farSource = sampleCenter(farX, farZ);
        ThaumcraftAuraSavedData unloaded = new ThaumcraftAuraSavedData();
        unloaded.putChunk(farSource, (short) 0, 0.0F, 0.0F);
        AtomicInteger unloadedShuffleCalls = new AtomicInteger();
        AtomicInteger unloadedFloatCalls = new AtomicInteger();
        int unloadedChanges = unloaded.processAuraChunks(level, 4, bound -> {
            unloadedShuffleCalls.incrementAndGet();
            return 0;
        }, () -> {
            unloadedFloatCalls.incrementAndGet();
            return 0.099D;
        });
        if (unloadedChanges != 0
                || unloaded.getVis(farSource) != 0.0F
                || unloaded.getFlux(farSource) != 0.0F
                || unloadedShuffleCalls.get() != 0
                || unloadedFloatCalls.get() != 0
                || unloaded.takePendingRiftTrigger() != null
                || level.getChunkSource().getChunkNow(farX, farZ) != null) {
            throw new AssertionError("BETA26 loaded-aura cache must skip unloaded Vis-to-Flux records without RNG or force-load");
        }

        System.out.println("TC_GAMETEST_AURA_VIS_FLUX_CONVERSION=PASS highVis=conserved lowVis=8phases strictProbability=0.1 rngOrder=shuffleThenConversionThenRift recoveryPriority=YES riftRoll=postConversion unloaded=skipped no_force_load=YES");
    }

    private static void assertSetVisClampsToLegacyCeiling() {
        ThaumcraftAuraSavedData isolated = new ThaumcraftAuraSavedData();
        BlockPos existing = new BlockPos(0, 64, 0);
        isolated.putChunk(existing, (short) 120, 17.0F, 4.0F);
        isolated.setVis(existing, 40_000.0F);
        if (isolated.getVis(existing) != 32_766.0F
                || isolated.getBase(existing) != 120
                || isolated.getFlux(existing) != 4.0F) {
            throw new AssertionError("BETA26 AuraChunk.setVis must clamp existing chunks to 32766 while preserving base/flux");
        }

        BlockPos migration = new BlockPos(32, 64, 0);
        isolated.setVis(migration, 40_000.0F);
        if (isolated.getVis(migration) != 32_766.0F
                || isolated.getBase(migration) != 500
                || isolated.getFlux(migration) != 0.0F) {
            throw new AssertionError("Aura migration setVis path must obey the same 32766 ceiling");
        }
        System.out.println("TC_GAMETEST_AURA_SET_VIS_CLAMP=PASS existing=32766.0 migration=32766.0");
    }

    private static void assertFluxPollutionBounds(ThaumcraftAuraSavedData aura, BlockPos pos) {
        if (aura.hasChunk(pos)) {
            throw new AssertionError("Flux pollution fixture chunk must start uninitialized");
        }
        aura.putChunk(pos, (short) 120, 17.0F, 32760.0F);
        aura.polluteFlux(pos, 10.0F);
        if (aura.getFlux(pos) != 32766.0F
                || aura.getBase(pos) != 120
                || aura.getVis(pos) != 17.0F) {
            throw new AssertionError("Flux pollution exceeded the BETA26 AuraChunk ceiling or changed other channels: "
                    + "base=" + aura.getBase(pos) + " vis=" + aura.getVis(pos)
                    + " flux=" + aura.getFlux(pos));
        }
        System.out.println("TC_GAMETEST_AURA_POLLUTE_FLUX_CAPPED=PASS flux=32766.0");

        aura.polluteFlux(pos, -5.0F);
        aura.polluteFlux(pos, 0.0F);
        aura.polluteFlux(pos, Float.NaN);
        aura.polluteFlux(pos, Float.POSITIVE_INFINITY);
        aura.polluteFlux(pos, Float.NEGATIVE_INFINITY);
        if (aura.getFlux(pos) != 32766.0F
                || aura.getBase(pos) != 120
                || aura.getVis(pos) != 17.0F) {
            throw new AssertionError("Rejected Flux pollution input changed the aura state");
        }
        System.out.println("TC_GAMETEST_AURA_POLLUTE_FLUX_GUARDS=PASS");

        BlockPos missing = pos.offset(32, 0, 0);
        if (aura.hasChunk(missing)) {
            throw new AssertionError("Missing Flux pollution fixture must start absent");
        }
        aura.polluteFlux(missing, 10.0F);
        if (aura.hasChunk(missing)) {
            throw new AssertionError("Flux pollution manufactured an uninitialized aura chunk");
        }
        System.out.println("TC_GAMETEST_AURA_POLLUTE_FLUX_MISSING=PASS");
        System.out.println("TC_GAMETEST_AURA_POLLUTE_FLUX_ACCEPTED=YES");
    }

    private static void assertDrainVisAndFluxSemantics(ThaumcraftAuraSavedData aura, BlockPos pos) {
        if (aura.hasChunk(pos)) {
            throw new AssertionError("Aura drain fixture chunk must start uninitialized");
        }
        aura.putChunk(pos, (short) 100, 10.0F, 3.0F);

        float simulatedVis = aura.drainVis(pos, 4.0F, true);
        float simulatedFlux = aura.drainFlux(pos, 2.0F, true);
        if (simulatedVis != 4.0F || simulatedFlux != 2.0F
                || aura.getVis(pos) != 10.0F || aura.getFlux(pos) != 3.0F
                || aura.getBase(pos) != 100) {
            throw new AssertionError("Simulated aura drain changed state or returned the wrong amount");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_SIMULATE=PASS vis=4.0 flux=2.0");

        float partialVis = aura.drainVis(pos, 4.0F, false);
        float partialFlux = aura.drainFlux(pos, 2.0F, false);
        if (partialVis != 4.0F || partialFlux != 2.0F
                || aura.getVis(pos) != 6.0F || aura.getFlux(pos) != 1.0F
                || aura.getBase(pos) != 100) {
            throw new AssertionError("Partial aura drain did not debit the exact requested amounts");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_PARTIAL=PASS vis=6.0 flux=1.0");

        float cappedSimVis = aura.drainVis(pos, 20.0F, true);
        float cappedSimFlux = aura.drainFlux(pos, 20.0F, true);
        if (cappedSimVis != 6.0F || cappedSimFlux != 1.0F
                || aura.getVis(pos) != 6.0F || aura.getFlux(pos) != 1.0F) {
            throw new AssertionError("Simulated over-drain did not cap to available aura without mutation");
        }
        float cappedVis = aura.drainVis(pos, 20.0F, false);
        float cappedFlux = aura.drainFlux(pos, 20.0F, false);
        if (cappedVis != 6.0F || cappedFlux != 1.0F
                || aura.getVis(pos) != 0.0F || aura.getFlux(pos) != 0.0F
                || aura.getBase(pos) != 100) {
            throw new AssertionError("Real over-drain did not cap at zero while preserving base");
        }
        if (aura.drainVis(pos, 1.0F, false) != 0.0F
                || aura.drainFlux(pos, 1.0F, false) != 0.0F
                || aura.getVis(pos) != 0.0F || aura.getFlux(pos) != 0.0F) {
            throw new AssertionError("Exhausted aura returned or removed more than was available");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_CAPPED=PASS vis=0.0 flux=0.0");

        float negativeSimVis = aura.drainVis(pos, -2.0F, true);
        float negativeSimFlux = aura.drainFlux(pos, -2.0F, true);
        if (negativeSimVis != -2.0F || negativeSimFlux != -2.0F
                || aura.getVis(pos) != 0.0F || aura.getFlux(pos) != 0.0F) {
            throw new AssertionError("BETA26 negative simulated drain behavior changed");
        }
        float negativeVis = aura.drainVis(pos, -2.0F, false);
        float negativeFlux = aura.drainFlux(pos, -2.0F, false);
        if (negativeVis != -2.0F || negativeFlux != -2.0F
                || aura.getVis(pos) != 2.0F || aura.getFlux(pos) != 2.0F
                || aura.getBase(pos) != 100) {
            throw new AssertionError("Finite negative drain must preserve BETA26's negative return / aura increase");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_NEGATIVE_BETA26=PASS vis=2.0 flux=2.0");

        float negativeCapSimVis = aura.drainVis(pos, -40_000.0F, true);
        float negativeCapSimFlux = aura.drainFlux(pos, -40_000.0F, true);
        if (negativeCapSimVis != -40_000.0F || negativeCapSimFlux != -40_000.0F
                || aura.getVis(pos) != 2.0F || aura.getFlux(pos) != 2.0F) {
            throw new AssertionError("Simulated negative over-cap drain must preserve the pre-write aura value");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_NEGATIVE_CAP_SIMULATE=PASS vis=2.0 flux=2.0");
        float negativeCapVis = aura.drainVis(pos, -40_000.0F, false);
        float negativeCapFlux = aura.drainFlux(pos, -40_000.0F, false);
        if (negativeCapVis != -40_000.0F || negativeCapFlux != -40_000.0F
                || aura.getVis(pos) != 32_766.0F || aura.getFlux(pos) != 32_766.0F
                || aura.getBase(pos) != 100) {
            throw new AssertionError("BETA26 AuraChunk setters must clamp negative-drain growth to 32766");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_NEGATIVE_CAP=PASS vis=32766.0 flux=32766.0");

        float nanVis = aura.drainVis(pos, Float.NaN, false);
        float nanFlux = aura.drainFlux(pos, Float.NaN, false);
        float positiveInfinityVis = aura.drainVis(pos, Float.POSITIVE_INFINITY, false);
        float positiveInfinityFlux = aura.drainFlux(pos, Float.POSITIVE_INFINITY, false);
        float negativeInfinityVis = aura.drainVis(pos, Float.NEGATIVE_INFINITY, false);
        float negativeInfinityFlux = aura.drainFlux(pos, Float.NEGATIVE_INFINITY, false);
        if (nanVis != 0.0F || nanFlux != 0.0F
                || positiveInfinityVis != 0.0F || positiveInfinityFlux != 0.0F
                || negativeInfinityVis != 0.0F || negativeInfinityFlux != 0.0F
                || aura.getVis(pos) != 32_766.0F || aura.getFlux(pos) != 32_766.0F) {
            throw new AssertionError("Non-finite aura drain input must be rejected without mutation");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_NONFINITE_GUARD=PASS");

        BlockPos missing = pos.offset(32, 0, 0);
        if (aura.hasChunk(missing)
                || aura.drainVis(missing, 1.0F, false) != 0.0F
                || aura.drainFlux(missing, 1.0F, false) != 0.0F
                || aura.hasChunk(missing)) {
            throw new AssertionError("Draining an uninitialized aura chunk must return zero without creating it");
        }
        System.out.println("TC_GAMETEST_AURA_DRAIN_MISSING=PASS");
        System.out.println("TC_GAMETEST_AURA_DRAIN_ACCEPTED=YES");
    }

    private static void assertFluxRiftTriggerQueue(ServerLevel level, BlockPos anchor) {
        int chunkX = (anchor.getX() >> 4) + 100;
        int chunkZ = (anchor.getZ() >> 4) + 100;
        BlockPos chunkSample = new BlockPos(chunkX * 16 + 8, 50, chunkZ * 16 + 8);
        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) != null) {
            throw new AssertionError("Rift-trigger fixture chunk must start unloaded");
        }

        int unloadedX = chunkX + 10_000;
        int unloadedZ = chunkZ + 10_000;
        BlockPos unloadedSample = new BlockPos(unloadedX * 16 + 8, 50, unloadedZ * 16 + 8);
        if (level.getChunkSource().getChunkNow(unloadedX, unloadedZ) != null) {
            throw new AssertionError("Unloaded rift-trigger fixture unexpectedly starts loaded");
        }
        ThaumcraftAuraSavedData unloaded = new ThaumcraftAuraSavedData();
        unloaded.putChunk(unloadedSample, (short) 100, 80.0F, 80.0F);
        AtomicInteger unloadedShuffleCalls = new AtomicInteger();
        AtomicInteger unloadedRiftRolls = new AtomicInteger();
        int unloadedChanges = unloaded.processAuraChunks(level, 2, bound -> {
            unloadedShuffleCalls.incrementAndGet();
            return 0;
        }, () -> {
            unloadedRiftRolls.incrementAndGet();
            return 0.015D;
        });
        if (unloadedChanges != 0
                || unloadedShuffleCalls.get() != 0
                || unloadedRiftRolls.get() != 0
                || unloaded.takePendingRiftTrigger() != null
                || level.getChunkSource().getChunkNow(unloadedX, unloadedZ) != null) {
            throw new AssertionError("BETA26 must not roll Flux-rift triggers for an unloaded aura-cache entry");
        }

        level.getChunk(chunkX, chunkZ);
        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
            throw new AssertionError("Rift-trigger fixture chunk did not load");
        }

        ThaumcraftAuraSavedData triggered = new ThaumcraftAuraSavedData();
        triggered.putChunk(chunkSample, (short) 100, 80.0F, 80.0F);
        AtomicInteger triggerRolls = new AtomicInteger();
        triggered.processAuraChunks(level, 2, bound -> 0, () -> {
            triggerRolls.incrementAndGet();
            return 0.015D;
        });
        BlockPos expected = new BlockPos(chunkX * 16, 0, chunkZ * 16);
        if (triggerRolls.get() != 1 || !expected.equals(triggered.takePendingRiftTrigger())
                || triggered.takePendingRiftTrigger() != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
            throw new AssertionError("BETA26 Flux-rift trigger did not queue/consume one loaded chunk origin");
        }

        // The source threshold is strict: exactly 75% must not consume the RNG.
        ThaumcraftAuraSavedData threshold = new ThaumcraftAuraSavedData();
        threshold.putChunk(chunkSample, (short) 100, 80.0F, 75.0F);
        AtomicInteger thresholdRolls = new AtomicInteger();
        threshold.processAuraChunks(level, 2, bound -> 0, () -> {
            thresholdRolls.incrementAndGet();
            return 0.0D;
        });
        if (thresholdRolls.get() != 0 || threshold.takePendingRiftTrigger() != null) {
            throw new AssertionError("BETA26 Flux-rift threshold must be strictly greater than 75%");
        }

        // At 80 Flux the source chance is 80 / 500 / 10 = 0.016; equality fails.
        ThaumcraftAuraSavedData probability = new ThaumcraftAuraSavedData();
        probability.putChunk(chunkSample, (short) 100, 80.0F, 80.0F);
        AtomicInteger probabilityRolls = new AtomicInteger();
        probability.processAuraChunks(level, 2, bound -> 0, () -> {
            probabilityRolls.incrementAndGet();
            return 0.016D;
        });
        if (probabilityRolls.get() != 1 || probability.takePendingRiftTrigger() != null) {
            throw new AssertionError("BETA26 Flux-rift probability boundary must be exclusive");
        }

        // Like the original static trigger map, a pending position is transient,
        // not part of the persisted aura-chunk NBT.
        ThaumcraftAuraSavedData transientQueue = new ThaumcraftAuraSavedData();
        transientQueue.putChunk(chunkSample, (short) 100, 80.0F, 80.0F);
        transientQueue.processAuraChunks(level, 2, bound -> 0, () -> 0.015D);
        CompoundTag saved = transientQueue.save(new CompoundTag(), level.registryAccess());
        ThaumcraftAuraSavedData restored = ThaumcraftAuraSavedData.load(saved, level.registryAccess());
        if (restored.takePendingRiftTrigger() != null) {
            throw new AssertionError("Transient Flux-rift trigger was incorrectly persisted");
        }

        if (!LegacyFluxRiftTriggerLogic.shouldTrigger(100.0F, 80.0F, 0.015F)
                || LegacyFluxRiftTriggerLogic.shouldTrigger(100.0F, 80.0F, 0.016F)
                || LegacyFluxRiftTriggerLogic.shouldTrigger(100.0F, 75.0F, 0.0F)) {
            throw new AssertionError("Pure BETA26 Flux-rift trigger probability diverged");
        }
        System.out.println("TC_GAMETEST_AURA_RIFT_TRIGGER=PASS threshold=75.0 chance=0.016 position=chunk_origin transient=YES loaded_only=YES unloaded_skipped=YES");
    }



    private static void awaitFluxRiftEventBusAcceptance(
            GameTestHelper helper,
            ServerLevel level,
            ChunkPos fixtureChunk,
            ThaumcraftAuraSavedData aura,
            BlockPos sample,
            FakePlayer tickingPlayer,
            AtomicReference<FluxRiftEntity> spawned,
            AtomicReference<BlockPos> spawnAtJoin,
            AtomicReference<BlockPos> heightmapAtJoin,
            java.util.function.Consumer<EntityJoinLevelEvent> observer,
            int remainingTicks
    ) {
        helper.runAfterDelay(1L, () -> {
            // Keep the source-era world-time gate moving even in a test world
            // whose daylight-cycle gamerule may have been changed by another test.
            level.setDayTime(level.getDayTime() + 1L);
            FluxRiftEntity rift = spawned.get();
            if (rift != null
                    && level.getEntity(rift.getUUID()) == rift
                    && !rift.isRemoved()
                    && rift.tickCount > 0) {
                try {
                    int originX = fixtureChunk.x * 16;
                    int originZ = fixtureChunk.z * 16;
                    BlockPos spawnPos = rift.blockPosition();
                    int localX = spawnPos.getX() - originX;
                    int localZ = spawnPos.getZ() - originZ;
                    int expectedSize = (int) Math.sqrt(5040.0D * 3.0D);
                    // This delayed GameTest callback runs after the next
                    // ServerTickEvent.Post, so normal aura processing may have
                    // changed the stored Flux after the Rift's synchronous debit.
                    // Exact debit is covered by the deterministic direct-path
                    // GameTest; here require a visible debit without assuming the
                    // aura chunk stayed frozen between server ticks.
                    float fluxAfter = aura.getFlux(spawnPos);
                    boolean fluxDebitObserved = fluxAfter < 5040.0F && fluxAfter > 4800.0F;
                    if (!fluxDebitObserved) {
                        throw new AssertionError("Registered event path did not leave the expected debited Flux band: "
                                + "fixtureFlux=5040 fluxAfter=" + fluxAfter);
                    }
                    BlockPos joinedSpawnPos = spawnAtJoin.get();
                    BlockPos heightmapPosAtJoin = heightmapAtJoin.get();
                    int expectedY = heightmapPosAtJoin == null
                            ? Integer.MIN_VALUE : heightmapPosAtJoin.getY();
                    AABB searchArea = new AABB(
                            originX - 128.0D, level.getMinBuildHeight(), originZ - 128.0D,
                            originX + 144.0D, level.getMaxBuildHeight(), originZ + 144.0D
                    );
                    var matches = level.getEntitiesOfClass(FluxRiftEntity.class, searchArea);
                    if (localX < 0 || localX >= 16 || localZ < 0 || localZ >= 16
                            || joinedSpawnPos == null || heightmapPosAtJoin == null
                            || !joinedSpawnPos.equals(heightmapPosAtJoin)
                            || !spawnPos.equals(joinedSpawnPos)
                            || rift.getRiftSize() != expectedSize
                            || !fluxDebitObserved
                            || matches.size() != 1 || matches.get(0) != rift) {
                        throw new AssertionError("Registered event path produced an invalid Flux Rift: "
                                + "pos=" + spawnPos + " joinPos=" + joinedSpawnPos
                                + " heightmapAtJoin=" + heightmapPosAtJoin
                                + " local=" + localX + "," + localZ
                                + " expectedY=" + expectedY + " size=" + rift.getRiftSize()
                                + " expectedSize=" + expectedSize
                                + " fixtureFlux=5040 fluxAfter=" + fluxAfter
                                + " debitObserved=" + fluxDebitObserved
                                + " matches=" + matches.size());
                    }
                    System.out.println(
                            "TC_GAMETEST_FLUX_RIFT_EVENT_BUS=PASS "
                                    + "source=ServerTickEvent.Post consumer=LevelTickEvent.Post "
                                    + "chunk=YES size=122 flux_debit=YES"
                    );
                    System.out.println("TC_GAMETEST_FLUX_RIFT_EVENT_BUS_TRANSACTION=PASS "
                            + "fixture_flux=5040 flux_after=" + fluxAfter
                            + " debit_observed=YES exact_debit=controlled_level_tick_test");
                } finally {
                    cleanupFluxRiftEventBusFixture(
                            level, fixtureChunk, aura, sample, tickingPlayer, spawned, observer);
                }
                helper.succeed();
                return;
            }

            if (remainingTicks <= 1) {
                String details = "Registered ServerTickEvent.Post -> LevelTickEvent.Post path did not "
                        + "spawn/register a Flux Rift within 80 ticks: captured=" + (rift != null)
                        + " registered=" + (rift != null && level.getEntity(rift.getUUID()) == rift)
                        + " removed=" + (rift != null && rift.isRemoved())
                        + " entityTicks=" + (rift == null ? -1 : rift.tickCount)
                        + " pending=" + aura.peekPendingRiftTrigger()
                        + " loaded=" + (level.getChunkSource().getChunkNow(fixtureChunk.x, fixtureChunk.z) != null);
                cleanupFluxRiftEventBusFixture(
                        level, fixtureChunk, aura, sample, tickingPlayer, spawned, observer);
                throw new AssertionError(details);
            }

            awaitFluxRiftEventBusAcceptance(
                    helper, level, fixtureChunk, aura, sample,
                    tickingPlayer, spawned, spawnAtJoin, heightmapAtJoin,
                    observer, remainingTicks - 1);
        });
    }

    private static void cleanupFluxRiftEventBusFixture(
            ServerLevel level,
            ChunkPos fixtureChunk,
            ThaumcraftAuraSavedData aura,
            BlockPos sample,
            FakePlayer tickingPlayer,
            AtomicReference<FluxRiftEntity> spawned,
            java.util.function.Consumer<EntityJoinLevelEvent> observer
    ) {
        NeoForge.EVENT_BUS.unregister(observer);
        FluxRiftEntity rift = spawned.get();
        if (rift != null && !rift.isRemoved()) {
            rift.discard();
        }
        tickingPlayer.discard();
        aura.removeChunkForGameTest(sample);
        level.getChunkSource().removeRegionTicket(
                FLUX_RIFT_TEST_TICKET, fixtureChunk, 2, fixtureChunk, true);
    }

    private static FakePlayer spawnChunkTickingPlayer(
            ServerLevel level, int chunkX, int chunkZ, String profileName) {
        FakePlayer player = new FakePlayer(level,
                new GameProfile(UUID.randomUUID(), profileName));
        player.setNoGravity(true);
        player.setInvulnerable(true);
        player.moveTo(
                chunkX * 16 + 8.5D,
                level.getMaxBuildHeight() - 8.0D,
                chunkZ * 16 + 8.5D,
                0.0F,
                0.0F
        );
        if (!level.addFreshEntity(player)) {
            throw new AssertionError("Unable to keep remote Flux Rift GameTest chunk entity-ticking");
        }
        return player;
    }

    private static void awaitFluxRiftRegistration(
            GameTestHelper helper,
            ServerLevel level,
            AABB searchArea,
            FluxRiftEntity rift,
            int remainingTicks,
            Runnable continuation
    ) {
        helper.runAfterDelay(1L, () -> {
            var registered = level.getEntity(rift.getUUID());
            var matches = level.getEntitiesOfClass(FluxRiftEntity.class, searchArea);
            boolean chunkLoaded = level.getChunkSource().getChunkNow(
                    rift.blockPosition().getX() >> 4,
                    rift.blockPosition().getZ() >> 4) != null;
            if (registered == rift && !rift.isRemoved() && chunkLoaded && rift.tickCount > 0
                    && matches.size() == 1 && matches.get(0) == rift) {
                continuation.run();
                return;
            }

            if (remainingTicks <= 1) {
                AABB bounds = rift.getBoundingBox();
                throw new AssertionError("Flux Rift did not become visible in the ticking entity manager within 20 ticks: entities="
                        + matches.size() + " directPresent=" + (registered == rift)
                        + " removed=" + rift.isRemoved() + " entityTicks=" + rift.tickCount
                        + " chunkLoaded=" + chunkLoaded + " pos=" + rift.position()
                        + " bounds=" + bounds + " intersectsQuery=" + searchArea.intersects(bounds)
                        + " uuid=" + rift.getUUID());
            }

            awaitFluxRiftRegistration(helper, level, searchArea, rift, remainingTicks - 1, continuation);
        });
    }

    private static void awaitFluxRiftStabilityDecay(
            GameTestHelper helper,
            ServerLevel level,
            ChunkPos riftChunk,
            FluxRiftEntity rift,
            FakePlayer tickingPlayer,
            int initialTickBucket,
            float initialStability,
            int remainingTicks
    ) {
        helper.runAfterDelay(1, () -> {
            if (rift.isRemoved()) {
                throw new AssertionError("Flux Rift disappeared before its first stability-decay interval");
            }

            int elapsedIntervals = Math.floorDiv(rift.tickCount, 120) - initialTickBucket;
            if (elapsedIntervals == 0) {
                if (remainingTicks <= 1) {
                    throw new AssertionError("Flux Rift did not reach its next 120-tick stability interval: entityTicks="
                            + rift.tickCount + " initialBucket=" + initialTickBucket
                            + " remaining=" + remainingTicks + " removed=" + rift.isRemoved()
                            + " chunkLoaded=" + rift.level().hasChunkAt(rift.blockPosition())
                            + " stability=" + rift.getRiftStability());
                }
                awaitFluxRiftStabilityDecay(
                        helper, level, riftChunk, rift, tickingPlayer,
                        initialTickBucket, initialStability, remainingTicks - 1);
                return;
            }

            float expected = initialStability - 0.2F;
            float actual = rift.getRiftStability();
            if (elapsedIntervals != 1 || Math.abs(actual - expected) > 1.0E-4F) {
                throw new AssertionError("BETA26 Flux Rift stability interval mismatch: intervals="
                        + elapsedIntervals + " expected=" + expected + " actual=" + actual);
            }

            System.out.println("TC_GAMETEST_FLUX_RIFT_STABILITY_DECAY=PASS interval=120 delta=-0.2");
            rift.discard();
            tickingPlayer.discard();
            level.getChunkSource().removeRegionTicket(FLUX_RIFT_TEST_TICKET, riftChunk, 2, riftChunk, true);
            System.out.println("TC_GAMETEST_FLUX_RIFT_TEST_TICKET_RELEASE=PASS bounded=YES forceTicks=YES");
            helper.succeed();
        });
    }

    private static void assertFluxRiftBoundsMatchGeometry(FluxRiftEntity rift, String phase) {
        var points = rift.getGeometry();
        if (points.isEmpty()) {
            throw new AssertionError("Flux Rift geometry is empty during " + phase);
        }

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (LegacyFluxRiftGeometry.Point point : points) {
            minX = Math.min(minX, point.x());
            minY = Math.min(minY, point.y());
            minZ = Math.min(minZ, point.z());
            maxX = Math.max(maxX, point.x());
            maxY = Math.max(maxY, point.y());
            maxZ = Math.max(maxZ, point.z());
        }

        AABB actual = rift.getBoundingBox();
        double[] expected = {
                rift.getX() + minX, rift.getY() + minY, rift.getZ() + minZ,
                rift.getX() + maxX, rift.getY() + maxY, rift.getZ() + maxZ
        };
        double[] observed = {
                actual.minX, actual.minY, actual.minZ,
                actual.maxX, actual.maxY, actual.maxZ
        };
        for (int index = 0; index < expected.length; index++) {
            if (Math.abs(expected[index] - observed[index]) > 1.0E-5D) {
                throw new AssertionError("Flux Rift entity AABB diverged from seeded geometry during "
                        + phase + ": expected=" + java.util.Arrays.toString(expected)
                        + " actual=" + java.util.Arrays.toString(observed));
            }
        }
    }

    private static void assertCrystalWorldGenQueueWaitsForCardinalNeighbors(
            ServerLevel level, BlockPos anchor
    ) {
        int originX = (anchor.getX() >> 4) + 1024;
        int originZ = (anchor.getZ() >> 4) + 1024;
        ChunkPos foundChunk = null;
        for (int attempt = 0; attempt < 16; attempt++) {
            ChunkPos candidate = new ChunkPos(originX + attempt * 32, originZ + attempt * 32);
            level.getChunk(candidate.x, candidate.z);
            if (level.getChunkSource().getChunkNow(candidate.x - 1, candidate.z) == null) {
                foundChunk = candidate;
                break;
            }
        }
        if (foundChunk == null) {
            throw new AssertionError("Unable to create a crystal worldgen fixture with an unloaded west neighbor");
        }
        final ChunkPos targetChunk = foundChunk;

        int minX = targetChunk.getMinBlockX();
        int minZ = targetChunk.getMinBlockZ();
        int y = level.getSeaLevel() + 10;
        BlockPos center = new BlockPos(minX + 1, y + 1, minZ + 2);
        BlockPos borderTarget = center.offset(-1, -1, -1);
        if (borderTarget.getX() != minX || borderTarget.getZ() != minZ + 1) {
            throw new AssertionError("Crystal border fixture no longer targets the west chunk edge");
        }
        // Isolate the 3x3x3 candidate volume: only the west-neighbor stone
        // below may support the first candidate after that neighbor is loaded.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    level.setBlock(center.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }

        CrystalClusterWorldGen.PendingQueue queue = new CrystalClusterWorldGen.PendingQueue();
        queue.enqueue(new CrystalClusterWorldGen.Pending(level, targetChunk));
        AtomicInteger generated = new AtomicInteger();
        int loadedBefore = level.getChunkSource().getLoadedChunksCount();
        int deferred = queue.process(level.getServer(), 4,
                (targetLevel, chunk) -> generated.incrementAndGet());
        int loadedAfter = level.getChunkSource().getLoadedChunksCount();
        if (deferred != 0 || generated.get() != 0 || queue.size() != 1
                || loadedAfter != loadedBefore
                || level.getChunkSource().getChunkNow(targetChunk.x - 1, targetChunk.z) != null) {
            throw new AssertionError("Crystal worldgen did not defer read-only while a border support chunk was absent: "
                    + "processed=" + deferred + " generated=" + generated.get()
                    + " pending=" + queue.size() + " loaded=" + loadedBefore + "->" + loadedAfter);
        }

        // The old 1200-tick timeout permanently discarded this new-chunk request.
        // Simulate 1201 bounded queue passes without advancing the Minecraft server.
        final int retainedRetries = 1201;
        for (int retry = 0; retry < retainedRetries; retry++) {
            int retryProcessed = queue.process(level.getServer(), 4,
                    (targetLevel, chunk) -> generated.incrementAndGet());
            if (retryProcessed != 0 || generated.get() != 0 || queue.size() != 1) {
                throw new AssertionError("Crystal worldgen request expired before its cardinal neighbours loaded: "
                        + "retry=" + retry + " processed=" + retryProcessed
                        + " generated=" + generated.get() + " pending=" + queue.size());
            }
        }
        int loadedAfterRetries = level.getChunkSource().getLoadedChunksCount();
        if (loadedAfterRetries != loadedBefore
                || level.getChunkSource().getChunkNow(targetChunk.x - 1, targetChunk.z) != null) {
            throw new AssertionError("Crystal worldgen retry forced an unloaded neighbour: "
                    + "loaded=" + loadedBefore + "->" + loadedAfterRetries);
        }

        loadCardinalNeighborhood(level, targetChunk);
        BlockPos westSupport = borderTarget.west();
        level.setBlock(westSupport, Blocks.STONE.defaultBlockState(), 3);
        if (!ThaumcraftAuraWorldEvents.fiveChunksLoaded(level, targetChunk.x, targetChunk.z)) {
            throw new AssertionError("Crystal worldgen fixture did not load the full cardinal neighborhood");
        }

        AtomicInteger generatedSize = new AtomicInteger();
        int resumed = queue.process(level.getServer(), 4, (targetLevel, chunk) ->
                generatedSize.set(CrystalClusterWorldGen.generateClusterAt(
                        targetLevel, center,
                        dev.ehtid.thaumcraft.registry.ThaumcraftBlocks.CRYSTAL_AER.get(),
                        randomAcceptingFirstCrystalCell())));
        if (resumed != 1 || generatedSize.get() < 1
                || !level.getBlockState(borderTarget).is(
                        dev.ehtid.thaumcraft.registry.ThaumcraftBlocks.CRYSTAL_AER.get())
                || queue.size() != 0) {
            throw new AssertionError("Crystal worldgen did not place a border-supported cluster after neighbor load: "
                    + "processed=" + resumed + " amount=" + generatedSize.get()
                    + " placed=" + level.getBlockState(borderTarget) + " pending=" + queue.size());
        }
        System.out.println("TC_GAMETEST_CRYSTAL_WORLDGEN_BORDER_SUPPORT=PASS "
                + "no_force_load=YES deferred=1 retained_after=" + retainedRetries
                + " resumed=1 crystal_placed=YES");
    }

    private static void loadCardinalNeighborhood(ServerLevel level, ChunkPos center) {
        level.getChunk(center.x, center.z);
        level.getChunk(center.x - 1, center.z);
        level.getChunk(center.x + 1, center.z);
        level.getChunk(center.x, center.z - 1);
        level.getChunk(center.x, center.z + 1);
    }

    private static RandomSource randomAcceptingFirstCrystalCell() {
        for (long seed = 0; seed < 256; seed++) {
            if (RandomSource.create(seed).nextInt(3) != 0) return RandomSource.create(seed);
        }
        throw new AssertionError("Unable to find deterministic RNG seed for the first crystal candidate");
    }

    private static void assertCrystalWorldGenQueueDefersReentrantEnqueue(ServerLevel level, BlockPos anchor) {
        ChunkPos firstChunk = new ChunkPos(anchor.getX() >> 4, anchor.getZ() >> 4);
        ChunkPos nextChunk = new ChunkPos(firstChunk.x + 1, firstChunk.z);
        loadCardinalNeighborhood(level, firstChunk);
        loadCardinalNeighborhood(level, nextChunk);

        CrystalClusterWorldGen.PendingQueue queue = new CrystalClusterWorldGen.PendingQueue();
        queue.enqueue(new CrystalClusterWorldGen.Pending(level, firstChunk));
        AtomicInteger generated = new AtomicInteger();

        int firstBatch = queue.process(level.getServer(), 4, (targetLevel, targetChunk) -> {
            generated.incrementAndGet();
            // A generation callback can synchronously cause a chunk-load event.
            // The in-flight key prevents a duplicate, while a new chunk waits for
            // the next tick because process() drains only its initial batch size.
            queue.enqueue(new CrystalClusterWorldGen.Pending(targetLevel, targetChunk));
            queue.enqueue(new CrystalClusterWorldGen.Pending(targetLevel, nextChunk));
        });
        if (firstBatch != 1 || generated.get() != 1 || queue.size() != 1) {
            throw new AssertionError("Reentrant crystal worldgen enqueue was not deferred/deduplicated: "
                    + "processed=" + firstBatch + " callbacks=" + generated.get() + " queued=" + queue.size());
        }

        int secondBatch = queue.process(level.getServer(), 4,
                (targetLevel, targetChunk) -> generated.incrementAndGet());
        if (secondBatch != 1 || generated.get() != 2 || queue.size() != 0) {
            throw new AssertionError("Deferred crystal worldgen chunk did not run on the next batch: "
                    + "processed=" + secondBatch + " callbacks=" + generated.get() + " queued=" + queue.size());
        }
        System.out.println("TC_GAMETEST_CRYSTAL_WORLDGEN_QUEUE_REENTRANT_ENQUEUE=PASS "
                + "firstBatch=1 deferred=1 duplicateInFlight=ignored");
    }

    private static void assertCrystalWorldGenUsesLiveSurfaceHeightmap(ServerLevel level, BlockPos anchor) {
        int chunkX = anchor.getX() >> 4;
        int chunkZ = anchor.getZ() >> 4;
        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
            throw new AssertionError("Crystal heightmap fixture chunk must already be loaded");
        }

        int x = chunkX * 16 + 8;
        int z = chunkZ * 16 + 8;
        int supportY = level.getMaxBuildHeight() - 16;
        for (int y = supportY + 1; y < level.getMaxBuildHeight(); y++) {
            level.setBlock(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState(), 3);
        }
        level.setBlock(new BlockPos(x, supportY, z), Blocks.STONE.defaultBlockState(), 3);

        int expectedSurfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        if (expectedSurfaceY != supportY + 1) {
            throw new AssertionError("Runtime crystal fixture did not establish its known surface: expected="
                    + (supportY + 1) + " actual=" + expectedSurfaceY);
        }
        int actualSurfaceY = CrystalClusterWorldGen.runtimeSurfaceHeight(level, x, z);
        if (actualSurfaceY != expectedSurfaceY) {
            throw new AssertionError("Deferred crystal worldgen did not sample the live surface heightmap: expected="
                    + expectedSurfaceY + " actual=" + actualSurfaceY);
        }

        int generatedSize = CrystalClusterWorldGen.generateChunk(
                level, new ChunkPos(chunkX, chunkZ), RandomSource.create(0x544341555241L));
        int finalSurfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        if (finalSurfaceY != expectedSurfaceY) {
            throw new AssertionError("Crystal cluster generation unexpectedly changed the fixture surface: expected="
                    + expectedSurfaceY + " actual=" + finalSurfaceY);
        }
        System.out.println("TC_GAMETEST_CRYSTAL_RUNTIME_SURFACE_HEIGHTMAP=PASS surfaceY="
                + actualSurfaceY + " generatedSize=" + generatedSize);
    }


    /**
     * After a real process restart, load the persisted aura's previously unloaded
     * chunk. ChunkEvent.Load must enqueue it, and the production queue must consume
     * that entry without reseeding base/Vis/Flux or evaluating the Gaussian source.
     */
    private static void assertPersistedAuraSurvivesChunkLoad(ServerLevel level, BlockPos persistentPos) {
        ChunkPos target = new ChunkPos(persistentPos.getX() >> 4, persistentPos.getZ() >> 4);
        if (level.getChunkSource().getChunkNow(target.x, target.z) != null) {
            throw new AssertionError("Cold-restart aura fixture chunk must be unloaded before the load event");
        }

        ChunkPos[] sampleCross = {
                target,
                new ChunkPos(target.x - 1, target.z),
                new ChunkPos(target.x + 1, target.z),
                new ChunkPos(target.x, target.z - 1),
                new ChunkPos(target.x, target.z + 1)
        };
        for (ChunkPos sample : sampleCross) {
            level.getChunk(sample.x, sample.z);
        }
        if (!ThaumcraftAuraWorldEvents.fiveChunksLoaded(level, target.x, target.z)
                || !ThaumcraftAuraChunkPopulationQueue.isPending(level, target)) {
            throw new AssertionError("Real chunk-load events did not enqueue a ready persisted aura chunk");
        }

        ThaumcraftAuraChunkPopulationQueue.PendingQueue isolatedQueue =
                new ThaumcraftAuraChunkPopulationQueue.PendingQueue();
        int enqueued = ThaumcraftAuraChunkPopulationQueue.enqueueLoadedChunk(
                isolatedQueue, level, target, level.getServer().getTickCount());
        if (enqueued != 5 || !isolatedQueue.contains(level, target)) {
            throw new AssertionError("Production chunk-load enqueue helper did not create the five-entry cross");
        }

        AtomicInteger gaussianCalls = new AtomicInteger();
        int processed = isolatedQueue.process(
                level.getServer(),
                level.getServer().getTickCount(),
                1,
                1,
                (targetLevel, targetChunk) -> ThaumcraftAuraChunkPopulationQueue.initializeAuraChunk(
                        targetLevel, targetChunk, () -> {
                            gaussianCalls.incrementAndGet();
                            return 0.0D;
                        })
        );
        ThaumcraftAuraSavedData restoredAura = ThaumcraftAuraSavedData.get(level);
        if (processed != 1
                || isolatedQueue.contains(level, target)
                || gaussianCalls.get() != 0
                || !restoredAura.hasChunk(persistentPos)
                || restoredAura.getBase(persistentPos) != 137
                || restoredAura.getVis(persistentPos) != 91.25F
                || restoredAura.getFlux(persistentPos) != 12.5F) {
            throw new AssertionError("Chunk-load queue reseeded persisted aura after cold restart"
                    + " processed=" + processed
                    + " queueTargetPending=" + isolatedQueue.contains(level, target)
                    + " gaussianCalls=" + gaussianCalls.get()
                    + " base=" + restoredAura.getBase(persistentPos)
                    + " vis=" + restoredAura.getVis(persistentPos)
                    + " flux=" + restoredAura.getFlux(persistentPos));
        }
        System.out.println("TC_GAMETEST_AURA_COLD_RESTART_QUEUE_SKIP=PASS "
                + "existing_record_preserved=YES gaussian=0 local_target_pending=NO");
    }


    private static ChunkPos findCrystalWorldgenColdRestartChunk(ServerLevel level, BlockPos anchor) {
        int originX = (anchor.getX() >> 4) + 4096;
        int originZ = (anchor.getZ() >> 4) + 4096;
        for (int attempt = 0; attempt < 32; attempt++) {
            ChunkPos candidate = new ChunkPos(originX + attempt * 32, originZ + attempt * 32);
            level.getChunk(candidate.x, candidate.z);
            if (level.getChunkSource().getChunkNow(candidate.x - 1, candidate.z) == null) {
                return candidate;
            }
        }
        throw new AssertionError("Unable to create cold-restart crystal fixture with an unloaded west neighbor");
    }

    private static void assertPersistedCrystalWorldgenPending(ServerLevel level, ChunkPos target) {
        var server = level.getServer();
        ThaumcraftCrystalWorldGenSavedData saved =
                ThaumcraftCrystalWorldGenSavedData.getIfPresent(server);
        if (saved == null || !saved.contains(level.dimension(), target)) {
            throw new AssertionError("Second JVM did not restore the pending crystal worldgen SavedData record");
        }
        if (!CrystalClusterWorldGen.PENDING.contains(level, target)) {
            throw new AssertionError("Production server-tick hook did not rehydrate the persisted crystal request");
        }

        ChunkPos[] cross = {
                target,
                new ChunkPos(target.x - 1, target.z),
                new ChunkPos(target.x + 1, target.z),
                new ChunkPos(target.x, target.z - 1),
                new ChunkPos(target.x, target.z + 1)
        };
        int loadedBefore = level.getChunkSource().getLoadedChunksCount();
        for (ChunkPos chunk : cross) {
            if (level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null) {
                throw new AssertionError("Cold-restart fixture unexpectedly loaded a crystal sample chunk " + chunk);
            }
        }
        if (level.getChunkSource().getLoadedChunksCount() != loadedBefore) {
            throw new AssertionError("Restoring a pending request changed the loaded chunk count");
        }

        // Exercise the same deserialization-to-queue path in isolation so unrelated
        // new chunks from the GameTest world cannot consume this fixture's queue slot.
        CrystalClusterWorldGen.PendingQueue restoredQueue = new CrystalClusterWorldGen.PendingQueue();
        var persistedTarget = saved.pendingChunks().stream()
                .filter(pending -> pending.dimension().equals(level.dimension())
                        && pending.x() == target.x && pending.z() == target.z)
                .toList();
        if (persistedTarget.size() != 1) {
            throw new AssertionError("Cold-restart SavedData did not contain exactly one matching dimension/chunk key");
        }
        restoredQueue.restore(server, persistedTarget);
        if (!restoredQueue.contains(level, target)) {
            throw new AssertionError("Persisted crystal request was not reconstructed from dimension/chunk keys");
        }

        loadCardinalNeighborhood(level, target);
        if (!ThaumcraftAuraWorldEvents.fiveChunksLoaded(level, target.x, target.z)) {
            throw new AssertionError("Cold-restart crystal fixture did not load its cardinal cross");
        }
        AtomicInteger generatorCalls = new AtomicInteger();
        int processed = restoredQueue.process(server, 1,
                (targetLevel, chunk) -> generatorCalls.incrementAndGet());
        if (processed != 1 || generatorCalls.get() != 1 || restoredQueue.size() != 0) {
            throw new AssertionError("Restored crystal request did not resume exactly once: processed="
                    + processed + " generatorCalls=" + generatorCalls.get()
                    + " pending=" + restoredQueue.size());
        }

        CrystalClusterWorldGen.PENDING.remove(level, target);
        saved.removePending(level.dimension(), target);
        CrystalClusterWorldGen.savePending(server);
        level.getDataStorage().save();
        IOUtilities.waitUntilIOWorkerComplete();
        if (saved.contains(level.dimension(), target)) {
            throw new AssertionError("Completed crystal generation request remained in persistent SavedData");
        }
        System.out.println("TC_GAMETEST_CRYSTAL_WORLDGEN_COLD_RESTART=PASS "
                + "restored=YES no_force_load=YES resumed=1 generator_calls=1 persisted_removal=YES");
    }

    private static boolean isColdRestartReadPhase() {
        return "read".equals(System.getenv("TC_AURA_COLD_RESTART_PHASE"));
    }

    private static long safeFileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            throw new AssertionError("Unable to read saved aura file size", exception);
        }
    }

    private static BlockPos sampleCenter(int chunkX, int chunkZ) {
        return new BlockPos(chunkX * 16 + 8, AuraGenerationLogic.SOURCE_BIOME_SAMPLE_Y, chunkZ * 16 + 8);
    }

    private static void assertLoaded(ServerLevel level, BlockPos pos) {
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            throw new AssertionError("GameTest fixture failed to preload sample chunk for " + pos);
        }
    }

    private static void assertBiome(ServerLevel level, BlockPos pos, String expected) {
        String actual = level.getBiome(pos).unwrapKey()
                .map(key -> key.location().toString()).orElse("<unkeyed>");
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected biome " + expected + " at " + pos + " but got " + actual);
        }
    }

    @SuppressWarnings("unchecked")
    private static void setBiomeLayers(
            ServerLevel level,
            BlockPos sample,
            Holder<Biome> sampleBiome,
            Holder<Biome> seaLevelBiome
    ) {
        int chunkX = sample.getX() >> 4;
        int chunkZ = sample.getZ() >> 4;
        LevelChunk chunk = level.getChunk(chunkX, chunkZ); // explicit test-fixture preload
        for (int quartY = 10; quartY <= 20; quartY++) {
            int blockY = quartY * 4;
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(blockY));
            PalettedContainer<Holder<Biome>> palette =
                    (PalettedContainer<Holder<Biome>>) section.getBiomes();
            Holder<Biome> selected = quartY <= 13 ? sampleBiome : seaLevelBiome;
            int localQuartY = quartY & 3;
            for (int quartX = 0; quartX < 4; quartX++) {
                for (int quartZ = 0; quartZ < 4; quartZ++) {
                    palette.set(quartX, localQuartY, quartZ, selected);
                }
            }
        }
        chunk.setUnsaved(true);
    }
    /**
     * BETA26 AuraThread owns a per-dimension java.util.Random, separate from
     * World.rand. Aura simulation must not perturb the 1.21 ServerLevel RNG
     * used by unrelated world systems.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void auraSimulationUsesBETA26DedicatedPerDimensionRandom(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel otherDimension = overworld.getServer().getLevel(Level.END);
        if (otherDimension == null) {
            otherDimension = overworld.getServer().getLevel(Level.NETHER);
        }
        if (otherDimension == null) {
            throw new AssertionError("GameTest server exposes no second dimension for AuraThread RNG isolation");
        }

        java.util.Random auraRandom = ThaumcraftAuraWorldEvents.auraRandomFor(otherDimension);
        if (auraRandom != ThaumcraftAuraWorldEvents.auraRandomFor(otherDimension)
                || auraRandom == ThaumcraftAuraWorldEvents.auraRandomFor(overworld)) {
            throw new AssertionError("BETA26 AuraThread RNG must be stable per dimension and isolated across dimensions");
        }

        BlockPos sample = new BlockPos(8, 50, 8);
        otherDimension.getChunk(0, 0); // isolated test-fixture preload outside the shared Overworld test RNG
        ThaumcraftAuraSavedData aura = new ThaumcraftAuraSavedData();
        aura.putChunk(sample, (short) 100, 126.0F, 0.0F);

        long auraSeed = 0x544341555241L;
        java.util.Random expectedAura = new java.util.Random(auraSeed);
        expectedAura.nextInt(4);
        expectedAura.nextInt(3);
        expectedAura.nextInt(2);
        boolean expectedConverted = expectedAura.nextFloat() < 0.1F;
        int expectedAuraNext = expectedAura.nextInt();
        auraRandom.setSeed(auraSeed);

        RandomSource worldRandom = otherDimension.getRandom();
        long worldSeed = 0x574F524C44524E47L;
        worldRandom.setSeed(worldSeed);
        int expectedWorldNext = worldRandom.nextInt();
        worldRandom.setSeed(worldSeed);

        ThaumcraftAuraWorldEvents.processAuraChunks(otherDimension, aura, 2);

        int actualWorldNext = worldRandom.nextInt();
        int actualAuraNext = auraRandom.nextInt();
        float expectedVis = expectedConverted ? 125.85F : 126.0F;
        float expectedFlux = expectedConverted ? 0.15F : 0.0F;
        worldRandom.setSeed(System.nanoTime());
        auraRandom.setSeed(System.currentTimeMillis());
        if (actualWorldNext != expectedWorldNext) {
            throw new AssertionError("BETA26 AuraThread consumed ServerLevel's shared world RNG");
        }
        if (actualAuraNext != expectedAuraNext
                || Math.abs(aura.getVis(sample) - expectedVis) > 0.001F
                || Math.abs(aura.getFlux(sample) - expectedFlux) > 0.001F) {
            throw new AssertionError("AuraThread did not use its dedicated RNG for the BETA26 shuffle/conversion"
                    + " expectedRollConverted=" + expectedConverted
                    + " vis=" + aura.getVis(sample) + " flux=" + aura.getFlux(sample));
        }
        System.out.println("TC_GAMETEST_AURA_DEDICATED_RNG=PASS world_rng=UNTOUCHED per_dimension=YES shuffle=3 conversion_roll=1");
        helper.succeed();
    }
    /**
     * BETA26 BiomeHandler.addBiomeBlacklist values suppress AuraHandler.generateAura
     * before it samples neighboring biomes. The modern queue must do the same
     * without force-loading the four cardinal chunks.
     */
    @SuppressWarnings("deprecation")
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void blacklistedBiomeSkipsBETA26AuraPopulation(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_AURA_BIOME_BLACKLIST_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int chunkX = (anchor.getX() >> 4) + 2048;
        int chunkZ = (anchor.getZ() >> 4) + 2048;
        ChunkPos target = new ChunkPos(chunkX, chunkZ);
        level.getChunk(chunkX, chunkZ);
        BlockPos center = sampleCenter(chunkX, chunkZ);

        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        ResourceLocation blacklistedId = ResourceLocation.parse("minecraft:the_void");
        Holder<Biome> theVoid = biomes.getOrThrow(ResourceKey.create(Registries.BIOME, blacklistedId));
        Holder<Biome> plains = biomes.getOrThrow(Biomes.PLAINS);
        setBiomeLayers(level, center, theVoid, plains);
        assertBiome(level, center, "minecraft:the_void");

        if (level.getChunkSource().getChunkNow(chunkX - 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ - 1) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ + 1) != null) {
            throw new AssertionError("Biome-blacklist fixture must start with only the center chunk loaded");
        }
        if (LegacyBiomeBlacklist.getBiomeBlacklist(blacklistedId) != -1) {
            throw new AssertionError("Biome-blacklist fixture inherited a stale global entry");
        }
        LegacyBiomeBlacklist.addBiomeBlacklist(blacklistedId, 0);

        AtomicInteger gaussianCalls = new AtomicInteger();
        ThaumcraftAuraSavedData isolated = new ThaumcraftAuraSavedData();
        boolean initialized = ThaumcraftAuraWorldEvents.initializeChunkIfReady(
                level, isolated, chunkX, chunkZ, () -> {
                    gaussianCalls.incrementAndGet();
                    return 0.0D;
                });
        if (initialized || isolated.hasChunk(center) || gaussianCalls.get() != 0) {
            throw new AssertionError("Direct aura initialization must skip a blacklisted biome without RNG");
        }

        AtomicInteger initializerCalls = new AtomicInteger();
        ThaumcraftAuraChunkPopulationQueue.PendingQueue queue =
                new ThaumcraftAuraChunkPopulationQueue.PendingQueue();
        if (!queue.enqueue(new ThaumcraftAuraChunkPopulationQueue.Pending(
                level, target, level.getServer().getTickCount()))) {
            throw new AssertionError("Isolated aura queue did not accept the blacklist fixture");
        }
        int handled = queue.process(
                level.getServer(),
                level.getServer().getTickCount(),
                8,
                1,
                (queuedLevel, queuedChunk) -> {
                    initializerCalls.incrementAndGet();
                    return ThaumcraftAuraChunkPopulationQueue.initializeAuraChunk(
                            queuedLevel, queuedChunk, () -> {
                                gaussianCalls.incrementAndGet();
                                return 0.0D;
                            });
                });
        if (handled != 1 || queue.size() != 0
                || initializerCalls.get() != 0 || gaussianCalls.get() != 0
                || ThaumcraftAuraChunkPopulationQueue.hasAuraRecord(level, target)) {
            throw new AssertionError("Aura queue did not consume the BETA26 blacklist before neighbor wait"
                    + " handled=" + handled
                    + " pending=" + queue.size()
                    + " initializerCalls=" + initializerCalls.get()
                    + " gaussianCalls=" + gaussianCalls.get());
        }
        if (level.getChunkSource().getChunkNow(chunkX - 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ - 1) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ + 1) != null) {
            throw new AssertionError("Biome-blacklist handling force-loaded a cardinal neighbor");
        }

        System.out.println("TC_GAMETEST_AURA_BIOME_BLACKLIST=PASS source=BiomeHandler.addBiomeBlacklist "
                + "center=minecraft:the_void no_neighbor_load=YES no_aura=YES rng=0");
        helper.succeed();
    }


    /**
     * BETA26 ThaumcraftWorldGenerator.generateOres skips crystal clusters when
     * the center biome blacklist value is 0 or 2. The deferred queue must discard
     * the request before waiting for cardinal chunks, and direct generation must
     * return without advancing its random source.
     */
    @SuppressWarnings("deprecation")
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void blacklistedBiomeSkipsBETA26CrystalWorldgen(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_CRYSTAL_BIOME_BLACKLIST_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int chunkX = (anchor.getX() >> 4) + 4096;
        int chunkZ = (anchor.getZ() >> 4) + 4096;
        ChunkPos target = new ChunkPos(chunkX, chunkZ);
        level.getChunk(chunkX, chunkZ);
        BlockPos center = sampleCenter(chunkX, chunkZ);

        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        ResourceLocation blacklistedId = ResourceLocation.parse("minecraft:deep_dark");
        Holder<Biome> deepDark = biomes.getOrThrow(ResourceKey.create(Registries.BIOME, blacklistedId));
        Holder<Biome> plains = biomes.getOrThrow(Biomes.PLAINS);
        setBiomeLayers(level, center, deepDark, plains);
        assertBiome(level, center, "minecraft:deep_dark");

        if (level.getChunkSource().getChunkNow(chunkX - 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ - 1) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ + 1) != null) {
            throw new AssertionError("Crystal blacklist fixture must start with only the center chunk loaded");
        }

        int previousBlacklist = LegacyBiomeBlacklist.getBiomeBlacklist(blacklistedId);
        if (previousBlacklist != -1) {
            throw new AssertionError("Crystal blacklist fixture inherited a stale global entry");
        }
        AtomicInteger generatorCalls = new AtomicInteger();
        try {
            for (int blacklistLevel : new int[]{0, 2}) {
                LegacyBiomeBlacklist.addBiomeBlacklist(blacklistedId, blacklistLevel);

                CrystalClusterWorldGen.PendingQueue queue = new CrystalClusterWorldGen.PendingQueue();
                queue.enqueue(new CrystalClusterWorldGen.Pending(level, target));
                int processed = queue.process(
                        level.getServer(),
                        1,
                        (queuedLevel, queuedChunk) -> generatorCalls.incrementAndGet());
                if (processed != 0 || queue.size() != 0 || generatorCalls.get() != 0) {
                    throw new AssertionError("Crystal queue did not discard BETA26 blacklist level "
                            + blacklistLevel + ": processed=" + processed
                            + " pending=" + queue.size() + " generatorCalls=" + generatorCalls.get());
                }

                long seed = 0xB26L;
                RandomSource actual = RandomSource.create(seed);
                RandomSource untouched = RandomSource.create(seed);
                int placed = CrystalClusterWorldGen.generateChunk(level, target, actual);
                if (placed != 0 || actual.nextLong() != untouched.nextLong()) {
                    throw new AssertionError("Direct crystal generation consumed RNG for blacklist level "
                            + blacklistLevel + ": placed=" + placed);
                }

                if (level.getChunkSource().getChunkNow(chunkX - 1, chunkZ) != null
                        || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) != null
                        || level.getChunkSource().getChunkNow(chunkX, chunkZ - 1) != null
                        || level.getChunkSource().getChunkNow(chunkX, chunkZ + 1) != null) {
                    throw new AssertionError("Crystal blacklist handling loaded a cardinal neighbor");
                }
            }
        } finally {
            if (previousBlacklist == -1) {
                LegacyBiomeBlacklist.removeBiomeBlacklist(blacklistedId);
            } else {
                LegacyBiomeBlacklist.addBiomeBlacklist(blacklistedId, previousBlacklist);
            }
        }

        System.out.println("TC_GAMETEST_CRYSTAL_BIOME_BLACKLIST=PASS "
                + "source=ThaumcraftWorldGenerator.generateOres values=0,2 "
                + "queue_removed=YES no_neighbor_load=YES no_rng=YES");
        helper.succeed();
    }

    /**
     * BETA26 ThaumcraftWorldGenerator.generateAll calls generateOres only when
     * getDimBlacklist is neither 0 nor 2. This is independent of the biome gate.
     * The rejected path must discard pending work before any chunk lookup or RNG.
     */
    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 80,
            required = true
    )
    public static void blacklistedDimensionSkipsBETA26CrystalWorldgen(GameTestHelper helper) {
        if (isColdRestartReadPhase()) {
            System.out.println("TC_GAMETEST_CRYSTAL_DIMENSION_BLACKLIST_SKIPPED_PHASE=read");
            helper.succeed();
            return;
        }

        ServerLevel level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(8, 2, 8));
        int chunkX = (anchor.getX() >> 4) + 4096;
        int chunkZ = (anchor.getZ() >> 4) + 4096;
        ChunkPos target = new ChunkPos(chunkX, chunkZ);
        ResourceKey<Level> dimension = level.dimension();

        if (LegacyDimensionBlacklist.getDimensionBlacklist(dimension) != -1) {
            throw new AssertionError("Dimension-blacklist fixture inherited a stale global entry");
        }
        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX - 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ - 1) != null
                || level.getChunkSource().getChunkNow(chunkX, chunkZ + 1) != null) {
            throw new AssertionError("Dimension-blacklist fixture must start with all target chunks unloaded");
        }

        AtomicInteger generatorCalls = new AtomicInteger();
        try {
            for (int blacklistLevel : new int[]{0, 2}) {
                LegacyDimensionBlacklist.addDimensionBlacklist(dimension, blacklistLevel);
                if (LegacyDimensionBlacklist.getDimensionBlacklist(dimension) != blacklistLevel) {
                    throw new AssertionError("Dimension blacklist registration was not retained: " + blacklistLevel);
                }

                CrystalClusterWorldGen.PendingQueue queue = new CrystalClusterWorldGen.PendingQueue();
                queue.enqueue(new CrystalClusterWorldGen.Pending(level, target));
                int processed = queue.process(
                        level.getServer(),
                        1,
                        (queuedLevel, queuedChunk) -> generatorCalls.incrementAndGet());
                if (processed != 0 || queue.size() != 0 || generatorCalls.get() != 0) {
                    throw new AssertionError("Crystal queue did not discard dimension blacklist level "
                            + blacklistLevel + ": processed=" + processed
                            + " pending=" + queue.size() + " generatorCalls=" + generatorCalls.get());
                }

                long seed = 0xD126L;
                RandomSource actual = RandomSource.create(seed);
                RandomSource untouched = RandomSource.create(seed);
                int placed = CrystalClusterWorldGen.generateChunk(level, target, actual);
                if (placed != 0 || actual.nextLong() != untouched.nextLong()) {
                    throw new AssertionError("Direct crystal generation consumed RNG for dimension blacklist "
                            + blacklistLevel + ": placed=" + placed);
                }

                if (level.getChunkSource().getChunkNow(chunkX, chunkZ) != null
                        || level.getChunkSource().getChunkNow(chunkX - 1, chunkZ) != null
                        || level.getChunkSource().getChunkNow(chunkX + 1, chunkZ) != null
                        || level.getChunkSource().getChunkNow(chunkX, chunkZ - 1) != null
                        || level.getChunkSource().getChunkNow(chunkX, chunkZ + 1) != null) {
                    throw new AssertionError("Dimension-blacklist handling loaded a target or cardinal chunk");
                }
            }
        } finally {
            LegacyDimensionBlacklist.removeDimensionBlacklist(dimension);
        }

        System.out.println("TC_GAMETEST_CRYSTAL_DIMENSION_BLACKLIST=PASS "
                + "source=ThaumcraftWorldGenerator.generateAll values=0,2 "
                + "queue_removed=YES no_chunk_load=YES no_rng=YES");
        helper.succeed();
    }

}

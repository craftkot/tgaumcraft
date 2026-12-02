package dev.ehtid.thaumcraft.gametest;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.blockentity.CrucibleBlockEntity;
import dev.ehtid.thaumcraft.port.core.LegacyCrucibleHeat;
import dev.ehtid.thaumcraft.registry.CrucibleBubbleSoundRegistration;
import dev.ehtid.thaumcraft.registry.ThaumcraftBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.PlayLevelSoundEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/** Verifies the original BETA26 bubble sound is emitted only when crucible aspects are added. */
@GameTestHolder(ThaumcraftPort.MOD_ID)
@EventBusSubscriber(modid = ThaumcraftPort.MOD_ID, bus = EventBusSubscriber.Bus.GAME)
public final class CrucibleBubbleSoundGameTests {
    private record CaptureKey(Level level, BlockPos pos) {}
    private record Observed(Vec3 position, SoundSource source, float volume, float pitch) {}

    private static final Map<CaptureKey, AtomicReference<Observed>> CAPTURES =
            new ConcurrentHashMap<>();

    private CrucibleBubbleSoundGameTests() {}

    @SubscribeEvent
    public static void onSound(PlayLevelSoundEvent.AtPosition event) {
        if (event.getSound() == null
                || event.getSound().value() != CrucibleBubbleSoundRegistration.SOUND) return;
        CaptureKey key = new CaptureKey(event.getLevel(), BlockPos.containing(event.getPosition()));
        AtomicReference<Observed> capture = CAPTURES.get(key);
        if (capture != null) {
            capture.set(new Observed(event.getPosition(), event.getSource(),
                    event.getNewVolume(), event.getNewPitch()));
        }
    }

    @SuppressWarnings("deprecation")
    @PrefixGameTestTemplate(false)
    @GameTest(template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID, timeoutTicks = 40)
    public static void droppedIronInBoilingCruciblePlaysOriginalBubbleSound(GameTestHelper helper) {
        if (readPhase(helper)) return;
        ServerLevel level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(4, 2, 4));
        level.setBlock(pos.below(), Blocks.MAGMA_BLOCK.defaultBlockState(), 3);
        level.setBlock(pos, ThaumcraftBlocks.CRUCIBLE.get().defaultBlockState(), 3);
        CrucibleBlockEntity crucible = requireCrucible(level, pos);
        if (!crucible.fillBucket()) throw new AssertionError("Could not fill test Crucible");
        BlockState state = level.getBlockState(pos);
        for (int tick = 0; tick <= LegacyCrucibleHeat.BOILING_THRESHOLD; tick++) {
            CrucibleBlockEntity.serverTick(level, pos, state, crucible);
        }
        if (!crucible.boiling()) throw new AssertionError("Magma did not bring the Crucible to boiling");

        CaptureKey key = new CaptureKey(level, pos);
        AtomicReference<Observed> capture = new AtomicReference<>();
        if (CAPTURES.putIfAbsent(key, capture) != null)
            throw new AssertionError("Duplicate Crucible sound capture key " + pos);
        try {
            ItemEntity item = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.5D,
                    pos.getZ() + 0.5D, new ItemStack(Items.IRON_INGOT));
            item.setDeltaMovement(Vec3.ZERO);
            if (!level.addFreshEntity(item)) throw new AssertionError("Could not spawn iron test item");
            level.getBlockState(pos).entityInside(level, pos, item);

            Observed observed = capture.get();
            if (observed == null) throw new AssertionError("No BETA26 bubble sound event was emitted");
            if (!item.isRemoved()) throw new AssertionError("Dissolved iron item entity was not consumed");
            if (crucible.getAspects().visSize() <= 0)
                throw new AssertionError("Iron dissolution did not add any aspects");
            if (observed.source() != SoundSource.BLOCKS)
                throw new AssertionError("Bubble sound category must be BLOCKS: " + observed.source());
            if (Math.abs(observed.volume() - 0.2F) > 0.0001F)
                throw new AssertionError("Bubble sound volume differs from BETA26: " + observed.volume());
            if (observed.pitch() < 1.0F || observed.pitch() >= 1.4F)
                throw new AssertionError("Bubble sound pitch outside BETA26 [1.0,1.4): " + observed.pitch());
            if (observed.position().distanceTo(Vec3.atCenterOf(pos)) > 0.001D)
                throw new AssertionError("Bubble sound was not emitted at the Crucible center: "
                        + observed.position());
            System.out.println("TC_GAMETEST_CRUCIBLE_BUBBLE_SOUND=PASS source=BLOCKS volume=0.2 "
                    + "pitch=1.0..1.4 clips=4");
            helper.succeed();
        } finally {
            CAPTURES.remove(key, capture);
        }
    }

    @SuppressWarnings("deprecation")
    @PrefixGameTestTemplate(false)
    @GameTest(template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID, timeoutTicks = 40)
    public static void coldCrucibleDoesNotPlayBubbleSound(GameTestHelper helper) {
        if (readPhase(helper)) return;
        ServerLevel level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(4, 2, 4));
        level.setBlock(pos, ThaumcraftBlocks.CRUCIBLE.get().defaultBlockState(), 3);
        CrucibleBlockEntity crucible = requireCrucible(level, pos);
        if (!crucible.fillBucket()) throw new AssertionError("Could not fill cold test Crucible");

        CaptureKey key = new CaptureKey(level, pos);
        AtomicReference<Observed> capture = new AtomicReference<>();
        if (CAPTURES.putIfAbsent(key, capture) != null)
            throw new AssertionError("Duplicate Crucible sound capture key " + pos);
        try {
            ItemEntity item = new ItemEntity(level, pos.getX() + 0.5D, pos.getY() + 0.5D,
                    pos.getZ() + 0.5D, new ItemStack(Items.IRON_INGOT));
            item.setDeltaMovement(Vec3.ZERO);
            if (!level.addFreshEntity(item)) throw new AssertionError("Could not spawn cold iron test item");
            level.getBlockState(pos).entityInside(level, pos, item);

            if (capture.get() != null)
                throw new AssertionError("Cold Crucible must not play the bubble sound");
            if (item.isRemoved() || item.getItem().getCount() != 1)
                throw new AssertionError("Cold Crucible consumed an item without boiling");
            if (crucible.getAspects().visSize() != 0)
                throw new AssertionError("Cold Crucible gained aspects without boiling");
            System.out.println("TC_GAMETEST_CRUCIBLE_BUBBLE_SOUND_COLD_REJECT=PASS "
                    + "no_sound=YES item_preserved=YES");
            helper.succeed();
        } finally {
            CAPTURES.remove(key, capture);
        }
    }

    private static boolean readPhase(GameTestHelper helper) {
        if (!"read".equals(System.getenv("TC_AURA_COLD_RESTART_PHASE"))) return false;
        System.out.println("TC_GAMETEST_CRUCIBLE_BUBBLE_SOUND_SKIPPED_PHASE=read");
        helper.succeed();
        return true;
    }

    private static CrucibleBlockEntity requireCrucible(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof CrucibleBlockEntity crucible) return crucible;
        throw new AssertionError("Crucible block entity was not created at " + pos);
    }
}

package dev.ehtid.thaumcraft.gametest;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.blockentity.AlembicBlockEntity;
import dev.ehtid.thaumcraft.item.PhialItem;
import dev.ehtid.thaumcraft.registry.ThaumcraftBlocks;
import dev.ehtid.thaumcraft.registry.ThaumcraftItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Executes the actual PhialItem.useOn path against a production Alembic block entity. */
@GameTestHolder(ThaumcraftPort.MOD_ID)
public final class AlembicPhialGameTests {
    private AlembicPhialGameTests() {}

    @PrefixGameTestTemplate(false)
    @GameTest(
            template = "crystal_spread_empty",
            templateNamespace = ThaumcraftPort.MOD_ID,
            timeoutTicks = 40
    )
    public static void emptyPhialWithdrawsTenFromAlembic(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(8, 2, 8));
        if (!level.setBlock(pos, ThaumcraftBlocks.ALEMBIC.get().defaultBlockState(), 3))
            throw new AssertionError("Could not place the Alembic fixture");
        if (!(level.getBlockEntity(pos) instanceof AlembicBlockEntity alembic))
            throw new AssertionError("Alembic did not create its production block entity");

        add(alembic, "aer", 12);
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, PhialItem.emptyPhial());

        InteractionResult result = use(player, pos);
        if (result != InteractionResult.SUCCESS)
            throw new AssertionError("An empty phial did not extract a full Alembic dose: " + result);
        ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
        if (!held.is(ThaumcraftItems.PHIAL.get())
                || !"aer".equals(PhialItem.containedAspect(held))
                || PhialItem.containedAmount(held) != PhialItem.CAPACITY
                || held.getCount() != 1)
            throw new AssertionError("Alembic extraction did not replace the empty phial with 10 Aer");
        if (!"aer".equals(alembic.snapshot().aspect()) || alembic.snapshot().amount() != 2)
            throw new AssertionError("Alembic did not retain the exact 2-unit remainder");

        player.setItemInHand(InteractionHand.MAIN_HAND, PhialItem.emptyPhial());
        result = use(player, pos);
        if (result != InteractionResult.PASS || alembic.snapshot().amount() != 2
                || PhialItem.containedAspect(player.getItemInHand(InteractionHand.MAIN_HAND)) != null)
            throw new AssertionError("An Alembic with only 2 units must reject extraction without mutation");

        add(alembic, "aer", 7);
        player.setItemInHand(InteractionHand.MAIN_HAND, PhialItem.emptyPhial());
        result = use(player, pos);
        if (result != InteractionResult.PASS || alembic.snapshot().amount() != 9)
            throw new AssertionError("An Alembic with 9 units must reject extraction without mutation");

        add(alembic, "aer", 3);
        ItemStack filled = PhialItem.filledPhial("aer");
        player.setItemInHand(InteractionHand.MAIN_HAND, filled);
        result = use(player, pos);
        if (result != InteractionResult.PASS || alembic.snapshot().amount() != 12
                || PhialItem.containedAmount(player.getItemInHand(InteractionHand.MAIN_HAND)) != 10)
            throw new AssertionError("BETA26 filled phials must not deposit into an Alembic");

        System.out.println("TC_GAMETEST_PHIAL_ALEMBIC=PASS source=ItemPhial.onItemUseFirst dose=10 remainder=2 insufficient=2,9 rejected filled=NOOP");
        helper.succeed();
    }

    private static void add(AlembicBlockEntity alembic, String aspect, int amount) {
        for (int i = 0; i < amount; i++) {
            if (!alembic.acceptFromSmelter(aspect))
                throw new AssertionError("Could not seed Alembic fixture: " + aspect + " x" + amount);
        }
    }

    private static InteractionResult use(Player player, BlockPos pos) {
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        return ThaumcraftItems.PHIAL.get().useOn(
                new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
    }
}

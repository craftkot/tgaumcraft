package dev.ehtid.thaumcraft.item;

import dev.ehtid.thaumcraft.port.core.AspectRegistry;
import dev.ehtid.thaumcraft.blockentity.AlembicBlockEntity;
import dev.ehtid.thaumcraft.blockentity.EssentiaJarBlockEntity;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;
import dev.ehtid.thaumcraft.registry.ThaumcraftItems;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.CustomModelData;

import java.util.List;

/**
 * Faithful 1.21 ItemStack representation of BETA26 ItemPhial's two metadata
 * variants: 0=empty, 1=filled. ItemPhial.makeFilledPhial(aspect) stores ten
 * points in the exact original AspectList {Aspects:[{key,amount}]} layout.
 *
 * BETA26 Alembic extraction and jar transfer are server-authoritative; a
 * phial never creates essentia when the target cannot supply or accept a full dose.
 */
public final class PhialItem extends Item {
    public static final int CAPACITY = 10;
    private static final AspectRegistry BUILTIN = new AspectRegistry();

    public PhialItem(Properties properties) {
        super(properties);
    }

    public static ItemStack emptyPhial() {
        ItemStack stack = new ItemStack(ThaumcraftItems.PHIAL.get());
        stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(0));
        return stack;
    }

    /** Original BETA26 ItemPhial.makeFilledPhial(aspect): exactly ten essentia. */
    public static ItemStack filledPhial(String aspectTag) {
        return makePhial(aspectTag, CAPACITY);
    }

    /** Original ItemPhial.makePhial(aspect, amount) for partly filled jars. */
    public static ItemStack makePhial(String aspectTag, int amount) {
        if (aspectTag == null || BUILTIN.get(aspectTag) == null)
            throw new IllegalArgumentException("unregistered BETA26 phial aspect: " + aspectTag);
        if (amount <= 0 || amount > CAPACITY)
            throw new IllegalArgumentException("invalid phial essentia amount: " + amount);
        ItemStack stack = new ItemStack(ThaumcraftItems.PHIAL.get());
        CompoundTag aspect = new CompoundTag();
        aspect.putString("key", aspectTag);
        aspect.putInt("amount", amount);
        ListTag list = new ListTag();
        list.add(aspect);
        CompoundTag content = new CompoundTag();
        content.put("Aspects", list);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(content));
        stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(1));
        return stack;
    }

    /** BETA26 getAspects returns NULL for an empty or malformed phial. */
    public static String containedAspect(ItemStack stack) {
        if (stack.isEmpty() || !stack.is(ThaumcraftItems.PHIAL.get())) return null;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null || data.isEmpty()) return null;
        CompoundTag nbt = data.copyTag();
        if (!nbt.contains("Aspects", Tag.TAG_LIST)) return null;
        ListTag contents = nbt.getList("Aspects", Tag.TAG_COMPOUND);
        if (contents.size() != 1) return null;
        CompoundTag entry = contents.getCompound(0);
        if (!entry.contains("key", Tag.TAG_STRING)
                || !entry.contains("amount", Tag.TAG_INT)
                || entry.getInt("amount") <= 0
                || entry.getInt("amount") > CAPACITY) return null;
        String aspect = entry.getString("key");
        return BUILTIN.get(aspect) == null ? null : aspect;
    }

    /** Exact saved essentia amount (0 for empty or invalid NBT). */
    public static int containedAmount(ItemStack stack) {
        if (containedAspect(stack) == null) return 0;
        return stack.get(DataComponents.CUSTOM_DATA).copyTag()
                .getList("Aspects", Tag.TAG_COMPOUND).getCompound(0).getInt("amount");
    }

    /**
     * One genuine glass phial transfers EXACTLY ten essentia from a jar.
     * A filled/part-filled phial may return its recorded 1..10 units.
     * The server debits the real jar BEFORE exchanging one held item; a
     * partially filled target, mismatched aspect or blocked label cannot
     * create/discard essentia. Creative players also exchange one bottle
     * rather than producing free essentia from an inexhaustible full one.
     */
    @Override
    public InteractionResult useOn(UseOnContext context) {
        var target = context.getLevel().getBlockEntity(context.getClickedPos());
        if (target instanceof AlembicBlockEntity alembic)
            return useOnAlembic(context, alembic);
        if (!(target instanceof EssentiaJarBlockEntity jar)) return InteractionResult.PASS;
        Player player = context.getPlayer();
        if (player == null || context.getItemInHand().isEmpty()) return InteractionResult.PASS;
        if (!player.mayUseItemAt(context.getClickedPos(),
                context.getClickedFace(), context.getItemInHand()))
            return InteractionResult.FAIL;
        // Bad legacy Aspects NBT must not silently turn a corrupted or
        // add-on phial into an empty bottle that can extract 10 new units.
        CustomData legacyPayload = context.getItemInHand().get(DataComponents.CUSTOM_DATA);
        if (legacyPayload != null && legacyPayload.copyTag().contains("Aspects")
                && containedAspect(context.getItemInHand()) == null)
            return InteractionResult.PASS;
        String phialAspect = containedAspect(context.getItemInHand());
        int phialAmount = containedAmount(context.getItemInHand());

        if (phialAspect == null) {
            var current = jar.snapshot();
            if (current.aspect() == null || current.amount() < CAPACITY)
                return InteractionResult.PASS;
            if (context.getLevel().isClientSide()) return InteractionResult.SUCCESS;
            if (!jar.drawIntoPhial(current.aspect(), CAPACITY))
                return InteractionResult.FAIL;
            exchangeOne(player, context.getHand(), filledPhial(current.aspect()));
            dev.ehtid.thaumcraft.util.ThaumcraftSmokeAudit.mark("PHIAL_JAR_WITHDRAWN");
            return InteractionResult.SUCCESS;
        }

        if (phialAmount <= 0 || !jar.canReceivePhial(phialAspect, phialAmount))
            return InteractionResult.PASS;
        if (context.getLevel().isClientSide()) return InteractionResult.SUCCESS;
        if (!jar.receivePhial(phialAspect, phialAmount))
            return InteractionResult.FAIL;
        exchangeOne(player, context.getHand(), emptyPhial());
        dev.ehtid.thaumcraft.util.ThaumcraftSmokeAudit.mark("PHIAL_JAR_DEPOSITED");
        return InteractionResult.SUCCESS;
    }

    /**
     * BETA26 ItemPhial.onItemUseFirst: only an empty phial draws a complete
     * ten-unit dose from an Alembic. Filled phials are not deposited there.
     */
    private InteractionResult useOnAlembic(UseOnContext context, AlembicBlockEntity alembic) {
        Player player = context.getPlayer();
        if (player == null || context.getItemInHand().isEmpty()) return InteractionResult.PASS;
        if (!player.mayUseItemAt(context.getClickedPos(),
                context.getClickedFace(), context.getItemInHand()))
            return InteractionResult.FAIL;

        CustomData legacyPayload = context.getItemInHand().get(DataComponents.CUSTOM_DATA);
        if (legacyPayload != null && legacyPayload.copyTag().contains("Aspects")
                && containedAspect(context.getItemInHand()) == null)
            return InteractionResult.PASS;
        if (containedAspect(context.getItemInHand()) != null) return InteractionResult.PASS;

        var current = alembic.snapshot();
        if (current.aspect() == null || current.amount() < CAPACITY)
            return InteractionResult.PASS;
        if (context.getLevel().isClientSide()) return InteractionResult.SUCCESS;
        if (!alembic.drawIntoPhial(current.aspect(), CAPACITY))
            return InteractionResult.FAIL;

        exchangeOne(player, context.getHand(), filledPhial(current.aspect()));
        player.playSound(SoundEvents.BOTTLE_FILL, 0.25F, 1.0F);
        dev.ehtid.thaumcraft.util.ThaumcraftSmokeAudit.mark("PHIAL_ALEMBIC_WITHDRAWN");
        return InteractionResult.SUCCESS;
    }

    private static void exchangeOne(Player player, net.minecraft.world.InteractionHand hand,
                                    ItemStack replacement) {
        ItemStack held = player.getItemInHand(hand);
        // A single bottle stays in its original hotbar/offhand slot.
        if (held.getCount() == 1) {
            player.setItemInHand(hand, replacement);
        } else {
            held.shrink(1);
            // For stacked bottles put the exchanged item into an inventory
            // slot; if full, drop it in the world rather than destroy it.
            if (!player.getInventory().add(replacement))
                player.drop(replacement, false);
        }
        player.getInventory().setChanged();
    }

    @Override
    public Component getName(ItemStack stack) {
        String aspect = containedAspect(stack);
        return aspect == null
                ? Component.translatable("item.phial.empty.name")
                : Component.translatable("item.phial.filled.name",
                        Component.translatable("tc.aspect." + aspect));
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context,
                                List<Component> tooltip, TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltip, flag);
        String aspect = containedAspect(stack);
        if (aspect != null) {
            tooltip.add(Component.translatable("tc.aspect." + aspect)
                    .append(" (" + containedAmount(stack) + ")").withStyle(ChatFormatting.AQUA));
        }
    }
}

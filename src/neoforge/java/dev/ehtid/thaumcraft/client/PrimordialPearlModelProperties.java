package dev.ehtid.thaumcraft.client;

import dev.ehtid.thaumcraft.ThaumcraftPort;
import dev.ehtid.thaumcraft.port.core.PrimordialPearlLogic;
import dev.ehtid.thaumcraft.registry.ThaumcraftItems;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * Restores the three BETA26 ItemPrimordialPearl model forms.
 *
 * The old unnamespaced "type" predicate is moved into the Thaumcraft namespace
 * to avoid a global minecraft:type collision; its 0/1/2 values and damage
 * thresholds remain those of the original ItemPrimordialPearl property.
 */
@EventBusSubscriber(
        modid = ThaumcraftPort.MOD_ID,
        bus = EventBusSubscriber.Bus.MOD,
        value = Dist.CLIENT
)
public final class PrimordialPearlModelProperties {
    private PrimordialPearlModelProperties() {}

    @SubscribeEvent
    @SuppressWarnings("deprecation")
    public static void register(FMLClientSetupEvent event) {
        // ItemProperties is client-only and not thread-safe. The source
        // BETA26 property deliberately returns 0, 1 or 2, so the deprecated
        // non-clamped function is required; ClampedItemPropertyFunction
        // would collapse the mote value (2) to 1.
        event.enqueueWork(() -> ItemProperties.register(
                ThaumcraftItems.PRIMORDIAL_PEARL.get(),
                ResourceLocation.fromNamespaceAndPath(ThaumcraftPort.MOD_ID, "type"),
                (stack, level, entity, seed) ->
                        (float) PrimordialPearlLogic.formForDamage(stack.getDamageValue()).ordinal()
        ));
    }
}

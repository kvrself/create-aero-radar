package com.lowtierchud.aeroradar.registry;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.function.Supplier;

import static com.lowtierchud.aeroradar.CreateAeroRadar.REGISTRATE;

public class AeroRadarCreativeTabs {

    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, CreateAeroRadar.MODID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> AERO_RADAR_TAB =
            addTab("main", "Create Aero Radar", AeroRadarItems.RADAR_LINK::asStack);

    private static DeferredHolder<CreativeModeTab, CreativeModeTab> addTab(String id, String name, Supplier<ItemStack> icon) {
        String itemGroupId = "itemGroup." + CreateAeroRadar.MODID + "." + id;
        REGISTRATE.addRawLang(itemGroupId, name);

        CreativeModeTab.Builder tabBuilder = CreativeModeTab.builder()
                .icon(icon)
                .displayItems(AeroRadarCreativeTabs::displayItems)
                .title(Component.translatable(itemGroupId))
                .withTabsBefore(getCreateTabOrFallback());

        return CREATIVE_TABS.register(id, tabBuilder::build);
    }

    private static void displayItems(CreativeModeTab.ItemDisplayParameters parameters, CreativeModeTab.Output output) {
        output.accept(AeroRadarBlocks.MECHANICAL_YAW_CONTROLLER.asStack());
        output.accept(AeroRadarBlocks.MECHANICAL_PITCH_CONTROLLER.asStack());
        output.accept(AeroRadarItems.RADAR_LINK.asStack());
        output.accept(AeroRadarItems.BALLISTICS_DEBUG_STICK.asStack());
        output.accept(AeroRadarItems.WHITE_MONSTER.asStack());
    }

    /** Place this tab right after Create's palettes tab, falling back if Create isn't present. */
    private static ResourceKey<CreativeModeTab> getCreateTabOrFallback() {
        try {
            Class<?> clazz = Class.forName("com.simibubi.create.AllCreativeModeTabs");
            var field = clazz.getField("PALETTES_CREATIVE_TAB");
            Object palettesTab = field.get(null);

            var getKeyMethod = palettesTab.getClass().getMethod("getKey");
            @SuppressWarnings("unchecked")
            ResourceKey<CreativeModeTab> key =
                    (ResourceKey<CreativeModeTab>) getKeyMethod.invoke(palettesTab);

            return key;
        } catch (Throwable t) {
            return CreativeModeTabs.REDSTONE_BLOCKS;
        }
    }

    public static void register(IEventBus eventBus) {
        CreateAeroRadar.getLogger().info("Registering Creative Tabs!");
        CREATIVE_TABS.register(eventBus);
    }
}

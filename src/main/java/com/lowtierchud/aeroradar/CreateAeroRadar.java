package com.lowtierchud.aeroradar;

import com.lowtierchud.aeroradar.client.WhiteMonsterShaderHandler;
import com.lowtierchud.aeroradar.config.AeroRadarConfigs;
import com.lowtierchud.aeroradar.config.AeroRadarConfigsClient;
import com.lowtierchud.aeroradar.item.RadarLinkItem;
import com.lowtierchud.aeroradar.registry.AeroRadarBlockEntities;
import com.lowtierchud.aeroradar.registry.AeroRadarBlocks;
import com.lowtierchud.aeroradar.registry.AeroRadarCreativeTabs;
import com.lowtierchud.aeroradar.registry.AeroRadarEffects;
import com.lowtierchud.aeroradar.registry.AeroRadarItems;
import com.mojang.logging.LogUtils;
import com.simibubi.create.foundation.data.CreateRegistrate;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

@Mod(CreateAeroRadar.MODID)
public class CreateAeroRadar {

    public static final String MODID = "create_aero_radar";
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final CreateRegistrate REGISTRATE = CreateRegistrate.create(MODID)
            .defaultCreativeTab((ResourceKey<CreativeModeTab>) null);

    public CreateAeroRadar(IEventBus modEventBus, ModContainer container) {
        LOGGER.info("Initializing Create Aero Radar");

        REGISTRATE.registerEventListeners(modEventBus);

        // Tuning config (Create-styled GUI). Register the spec before the client screen hook reads it.
        AeroRadarConfigs.register(container);
        modEventBus.addListener(AeroRadarConfigs::onLoad);
        modEventBus.addListener(AeroRadarConfigs::onReload);
        if (FMLEnvironment.dist.isClient()) {
            AeroRadarConfigsClient.init(container);
        }

        AeroRadarBlocks.register();
        AeroRadarBlockEntities.register();
        AeroRadarEffects.register(modEventBus);
        AeroRadarItems.register();
        AeroRadarCreativeTabs.register(modEventBus);

        // Radar Link is bound entirely addon-side via a static @SubscribeEvent handler.
        NeoForge.EVENT_BUS.register(RadarLinkItem.class);
        if (FMLEnvironment.dist.isClient()) {
            NeoForge.EVENT_BUS.register(WhiteMonsterShaderHandler.class);
        }
    }

    public static ResourceLocation asResource(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }

    public static Logger getLogger() {
        return LOGGER;
    }
}

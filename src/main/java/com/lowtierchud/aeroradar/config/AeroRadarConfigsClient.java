package com.lowtierchud.aeroradar.config;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import net.createmod.catnip.config.ui.BaseConfigScreen;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Client-only: hooks our server config into the shared Create config GUI so the "Config" button next to Create Aero
 * Radar in the Mods list opens the familiar Create-styled screen. Must only be class-loaded on the client (the caller
 * guards with {@code FMLEnvironment.dist}), since it references client GUI types.
 */
public final class AeroRadarConfigsClient {

    private AeroRadarConfigsClient() {}

    public static void init(ModContainer container) {
        // Give the screen our spec + a button label so it renders with Create's styling instead of a generic list.
        BaseConfigScreen.setDefaultActionFor(CreateAeroRadar.MODID, base -> base
                .withButtonLabels("", "", "Settings")
                .withSpecs(null, null, AeroRadarConfigs.server().specification));

        // Route the Mods-menu "Config" button to that screen. Cast disambiguates the (Class, T) overload from
        // (Class, Supplier<T>) - without it the nested lambda is ambiguous since both targets are functional interfaces.
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (IConfigScreenFactory) (modContainer, parent) -> new BaseConfigScreen(parent, CreateAeroRadar.MODID));
    }
}

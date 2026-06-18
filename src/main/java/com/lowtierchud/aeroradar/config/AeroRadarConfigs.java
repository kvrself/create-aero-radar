package com.lowtierchud.aeroradar.config;

import net.createmod.catnip.config.ConfigBase;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.apache.commons.lang3.tuple.Pair;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Builds and registers this addon's {@link ConfigBase} configs, mirroring Create's own {@code AllConfigs} so they slot
 * into the shared Create config infrastructure (and its in-game GUI). Call {@link #register} from the mod constructor
 * and subscribe {@link #onLoad}/{@link #onReload} to the mod event bus.
 */
public final class AeroRadarConfigs {

    private AeroRadarConfigs() {}

    private static final Map<ModConfig.Type, ConfigBase> CONFIGS = new EnumMap<>(ModConfig.Type.class);
    private static AeroRadarServerConfig server;

    public static AeroRadarServerConfig server() {
        return server;
    }

    private static <T extends ConfigBase> T register(Supplier<T> factory, ModConfig.Type type) {
        Pair<T, ModConfigSpec> pair = new ModConfigSpec.Builder().configure(builder -> {
            T config = factory.get();
            config.registerAll(builder);
            return config;
        });
        T config = pair.getLeft();
        config.specification = pair.getRight();
        CONFIGS.put(type, config);
        return config;
    }

    public static void register(ModContainer container) {
        server = register(AeroRadarServerConfig::new, ModConfig.Type.SERVER);
        for (Map.Entry<ModConfig.Type, ConfigBase> entry : CONFIGS.entrySet()) {
            container.registerConfig(entry.getKey(), entry.getValue().specification);
        }
    }

    public static void onLoad(ModConfigEvent.Loading event) {
        for (ConfigBase config : CONFIGS.values()) {
            if (config.specification == event.getConfig().getSpec()) {
                config.onLoad();
            }
        }
    }

    public static void onReload(ModConfigEvent.Reloading event) {
        for (ConfigBase config : CONFIGS.values()) {
            if (config.specification == event.getConfig().getSpec()) {
                config.onReload();
            }
        }
    }
}

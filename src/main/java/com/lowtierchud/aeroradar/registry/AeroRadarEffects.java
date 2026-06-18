package com.lowtierchud.aeroradar.registry;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import com.lowtierchud.aeroradar.effect.WhiteMonsterMobEffect;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.effect.MobEffect;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public class AeroRadarEffects {

    public static final DeferredRegister<MobEffect> MOB_EFFECTS =
            DeferredRegister.create(Registries.MOB_EFFECT, CreateAeroRadar.MODID);

    public static final DeferredHolder<MobEffect, WhiteMonsterMobEffect> WHITE_MONSTER =
            MOB_EFFECTS.register("white_monster", WhiteMonsterMobEffect::new);

    public static void register(IEventBus eventBus) {
        MOB_EFFECTS.register(eventBus);
    }
}

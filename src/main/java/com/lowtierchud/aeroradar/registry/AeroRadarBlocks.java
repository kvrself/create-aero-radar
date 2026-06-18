package com.lowtierchud.aeroradar.registry;

import com.lowtierchud.aeroradar.block.controller.MechanicalAimControllerBlock;
import com.simibubi.create.foundation.data.SharedProperties;
import com.tterrag.registrate.util.entry.BlockEntry;

import static com.lowtierchud.aeroradar.CreateAeroRadar.REGISTRATE;
import static com.simibubi.create.foundation.data.TagGen.axeOrPickaxe;

public class AeroRadarBlocks {

    public static final BlockEntry<MechanicalAimControllerBlock> MECHANICAL_YAW_CONTROLLER =
            REGISTRATE.block("mechanical_yaw_controller",
                            p -> new MechanicalAimControllerBlock(p, () -> AeroRadarBlockEntities.MECHANICAL_YAW_CONTROLLER.get(), true))
                    .initialProperties(SharedProperties::softMetal)
                    .properties(p -> p.noOcclusion())
                    .properties(p -> p.strength(0.8f))
                    .transform(axeOrPickaxe())
                    .simpleItem()
                    .register();

    public static final BlockEntry<MechanicalAimControllerBlock> MECHANICAL_PITCH_CONTROLLER =
            REGISTRATE.block("mechanical_pitch_controller",
                            p -> new MechanicalAimControllerBlock(p, () -> AeroRadarBlockEntities.MECHANICAL_PITCH_CONTROLLER.get(), false))
                    .initialProperties(SharedProperties::softMetal)
                    .properties(p -> p.noOcclusion())
                    .properties(p -> p.strength(0.8f))
                    .transform(axeOrPickaxe())
                    .simpleItem()
                    .register();

    /** Calling this forces class-init so the Registrate entries above are created. */
    public static void register() {}
}

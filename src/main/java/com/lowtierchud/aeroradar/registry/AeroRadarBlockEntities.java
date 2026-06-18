package com.lowtierchud.aeroradar.registry;

import com.lowtierchud.aeroradar.block.controller.MechanicalPitchControllerBlockEntity;
import com.lowtierchud.aeroradar.block.controller.MechanicalYawControllerBlockEntity;
import com.tterrag.registrate.util.entry.BlockEntityEntry;

import static com.lowtierchud.aeroradar.CreateAeroRadar.REGISTRATE;

public class AeroRadarBlockEntities {

    public static final BlockEntityEntry<MechanicalYawControllerBlockEntity> MECHANICAL_YAW_CONTROLLER =
            REGISTRATE.blockEntity("mechanical_yaw_controller", MechanicalYawControllerBlockEntity::new)
                    .validBlocks(AeroRadarBlocks.MECHANICAL_YAW_CONTROLLER)
                    .register();

    public static final BlockEntityEntry<MechanicalPitchControllerBlockEntity> MECHANICAL_PITCH_CONTROLLER =
            REGISTRATE.blockEntity("mechanical_pitch_controller", MechanicalPitchControllerBlockEntity::new)
                    .validBlocks(AeroRadarBlocks.MECHANICAL_PITCH_CONTROLLER)
                    .register();

    /** Calling this forces class-init so the Registrate entries above are created. */
    public static void register() {}
}

package com.lowtierchud.aeroradar.block.controller;

import com.lowtierchud.aeroradar.aim.SwivelAimMath;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Drives the pitch swivel bearing: world elevation to the target (yaw-invariant). (Replaces {@code swivel_pitch.lua}.) */
public class MechanicalPitchControllerBlockEntity extends MechanicalAimControllerBlockEntity {

    public MechanicalPitchControllerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    protected double desiredAimAngleDeg(Vec3 localDirToTarget) {
        // Elevation of the aim direction in the bearing's base frame. Because the direction is already expressed in
        // that frame, a pitch turret riding a tilted/rolled yaw platform elevates correctly instead of using world-up.
        return SwivelAimMath.pitchDegToTarget(0.0, 0.0, 0.0,
                localDirToTarget.x, localDirToTarget.y, localDirToTarget.z);
    }
}

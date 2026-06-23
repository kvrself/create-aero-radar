package com.lowtierchud.aeroradar.block.controller;

import com.lowtierchud.aeroradar.aim.SwivelAimMath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/** Drives the yaw swivel bearing: world bearing on the XZ plane to the target. (Replaces {@code swivel_yaw.lua}.) */
public class MechanicalYawControllerBlockEntity extends MechanicalAimControllerBlockEntity {

    private static final int MANUAL_LOCK_BYPASS_RADIUS = 3;

    public MechanicalYawControllerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public static boolean shouldBypassSwivelBearingRedstoneLock(Level level, BlockPos bearingPos) {
        for (BlockPos pos : BlockPos.betweenClosed(
                bearingPos.offset(-MANUAL_LOCK_BYPASS_RADIUS, -MANUAL_LOCK_BYPASS_RADIUS, -MANUAL_LOCK_BYPASS_RADIUS),
                bearingPos.offset(MANUAL_LOCK_BYPASS_RADIUS, MANUAL_LOCK_BYPASS_RADIUS, MANUAL_LOCK_BYPASS_RADIUS))) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof MechanicalYawControllerBlockEntity controller
                    && controller.isManualRedstoneDriving(bearingPos)) {
                return true;
            }
        }
        return false;
    }

    // The latched face offset. A face is a BUILD property - it can't change while assembled - so it is only
    // (re)measured when the loop is near-converged (no servo lag to skew it) and held constant otherwise. Persisted
    // so a reload doesn't re-run the initial legacy-face convergence swing.
    private double faceOffsetDeg = 0.0;
    // Face-change debounce: a single measurement can never swing the turret. A DIFFERENT face must win this many
    // consecutive steady measurements before it is committed - one corrupted sample (ship lookup miss, lag spike)
    // resets the vote instead of yanking the setpoint a quarter-turn.
    private double pendingFaceOffsetDeg = 0.0;
    private int pendingFaceVotes = 0;
    private static final int FACE_CHANGE_VOTES = 10;

    /** Reject a measurement this close to the 45-degree snap boundary - ambiguous (diagonal muzzle / residual lag). */
    private static final double FACE_SNAP_DEADBAND_DEG = 30.0;

    @Override
    protected double desiredAimAngleDeg(Vec3 localDirToTarget) {
        // Heading of the aim direction in the bearing's base frame, so a carrier that yaws/tilts doesn't bias the aim.
        return SwivelAimMath.yawDegToTarget(0.0, 0.0, localDirToTarget.x, localDirToTarget.z);
    }

    /**
     * Measure the yaw heading from the rotation axis (the yaw controller's bearing center), NOT the muzzle. The muzzle
     * sits off the axis, so when the target is between the muzzle and the axis - in particular straight overhead - the
     * muzzle->target heading sweeps through a full circle and the bearing spins endlessly. The axis is the true pivot
     * the structure rotates about, so a target overhead is just the deadzone hold there instead of a runaway spin.
     */
    @Override
    protected Vec3 aimAngleOrigin(Vec3 pivotOrigin, Vec3 projectileOrigin) {
        return pivotOrigin;
    }

    /**
     * The muzzle marker tells which way the barrel actually points: the offset between where the legacy forward
     * currently points and where the barrel points (the yaw axis -> muzzle direction), snapped to 90-degree steps. A
     * barrel on the legacy forward face yields 0 = old behavior.
     *
     * <p>Measured ONLY at convergence ({@code steady}): mid-slew, the commanded angle leads the physical platform, the
     * lag shifts the raw offset across the 45-degree boundary, the face flips, the 90-degree setpoint jump commands
     * another fast slew - a self-sustaining quarter-turn oscillation. Latching between clean measurements breaks that
     * feedback entirely: first acquire converges on the legacy face, measures lag-free, swings ONCE to the marked
     * face, and every later measurement repeats the same value.
     */
    @Override
    protected double forwardFaceOffsetDeg(double forwardYawDeg, Vec3 yawAxis, Vec3 muzzleWorld, boolean steady) {
        if (getLinkedMuzzle() == null) {
            faceOffsetDeg = 0.0;
            return 0.0;
        }
        if (!steady) {
            return faceOffsetDeg;
        }
        Double barrelYaw = barrelLocalYaw(yawAxis, muzzleWorld);
        if (barrelYaw == null) {
            return faceOffsetDeg; // no usable direction signal this tick - keep the last known face
        }
        double raw = SwivelAimMath.shortestDelta(forwardYawDeg, barrelYaw);
        double snapped = Math.round(raw / 90.0) * 90.0;
        if (Math.abs(raw - snapped) > FACE_SNAP_DEADBAND_DEG) {
            pendingFaceVotes = 0;
            return faceOffsetDeg; // too close to the boundary to call - keep the latched face
        }
        if (snapped == faceOffsetDeg) {
            pendingFaceVotes = 0; // the latched face keeps being confirmed
        } else if (snapped == pendingFaceOffsetDeg) {
            if (++pendingFaceVotes >= FACE_CHANGE_VOTES) {
                faceOffsetDeg = snapped;
                pendingFaceVotes = 0;
                setChanged();
            }
        } else {
            pendingFaceOffsetDeg = snapped;
            pendingFaceVotes = 1;
        }
        return faceOffsetDeg;
    }

    /**
     * Yaw the barrel currently points at, in the bearing's BASE frame (same frame as the aim setpoint and as the
     * legacy-forward heading the offset is measured against). Source: the horizontal direction from the yaw axis to the
     * muzzle's CURRENT world position, rotated into the base frame. Because the muzzle rides the rotating structure, its
     * world position already moves with the bearing, so this heading tracks the bearing's current rotation - exactly
     * what the offset needs (the legacy-forward heading it is compared against also rotates with the bearing). The old
     * static CLICKED-FACE normal did NOT rotate, so it drifted against the rotating forward and flipped the snapped face
     * mid-track, snapping the setpoint 90/180 degrees. Null when the muzzle sits (near) on the axis (no horizontal
     * direction) - the latched face then holds.
     */
    @Nullable
    private Double barrelLocalYaw(Vec3 yawAxis, Vec3 muzzleWorld) {
        Vec3 localDir = toCarrierLocalDir(muzzleWorld.subtract(yawAxis));
        if (localDir.x * localDir.x + localDir.z * localDir.z < 0.25) {
            return null;
        }
        return SwivelAimMath.yawDegToTarget(0.0, 0.0, localDir.x, localDir.z);
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putDouble("FaceOffset", faceOffsetDeg);
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        faceOffsetDeg = tag.getDouble("FaceOffset");
    }

    @Override
    protected boolean drivesParallaxGuns() {
        return true;
    }

    @Override
    protected boolean hasYawAngularDeadzone() {
        return true;
    }

    @Override
    protected double manualRedstoneRpm() {
        if (level == null) {
            return 0.0;
        }
        int left = sideSignal(Direction.WEST);
        int right = sideSignal(Direction.EAST);
        return redstoneSignalToRpm(right) - redstoneSignalToRpm(left);
    }

    private int sideSignal(Direction side) {
        BlockPos inputPos = worldPosition.relative(side);
        Direction fromInputToController = side.getOpposite();
        return Math.max(level.getSignal(inputPos, fromInputToController),
                level.getDirectSignal(inputPos, fromInputToController));
    }

    private static double redstoneSignalToRpm(int signal) {
        if (signal <= 0) {
            return 0.0;
        }
        if (signal == 1) {
            return 1.0;
        }
        return (signal - 1) * 16.0;
    }

    @Override
    protected double deadzoneDistanceSqr(Vec3 origin, Vec3 target) {
        // Yaw slew rate scales with HORIZONTAL closeness: a high overhead pass still demands a near-instant 180-degree
        // flip, so altitude must not let it escape the deadzone the way a 3D distance test would.
        double dx = target.x - origin.x;
        double dz = target.z - origin.z;
        return dx * dx + dz * dz;
    }
}

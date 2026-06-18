package com.lowtierchud.aeroradar.block.controller;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import com.lowtierchud.aeroradar.aim.SwivelAimMath;
import com.lowtierchud.aeroradar.config.AeroRadarConfigs;
import com.lowtierchud.aeroradar.config.AeroRadarServerConfig;
import com.lowtierchud.aeroradar.link.CbcFixedMounts;
import com.lowtierchud.aeroradar.link.RadarTargeting;
import com.happysg.radar.compat.vs2.SableUtils;
import com.simibubi.create.content.kinetics.base.GeneratingKineticBlockEntity;
import com.simibubi.create.content.kinetics.base.IRotate;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlockEntity;
import dev.simulated_team.simulated.service.SimConfigService;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Base for the Mechanical Yaw / Pitch Controllers. Drives an adjacent Simulated swivel bearing to point at the
 * track of a linked Create Radar, replacing {@code swivel_yaw.lua} / {@code swivel_pitch.lua} + the Sequenced
 * Gearshift + the ComputerCraft computer.
 *
 * <h3>Why this is a generating source gated by player power</h3>
 * The swivel bearing has no angle setter - it integrates its kinetic input speed into its commanded angle. In
 * Create's model, the only way to set a network's speed is to be its source. So this block generates the bearing's
 * rotation, but only while the player feeds real rotation into it (see {@link #availablePower()}), and the aiming
 * speed is capped by that input - so a stronger/faster Create drivetrain aims faster. No power -> no aiming. This is
 * the same shape as Create's Rotation Speed Controller (powered input -> controlled output), just radar-driven.
 */
public abstract class MechanicalAimControllerBlockEntity extends GeneratingKineticBlockEntity {

    // --- per-turret calibration (the Lua CONFIG block) ---
    private double sign = -1.0;         // YAW_SIGN / PITCH_SIGN: the swivel's rotation is mirrored vs world yaw (Lua used -1)
    private double trimDeg = 0.0;       // OFFSET
    private double minDeg = 0.0;        // arc limit lo (min == max -> full circle)
    private double maxDeg = 0.0;        // arc limit hi
    private double tolDeg = 0.25;       // settle band
    @Nullable
    private BlockPos pivotOffset = null;       // controller -> bearing axis (the Lua PIVOT); null = use bearing center
    @Nullable
    private BlockPos linkedRadarPos = null;
    @Nullable
    private BlockPos linkedMuzzlePos = null;
    @Nullable
    private Direction linkedMuzzleFace = null; // clicked face at link time: which side of the build is the barrel
    @Nullable
    private BlockPos parallaxGunA = null;
    @Nullable
    private BlockPos parallaxGunB = null;

    // --- runtime ---
    private float generatedSpeed = 0f;
    @Nullable
    private BlockPos cachedBearingPos = null; // bearing we drive; reached via Create gearing so it need not be adjacent
    private double smoothedRpm = 0.0;          // low-passed commanded speed, for smooth ease-in/out
    private double smoothedDesired = Double.NaN; // low-passed aim angle, kills setpoint jitter (esp. close-range pitch)
    private double prevDesired = Double.NaN;    // last tick's desired bearing angle, for the feed-forward rate term
    private double prevCurrent = Double.NaN;    // last tick's bearing angle, to measure how the ANGLE (not just the cog) responded
    private double lastInputSign = 1.0;         // sticky aim-orientation sign, so wobbling input power can't chatter it
    private double driveSign = -1.0;            // loop parity (b*m): the sign that makes the bearing ANGLE move toward target; auto-measured per build, persisted
    private float lastCommanded = 0f;           // last speed we generated, used to measure how the bearing actually responded
    private boolean driveSignLocked = false;    // once parity is confidently measured we latch it (gravity back-drive must not re-flip it)
    private double candidateSign = -1.0;        // sign currently winning the calibration vote
    private int signVotes = 0;                  // consecutive strong-signal measurements agreeing with candidateSign
    private static final int DRIVE_SIGN_LOCK_VOTES = 5; // agreements needed before we trust + lock the parity
    private static final double DRIVE_SIGN_DECISIVE_DEG = 2.0; // min angle move (deg/tick) for a clean, command-dominated parity sample
    private boolean inDeadzone = false;        // deadzone hysteresis state: entered at the radius, left at 115% of it
    private static final double DEADZONE_EXIT_FACTOR = 1.15;

    // Last-tick loop state, captured for the status report - the report must show what the LOOP actually saw, not a
    // parallel recomputation that can disagree with it.
    private String lastLoopState = "not ticked yet";
    private double lastDesiredDeg = Double.NaN;
    private double lastErrDeg = Double.NaN;
    @Nullable
    private Vec3 lastLoopTarget = null;

    // Motion is shaped by an adaptive output low-pass: the closer to the target (smaller error), the heavier the
    // damping, so tiny corrections glide instead of stepping; big swings get light damping so catch-up stays fast.
    // "Reduce speed when the angle barely changes without losing accuracy" - the steady-state error is still driven
    // out by feed-forward + proportional, the low-pass only shapes how the SPEED ramps. All gains live in
    // AeroRadarConfigs (Mods menu -> Create Aero Radar -> Settings -> motion); read live each tick.

    protected MechanicalAimControllerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    /**
     * Aim angle (degrees) this controller should drive its bearing to, given the direction from the aim origin to the
     * target expressed in the bearing's OWN base frame (see {@link #toCarrierLocalDir}). Working in that frame - not
     * world - is what keeps the aim correct when the whole turret rides a sub-level that is itself yawed/pitched/rolled:
     * the bearing integrates its angle in its base frame, so the setpoint must live there too.
     */
    protected abstract double desiredAimAngleDeg(Vec3 localDirToTarget);

    /**
     * World point the aim ANGLE is measured from. Defaults to the projectile origin (the muzzle) so close-range
     * parallax is honored. Yaw overrides this to the rotation axis: a yaw angle taken from the muzzle - which sits
     * OFF the axis - spins through every heading when the target passes between the muzzle and the axis (e.g. directly
     * overhead), making the turret whirl non-stop. Measured from the axis instead, "overhead" is simply the deadzone
     * hold. The muzzle still drives the intercept/ballistics solve; only the pointing reference moves to the axis.
     */
    protected Vec3 aimAngleOrigin(Vec3 pivotOrigin, Vec3 projectileOrigin) {
        return projectileOrigin;
    }

    /**
     * Rotate a WORLD-space direction into the frame of the sub-level this controller (and the bearing it drives) sits
     * on. The swivel bearing integrates {@code getTargetAngleDegrees()} relative to its own base, so a base that is
     * itself reoriented by a carrying ship (the turret mounted on a moving vehicle, or a pitch turret riding the yaw
     * platform) makes a world-frame setpoint drift off by the ship's pose. Converting the aim direction into the base
     * frame first lets the fixed {@code trim}/{@code sign} stay pure build constants. No sub-level (or Sable absent) =
     * identity, so plain world-anchored turrets are unaffected.
     */
    protected Vec3 toCarrierLocalDir(Vec3 worldDir) {
        if (level == null) {
            return worldDir;
        }
        SubLevelAccess ship = SableUtils.getShipManagingPos(level, worldPosition);
        return ship == null ? worldDir : SableUtils.getShipVecDirectionTransform(worldDir, ship);
    }

    /**
     * Local angular offset (degrees) from the structure's legacy "forward" to the face the player marked with the
     * muzzle marker; subtracted from the world setpoint so the MARKED face tracks the target instead of the
     * assembly-time default (-Z). Default 0 keeps the legacy forward.
     *
     * @param forwardYawDeg world yaw the legacy forward points at right now (recovered from the bearing angle)
     * @param yawAxis       world position of the rotation axis (the aim pivot)
     * @param muzzleWorld   the resolved aim origin - the muzzle marker's world position when one is linked and
     *                      mappable, otherwise equal to {@code yawAxis} (which carries no face information)
     * @param steady        true only when the loop was near-converged last tick. {@code forwardYawDeg} comes from the
     *                      COMMANDED angle while the muzzle position is PHYSICAL, so mid-slew servo lag skews the
     *                      measurement (past 45 degrees it flips the snapped face and the setpoint chases itself into
     *                      a permanent 90-degree oscillation). Overriders must only re-measure when this is true.
     */
    protected double forwardFaceOffsetDeg(double forwardYawDeg, Vec3 yawAxis, Vec3 muzzleWorld, boolean steady) {
        return 0.0;
    }

    /** Max |loop error| (deg) at which the face-offset measurement is trusted - lag-free enough to snap a face. */
    private static final double FACE_MEASURE_MAX_ERR_DEG = 5.0;

    protected boolean drivesParallaxGuns() {
        return false;
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide()) {
            return;
        }

        AeroRadarServerConfig cfg = AeroRadarConfigs.server();
        SwivelBearingBlockEntity bearing = findAdjacentBearing();
        double power = availablePower();
        double powerRpm = Math.abs(power);                 // magnitude = aiming speed gate
        // The bearing integrates its angle from the cog speed CLAMPED to Simulated's maxSwivelBearingSpeed - commanding
        // more only grinds the cog visually while the angle (and our deg/tick model) advances at the cap. Stay inside it.
        double bearingMaxRpm = SimConfigService.INSTANCE.server().blocks.maxSwivelBearingSpeed.getF();
        if (bearingMaxRpm > 0.0) {
            powerRpm = Math.min(powerRpm, bearingMaxRpm);
        }
        // Direction = aim orientation (reverse the shaft to flip). Hysteresis: only re-latch the sign when the input is
        // clearly spinning, so a drivetrain that wobbles across ~0 (e.g. the pitch turret's sub-level transmission)
        // can't chatter the sign and jerk the aim back and forth.
        if (power > 1.0) lastInputSign = 1.0;
        else if (power < -1.0) lastInputSign = -1.0;
        double inputSign = lastInputSign;
        Vec3 pivotOrigin = bearing == null ? worldPosition.getCenter() : aimPivot(bearing);
        Vec3 projectileOrigin = projectileOrigin(pivotOrigin);
        // The point the aim angle is measured from. Yaw uses the rotation axis (not the muzzle), so the deadzone's
        // overhead-hold must be centered there too: the singularity that makes the heading whirl is at the axis, so
        // hold whenever the target is within the deadzone radius of THIS point. Ballistics still use the muzzle below.
        Vec3 aimOrigin = aimAngleOrigin(pivotOrigin, projectileOrigin);
        Vec3 target = (linkedRadarPos != null)
                ? RadarTargeting.bestTrackPosition(level, linkedRadarPos, projectileOrigin, linkedMuzzlePos) : null;
        if (target != null && isInsideDeadzone(aimOrigin, target, cfg)) {
            target = null;
        }

        // Diagnostics: enable debug logging for this class to see link/target state without spamming server logs.
        if (level.getGameTime() % 20 == 0 && CreateAeroRadar.getLogger().isDebugEnabled()) {
            CreateAeroRadar.getLogger().debug("[AeroRadar] {} axis={} bearing={} (axis-matched) powerRpm={} linkedRadar={} target={}",
                    worldPosition, getBlockState().getValue(RotatedPillarKineticBlock.AXIS),
                    cachedBearingPos, powerRpm, linkedRadarPos, target);
            if (target == null && linkedRadarPos != null) {
                CreateAeroRadar.getLogger().debug("[AeroRadar]   {}", RadarTargeting.debugStatus(level, linkedRadarPos));
            }
        }

        // Need a bearing, real player power, and a target - otherwise hold. Ease the drive down to a stop rather than
        // cutting it dead (smooth), and forget the target's last angle so re-acquiring doesn't fire a feed-forward kick.
        if (bearing == null || powerRpm <= 0.0 || target == null) {
            lastLoopState = bearing == null ? "holding: no bearing"
                    : powerRpm <= 0.0 ? "holding: no input power" : "holding: no target";
            lastLoopTarget = target;
            lastDesiredDeg = Double.NaN;
            lastErrDeg = Double.NaN;
            driveParallaxGuns(null, cfg);
            prevDesired = Double.NaN;
            prevCurrent = Double.NaN; // gap in driving -> next angle delta isn't a valid parity sample
            smoothedDesired = Double.NaN;
            smoothedRpm += cfg.speedSmoothingFast.getF() * (0.0 - smoothedRpm);
            if (Math.abs(smoothedRpm) < 0.05) smoothedRpm = 0.0;
            float held = (float) (driveSign * smoothedRpm);
            commandSpeed(held);
            lastCommanded = held;
            return;
        }

        // Aim in the bearing's OWN base frame: rotate the world aim direction into the sub-level the controller rides,
        // so a tilted/spinning carrier doesn't throw the setpoint off (the bearing integrates its angle in that frame).
        Vec3 localDirToTarget = toCarrierLocalDir(target.subtract(aimOrigin));
        double aimAngle = desiredAimAngleDeg(localDirToTarget);
        driveParallaxGuns(target, cfg);
        // The bearing only lets its commanded angle change as fast as its cog spins, so we drive it kinetically (like
        // the Lua's gearshift fed the cog).
        double current = bearing.getTargetAngleDegrees();
        // The input shaft's spin direction (inputSign) flips the world->bearing mapping, so reversing the rotation
        // source in-game mirrors the aim convention. It folds into the setpoint (not the drive) so the loop stays
        // stable - flipping the drive instead would chase the 180-degree antipode.
        double signEff = sign * inputSign;
        // Muzzle-defined forward: the muzzle marker picks WHICH face of the structure tracks the target, instead of
        // the assembly-time default. The offset compares where the legacy forward points (from the bearing angle)
        // with where the muzzle physically sits - only measurable lag-free near convergence (lastErrDeg is still
        // LAST tick's error here), so the hook latches its value between clean measurements.
        boolean faceMeasureSteady = !Double.isNaN(lastErrDeg) && Math.abs(lastErrDeg) <= FACE_MEASURE_MAX_ERR_DEG;
        aimAngle = SwivelAimMath.wrap360(aimAngle - forwardFaceOffsetDeg(
                SwivelAimMath.wrap360(current * signEff - trimDeg), pivotOrigin, projectileOrigin, faceMeasureSteady));
        double rawDesired = SwivelAimMath.clampToArc(
                SwivelAimMath.toBearingFrame(aimAngle, signEff, trimDeg), minDeg, maxDeg);
        // Low-pass the AIM ANGLE before the loop reads it. Close-range elevation (pitch) is hypersensitive to the
        // radar's stepped/extrapolated target position, and the feed-forward term differentiates the setpoint - so raw
        // jitter gets amplified into the command. Smoothing here removes it; feed-forward + the velocity lead still
        // cancel the resulting lag, so accuracy holds. Snap (no lerp) on first acquire to avoid a swing from a stale value.
        if (Double.isNaN(smoothedDesired)) {
            smoothedDesired = rawDesired;
        } else {
            smoothedDesired = SwivelAimMath.wrap360(smoothedDesired
                    + cfg.setpointSmoothing.getF() * SwivelAimMath.shortestDelta(smoothedDesired, rawDesired));
        }
        double desired = smoothedDesired;
        double err = SwivelAimMath.shortestDelta(SwivelAimMath.wrap360(current), SwivelAimMath.wrap360(desired));
        lastLoopState = "aiming";
        lastLoopTarget = target;
        lastDesiredDeg = desired;
        lastErrDeg = err;

        // FEED-FORWARD: how fast `desired` itself is moving this tick = the target's own angular slew. Matching it makes
        // the turret travel WITH the target (no trailing lag), so the proportional term only mops up residual error.
        double ffDegPerTick = Double.isNaN(prevDesired) ? 0.0
                : SwivelAimMath.shortestDelta(SwivelAimMath.wrap360(prevDesired), SwivelAimMath.wrap360(desired));
        prevDesired = desired;

        double degPerTickPerRpm = cfg.degPerTickPerRpm.getF();
        double ffRpm = ffDegPerTick / degPerTickPerRpm;
        // Inside the settle band, don't chase residual error (that is what twitches) - just keep pace with the target.
        // Outside it, add a proportional pull that eases off as the error shrinks.
        double propRpm = (Math.abs(err) <= tolDeg) ? 0.0
                : (err * cfg.approachFraction.getF()) / degPerTickPerRpm;
        // Bearing's ACTUAL angular rate last tick (deg/tick, bearing frame); also reused by the drive-parity vote below.
        double angleResponse = Double.isNaN(prevCurrent) ? 0.0
                : SwivelAimMath.shortestDelta(SwivelAimMath.wrap360(prevCurrent), SwivelAimMath.wrap360(current));
        // DAMPING (velocity feedback): oppose the bearing slewing FASTER than the setpoint is moving - the overshoot /
        // closing velocity that makes the turret sail past a target and ring left-right-left after a sudden course
        // change. Zero in steady tracking (bearing rate == setpoint rate == ffDegPerTick), so it kills the wobble
        // without touching smooth following. dampingGain = 0 -> exactly the original loop.
        double dampRpm = -cfg.dampingGain.getF() * (angleResponse - ffDegPerTick) / degPerTickPerRpm;
        double rawRpm = Math.max(-powerRpm, Math.min(powerRpm, ffRpm + propRpm + dampRpm));

        // Adaptive ease: heavy low-pass for tiny moves (slow, smooth glide), light for big swings (fast catch-up).
        double fine = cfg.speedSmoothingFine.getF();
        double smoothing = fine
                + (cfg.speedSmoothingFast.getF() - fine) * Math.min(1.0, Math.abs(err) / cfg.smoothingBlendDeg.getF());
        if (smoothedRpm * rawRpm < 0.0 || smoothedRpm * err < 0.0) {
            smoothing = Math.max(smoothing, cfg.reversalSmoothing.getF());
        }
        smoothedRpm += smoothing * (rawRpm - smoothedRpm);

        // DRIVE PARITY self-calibration with LOCK-ON. Loop stability needs the BEARING ANGLE (not the cog) to move toward
        // the target, so we measure parity from how `current` actually responded to last tick's command:
        // sign(deltaCurrent * lastCommanded) = sign(b*m), where m is the cog mesh parity AND b is the bearing's own
        // speed->angle integration sign. The old cog-only test sign(cogSpeed*lastCommanded) recovered m alone; on the yaw
        // bearing b=+1 so that was accidentally right, but the PITCH bearing rides the sub-level with b=-1, so cog parity
        // closed the loop as POSITIVE feedback - it parked at the 180-degree antipode and wobbled (this is why loop-gain
        // config had no effect: it was a sign, not a gain). The angle response captures b*m on either axis. Gravity
        // back-drives the pitch bearing near the target, so we only vote on STRONG, decisive angle motion under a
        // dominant command, need several consecutive agreements, then LATCH. Guess wrong at first and the turret slams
        // (strong clean signal) -> votes converge -> locks correct in ~5 ticks.
        double cogSpeed = bearing.getExtraKinetics().getSpeed(); // logged for diagnostics; NOT used for parity anymore
        if (!driveSignLocked && Math.abs(lastCommanded) > 2.0 && Math.abs(angleResponse) > DRIVE_SIGN_DECISIVE_DEG) {
            double measured = (angleResponse * lastCommanded > 0.0) ? 1.0 : -1.0;
            if (measured == candidateSign) {
                if (++signVotes >= DRIVE_SIGN_LOCK_VOTES && driveSign != candidateSign) {
                    driveSign = candidateSign;
                    driveSignLocked = true;
                    setChanged();
                } else if (signVotes >= DRIVE_SIGN_LOCK_VOTES) {
                    driveSignLocked = true; // already matched the persisted value; just latch it
                }
            } else {
                candidateSign = measured;
                signVotes = 1;
            }
        }
        float commanded = (float) (driveSign * smoothedRpm);
        lastCommanded = commanded;
        prevCurrent = current; // for next tick's angle-response parity measurement

        if (level.getGameTime() % 20 == 0 && CreateAeroRadar.getLogger().isDebugEnabled()) {
            CreateAeroRadar.getLogger().debug("[AeroRadar] AIMING {} desired={} current={} err={} driveSign={}(lock={}) ff={} rpm={} damp={} dCur={} cogSpeed={}",
                    worldPosition, desired, current, err, driveSign, driveSignLocked, ffRpm, smoothedRpm, dampRpm, angleResponse, cogSpeed);
        }

        commandSpeed(commanded);
    }

    /** Controller this far (blocks, horizontal) from its radar can only be in a Sable sub-level, not the world. */
    private static final double SUBLEVEL_ANCHOR_THRESHOLD = 4096.0;

    /**
     * World-space point the aim angle is measured FROM. Normally the bearing's own pivot ({@link #pivotWorld}). But a
     * pitch bearing usually rides a Sable sub-level (the rotating yaw platform), so its block coordinates live in the
     * sub-level's space (millions of blocks off) and an angle to a world-space target is garbage - that was why pitch
     * aimed at a flat ~0 elevation. When we detect that (pivot absurdly far from the linked radar), we anchor on the
     * radar instead - the same world-space reference {@link RadarTargeting} already uses for the intercept solve.
     */
    protected Vec3 aimPivot(SwivelBearingBlockEntity bearing) {
        Vec3 pivot = pivotWorld(bearing);
        if (level != null && linkedRadarPos != null) {
            double dx = pivot.x - (linkedRadarPos.getX() + 0.5);
            double dz = pivot.z - (linkedRadarPos.getZ() + 0.5);
            if (!RadarTargeting.isWorldFrame(level, pivot)
                    || dx * dx + dz * dz > SUBLEVEL_ANCHOR_THRESHOLD * SUBLEVEL_ANCHOR_THRESHOLD) {
                // The radar can itself ride the yaw platform (plot storage), so its raw block center is NOT a world
                // anchor - it must be mapped through its carrying ship first, or the whole solve anchors 200k blocks
                // away and the desired angle degenerates to a constant (turret swings once, then never turns again).
                return RadarTargeting.blockWorldCenter(level, linkedRadarPos);
            }
        }
        return pivot;
    }

    /** Pivot point of the bearing in world space: controller + configured offset (the Lua PIVOT), else bearing center. */
    protected Vec3 pivotWorld(SwivelBearingBlockEntity bearing) {
        if (pivotOffset != null) {
            return worldPosition.getCenter().add(pivotOffset.getX(), pivotOffset.getY(), pivotOffset.getZ());
        }
        return bearing.getBlockPos().getCenter();
    }

    /** Projectile/line-of-fire origin. A linked muzzle marker enables close-range parallax and accurate drop timing. */
    protected Vec3 projectileOrigin(Vec3 fallbackPivot) {
        if (level == null || linkedMuzzlePos == null) {
            return fallbackPivot;
        }
        // The muzzle rides the pitch sub-level, and getWorldVec returns its PLOT position unchanged whenever the
        // ship lookup misses that tick. A plot-frame origin (|y| in the millions) poisons the intercept solve and
        // the desired angle - the loop then converges on a stable garbage angle and the turret never turns. Refuse
        // it and aim from the pivot instead; the muzzle refinement resumes as soon as the ship resolves again.
        Vec3 world = SableUtils.getWorldVec(level, linkedMuzzlePos.getCenter());
        return RadarTargeting.isWorldFrame(level, world) ? world : fallbackPivot;
    }

    /**
     * Close-range deadzone with hysteresis: enter at the configured radius, leave only past 115% of it. A hard radius
     * would flip the target between null/non-null every tick while it hovers at the boundary, and each flip resets the
     * smoothing state (hold -> snap re-acquire) - exactly the chatter the deadzone exists to prevent.
     */
    private boolean isInsideDeadzone(Vec3 origin, Vec3 target, AeroRadarServerConfig cfg) {
        double deadzone = cfg.controllerDeadzone.getF();
        if (deadzone <= 0.0) {
            inDeadzone = false;
            return false;
        }
        double radius = inDeadzone ? deadzone * DEADZONE_EXIT_FACTOR : deadzone;
        inDeadzone = deadzoneDistanceSqr(origin, target) < radius * radius;
        return inDeadzone;
    }

    /**
     * Distance (squared) the deadzone tests. Default is true 3D range, which is what the pitch slew rate scales with.
     * The yaw controller overrides this to HORIZONTAL distance: an overhead pass demands a near-instant 180-degree yaw
     * flip no matter how high it flies, so altitude must not push it out of the deadzone.
     */
    protected double deadzoneDistanceSqr(Vec3 origin, Vec3 target) {
        return origin.distanceToSqr(target);
    }

    private void driveParallaxGuns(@Nullable Vec3 target, AeroRadarServerConfig cfg) {
        if (!drivesParallaxGuns() || level == null || !cfg.parallaxGuns.get()
                || parallaxGunA == null || parallaxGunB == null) {
            return;
        }
        if (target == null) {
            CbcFixedMounts.setYawAdjustment(level, parallaxGunA, 0.0);
            CbcFixedMounts.setYawAdjustment(level, parallaxGunB, 0.0);
            return;
        }

        Vec3 gunA = SableUtils.getWorldVec(level, parallaxGunA.getCenter());
        Vec3 gunB = SableUtils.getWorldVec(level, parallaxGunB.getCenter());
        // Same plot-frame leak as projectileOrigin: an unresolved ship lookup hands back plot coordinates. A toe-in
        // computed from those is garbage - zero the adjustments until the guns resolve to world space again.
        if (!RadarTargeting.isWorldFrame(level, gunA) || !RadarTargeting.isWorldFrame(level, gunB)) {
            CbcFixedMounts.setYawAdjustment(level, parallaxGunA, 0.0);
            CbcFixedMounts.setYawAdjustment(level, parallaxGunB, 0.0);
            return;
        }
        Vec3 midpoint = gunA.add(gunB).scale(0.5);
        double mainYaw = SwivelAimMath.yawDegToTarget(midpoint.x, midpoint.z, target.x, target.z);
        // The guns ride the pitched deck, so the mount's yaw adjustment rotates the barrel about the DECK normal, not
        // world vertical. The horizontal-frame toe-in (offset/horizontalRange) over-rotates a pitched barrel by
        // 1/cos(elevation), making the barrels cross at slant*cos(elevation) - right in front of the turret for a steep
        // target. Scaling by cos(elevation) converges them at the SLANT range, i.e. at the target; at zero elevation
        // this is exactly the old behavior.
        double dx = target.x - midpoint.x;
        double dz = target.z - midpoint.z;
        double horizontalToTarget = Math.sqrt(dx * dx + dz * dz);
        double slantToTarget = target.distanceTo(midpoint);
        double elevationScale = slantToTarget < 1.0e-6 ? 0.0 : horizontalToTarget / slantToTarget;
        double correctionA = parallaxCorrection(mainYaw, gunA, target, cfg) * elevationScale;
        double correctionB = parallaxCorrection(mainYaw, gunB, target, cfg) * elevationScale;
        double halfCone = cfg.parallaxHalfCone.getF();
        if (Math.abs(correctionA) > halfCone || Math.abs(correctionB) > halfCone) {
            CbcFixedMounts.setYawAdjustment(level, parallaxGunA, 0.0);
            CbcFixedMounts.setYawAdjustment(level, parallaxGunB, 0.0);
            return;
        }
        CbcFixedMounts.setYawAdjustment(level, parallaxGunA, correctionA);
        CbcFixedMounts.setYawAdjustment(level, parallaxGunB, correctionB);
    }

    private static double parallaxCorrection(double mainYaw, Vec3 gun, Vec3 target, AeroRadarServerConfig cfg) {
        double gunYaw = SwivelAimMath.yawDegToTarget(gun.x, gun.z, target.x, target.z);
        return cfg.parallaxYawSign.getF() * SwivelAimMath.shortestDelta(gunYaw, mainYaw);
    }

    /**
     * The player's input rotation, <b>signed</b>. Its magnitude is the aiming speed gate (survival-legit: faster
     * drivetrain aims faster, no power = no aiming); its sign is the aim ORIENTATION, so the player tweaks which way the
     * turret reads "forward" simply by reversing the rotation source in-game - no config or recompile (see tick()).
     * We read the fastest adjacent powered Create component on the cog's axis-end faces (its "shaft ends"); we expose
     * no end shaft, so those neighbours are a separate network and reading their speed never conflicts with our cog.
     */
    protected double availablePower() {
        if (level == null) return 0.0;
        Direction.Axis axis = getBlockState().getValue(RotatedPillarKineticBlock.AXIS);
        double best = 0.0;
        for (Direction d : Direction.values()) {
            if (d.getAxis() != axis) continue;
            BlockPos neighbourPos = worldPosition.relative(d);
            BlockEntity be = level.getBlockEntity(neighbourPos);
            if (be instanceof SwivelBearingBlockEntity) continue;
            if (!(be instanceof KineticBlockEntity kbe)) continue;
            // Only count a component whose shaft end actually points INTO this face. A kinetic block that merely sits
            // next to the controller (a cog on another axis, a gearbox facing elsewhere) is not plugged in - reading
            // its speed let "nearby" rotation power the controller without any physical connection.
            BlockState neighbour = kbe.getBlockState();
            if (!(neighbour.getBlock() instanceof IRotate rotate)
                    || !rotate.hasShaftTowards(level, neighbourPos, neighbour, d.getOpposite())) continue;
            if (Math.abs(kbe.getSpeed()) > Math.abs(best)) {
                best = kbe.getSpeed(); // keep the dominant input WITH its sign
            }
        }
        return best;
    }

    /** Set the generated speed and re-propagate only when it actually changes (avoids per-tick churn at rest). */
    private void commandSpeed(float rpm) {
        if (Math.abs(rpm - generatedSpeed) < 0.01f) {
            return;
        }
        generatedSpeed = rpm;
        updateGeneratedRotation();
    }

    @Override
    public float getGeneratedSpeed() {
        return generatedSpeed;
    }

    /** Provide generator capacity in-code (Create 6.x has no BlockStressDefaults transform). Tune as needed. */
    @Override
    public float calculateAddedStressCapacity() {
        return 256.0f;
    }

    /**
     * Find the swivel bearing this controller drives. The bearing's input is a cogwheel (not a shaft), so the
     * controller's rotation usually reaches it through Create gearing rather than by touching it - we therefore search
     * a small radius for the nearest bearing and cache it (re-searching only when the cached one is gone).
     *
     * <p><b>Yaw vs pitch:</b> the yaw and pitch bearings are the SAME block entity class, so "nearest bearing" alone
     * lets a pitch controller latch onto the yaw bearing (and then drive the wrong angle - aiming dies). A meshing cog
     * shares its bearing's rotation axis, so we only accept a bearing whose axis matches this controller cog's axis
     * (yaw = vertical, pitch = horizontal). That uniquely picks the bearing this controller is actually geared to.
     */
    @Nullable
    protected SwivelBearingBlockEntity findAdjacentBearing() {
        if (level == null) return null;
        Direction.Axis myAxis = getBlockState().getValue(RotatedPillarKineticBlock.AXIS);

        // Cache stays valid only while it is still a bearing AND still shares our cog axis.
        if (cachedBearingPos != null
                && level.getBlockEntity(cachedBearingPos) instanceof SwivelBearingBlockEntity cached
                && bearingAxis(cached) == myAxis) {
            return cached;
        }
        cachedBearingPos = null;
        int r = 3;
        SwivelBearingBlockEntity nearest = null;
        double bestDistSqr = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(worldPosition.offset(-r, -r, -r), worldPosition.offset(r, r, r))) {
            if (p.equals(worldPosition)) continue;
            if (level.getBlockEntity(p) instanceof SwivelBearingBlockEntity sb && bearingAxis(sb) == myAxis) {
                double d = worldPosition.distSqr(p);
                if (d < bestDistSqr) {
                    bestDistSqr = d;
                    nearest = sb;
                    cachedBearingPos = p.immutable();
                }
            }
        }
        return nearest;
    }

    /**
     * A swivel bearing's rotation axis (= the axis its cog spins on, from its FACING). Used to match the bearing this
     * controller cog actually meshes: yaw bearings rotate on Y, pitch bearings on a horizontal axis.
     */
    @Nullable
    private Direction.Axis bearingAxis(SwivelBearingBlockEntity bearing) {
        BlockState state = bearing.getBlockState();
        return state.getBlock() instanceof IRotate rotate ? rotate.getRotationAxis(state) : null;
    }

    /**
     * Player-facing health check, shown in chat by the Radar Link tool: each of the three things aiming needs
     * (meshed bearing, input power, resolvable target), and which one is missing. Server side only.
     */
    public List<Component> statusReport() {
        List<Component> lines = new ArrayList<>();
        SwivelBearingBlockEntity bearing = findAdjacentBearing();
        if (bearing != null) {
            BlockPos p = bearing.getBlockPos();
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_bearing",
                    p.getX(), p.getY(), p.getZ()).withStyle(ChatFormatting.GREEN));
            // The bearing integrates its angle from the cog even while the PLATFORM can't follow - an unassembled
            // bearing is exactly that state, so call it out. (No lock warning: the POWERED blockstate only mirrors the
            // lock while it transitions, so it can read locked on a freely-turning bearing - misleading, not useful.)
            if (!bearing.isAssembled()) {
                lines.add(Component.translatable("item.create_aero_radar.radar_link.status_bearing_unassembled")
                        .withStyle(ChatFormatting.RED));
            }
            // Drive telemetry: what we command, what the bearing's DRIVE cog (the one the angle integrates from, not
            // the visual) actually receives, and the integrated angle itself. Click twice a few seconds apart: cog
            // 0 while commanding -> rotation never reaches the drive cog (mesh/network); cog spinning but angle
            // frozen -> the bearing isn't integrating (physics paused?); angle advancing but platform still ->
            // the physics constraint to the platform is dead (re-place the bearing to rebuild it).
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_drive",
                    String.format("%.1f", generatedSpeed),
                    String.format("%.1f", bearing.getExtraKinetics().getSpeed()),
                    String.format("%.1f", SwivelAimMath.wrap360(bearing.getTargetAngleDegrees())))
                    .withStyle(ChatFormatting.GRAY));
            if (level != null) {
                SubLevelPhysicsSystem physics = SubLevelPhysicsSystem.get(level);
                if (physics == null || physics.getPaused()) {
                    lines.add(Component.translatable("item.create_aero_radar.radar_link.status_physics_paused")
                            .withStyle(ChatFormatting.RED));
                }
            }
        } else {
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_no_bearing")
                    .withStyle(ChatFormatting.RED));
        }
        // What the aim loop itself saw on its last tick - this is ground truth; the lines below re-derive their info
        // and can disagree with it (which is itself a diagnostic).
        lines.add(Component.translatable("item.create_aero_radar.radar_link.status_loop",
                lastLoopState,
                Double.isNaN(lastDesiredDeg) ? "-" : String.format("%.1f", lastDesiredDeg),
                Double.isNaN(lastErrDeg) ? "-" : String.format("%.1f", lastErrDeg),
                lastLoopTarget == null ? "none"
                        : String.format("%.0f, %.0f, %.0f", lastLoopTarget.x, lastLoopTarget.y, lastLoopTarget.z))
                .withStyle(ChatFormatting.GRAY));
        double power = availablePower();
        if (power != 0.0) {
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_power",
                    String.format("%.0f", Math.abs(power))).withStyle(ChatFormatting.GREEN));
        } else {
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_no_power")
                    .withStyle(ChatFormatting.RED));
        }
        if (linkedRadarPos == null) {
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_no_radar_linked")
                    .withStyle(ChatFormatting.RED));
        } else if (level != null) {
            Vec3 origin = projectileOrigin(bearing == null ? worldPosition.getCenter() : aimPivot(bearing));
            Vec3 target = RadarTargeting.bestTrackPosition(level, linkedRadarPos, origin, linkedMuzzlePos);
            double deadzone = AeroRadarConfigs.server().controllerDeadzone.getF();
            if (target == null) {
                if (RadarTargeting.isOwnStructureSelected(level, linkedRadarPos, linkedMuzzlePos)) {
                    lines.add(Component.translatable("item.create_aero_radar.radar_link.status_target_self")
                            .withStyle(ChatFormatting.RED));
                } else {
                    lines.add(Component.translatable("item.create_aero_radar.radar_link.status_no_target")
                            .withStyle(ChatFormatting.YELLOW));
                }
            } else if (deadzone > 0.0 && deadzoneDistanceSqr(origin, target) < deadzone * deadzone) {
                lines.add(Component.translatable("item.create_aero_radar.radar_link.status_target_deadzone",
                        (int) deadzone).withStyle(ChatFormatting.YELLOW));
            } else {
                lines.add(Component.translatable("item.create_aero_radar.radar_link.status_target",
                        (int) Math.round(target.x), (int) Math.round(target.y), (int) Math.round(target.z))
                        .withStyle(ChatFormatting.GREEN));
            }
            lines.add(Component.translatable("item.create_aero_radar.radar_link.status_frame",
                    RadarTargeting.frameDebug(level, linkedRadarPos)).withStyle(ChatFormatting.GRAY));
        }
        return lines;
    }

    // --- linking + config (the linking item / value-box UI is a later task; these are its seams) ---
    public void setLinkedRadar(@Nullable BlockPos radarPos) {
        this.linkedRadarPos = radarPos;
        setChanged();
        notifyUpdate();
    }

    @Nullable
    public BlockPos getLinkedRadar() {
        return linkedRadarPos;
    }

    public void setLinkedMuzzle(@Nullable BlockPos muzzlePos) {
        setLinkedMuzzle(muzzlePos, null);
    }

    public void setLinkedMuzzle(@Nullable BlockPos muzzlePos, @Nullable Direction face) {
        this.linkedMuzzlePos = muzzlePos;
        this.linkedMuzzleFace = muzzlePos == null ? null : face;
        setChanged();
        notifyUpdate();
    }

    @Nullable
    public BlockPos getLinkedMuzzle() {
        return linkedMuzzlePos;
    }

    @Nullable
    public Direction getLinkedMuzzleFace() {
        return linkedMuzzleFace;
    }

    public void setParallaxGuns(@Nullable BlockPos gunA, @Nullable BlockPos gunB) {
        this.parallaxGunA = gunA;
        this.parallaxGunB = gunB;
        setChanged();
        notifyUpdate();
    }

    @Nullable
    public BlockPos getParallaxGunA() {
        return parallaxGunA;
    }

    @Nullable
    public BlockPos getParallaxGunB() {
        return parallaxGunB;
    }

    public void configure(double sign, double trimDeg, double minDeg, double maxDeg, double tolDeg, @Nullable BlockPos pivotOffset) {
        this.sign = sign;
        this.trimDeg = trimDeg;
        this.minDeg = minDeg;
        this.maxDeg = maxDeg;
        this.tolDeg = tolDeg;
        this.pivotOffset = pivotOffset;
        setChanged();
        notifyUpdate();
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putDouble("Sign", sign);
        tag.putDouble("Trim", trimDeg);
        tag.putDouble("MinDeg", minDeg);
        tag.putDouble("MaxDeg", maxDeg);
        tag.putDouble("TolDeg", tolDeg);
        tag.putDouble("DriveSign", driveSign);
        tag.putBoolean("DriveSignLocked", driveSignLocked);
        tag.putFloat("GeneratedSpeed", generatedSpeed);
        if (pivotOffset != null) tag.putLong("PivotOffset", pivotOffset.asLong());
        if (linkedRadarPos != null) tag.putLong("LinkedRadar", linkedRadarPos.asLong());
        if (linkedMuzzlePos != null) tag.putLong("LinkedMuzzle", linkedMuzzlePos.asLong());
        if (linkedMuzzleFace != null) tag.putInt("LinkedMuzzleFace", linkedMuzzleFace.get3DDataValue());
        if (parallaxGunA != null) tag.putLong("ParallaxGunA", parallaxGunA.asLong());
        if (parallaxGunB != null) tag.putLong("ParallaxGunB", parallaxGunB.asLong());
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        sign = tag.contains("Sign") ? tag.getDouble("Sign") : -1.0; // same fallback as the field default
        trimDeg = tag.getDouble("Trim");
        minDeg = tag.getDouble("MinDeg");
        maxDeg = tag.getDouble("MaxDeg");
        tolDeg = tag.contains("TolDeg") ? tag.getDouble("TolDeg") : 0.25;
        driveSign = tag.contains("DriveSign") ? tag.getDouble("DriveSign") : -1.0;
        // Persisting the lock closes the per-reload recalibration window where gravity back-drive on the pitch bearing
        // could cast bad parity votes before the loop re-latched.
        driveSignLocked = tag.getBoolean("DriveSignLocked");
        candidateSign = driveSign; // start the vote from the persisted parity so a correct one re-locks without flipping
        generatedSpeed = tag.getFloat("GeneratedSpeed");
        pivotOffset = tag.contains("PivotOffset", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("PivotOffset")) : null;
        linkedRadarPos = tag.contains("LinkedRadar", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("LinkedRadar")) : null;
        linkedMuzzlePos = tag.contains("LinkedMuzzle", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("LinkedMuzzle")) : null;
        linkedMuzzleFace = tag.contains("LinkedMuzzleFace", Tag.TAG_INT)
                ? Direction.from3DDataValue(tag.getInt("LinkedMuzzleFace")) : null;
        parallaxGunA = tag.contains("ParallaxGunA", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("ParallaxGunA")) : null;
        parallaxGunB = tag.contains("ParallaxGunB", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("ParallaxGunB")) : null;
    }
}

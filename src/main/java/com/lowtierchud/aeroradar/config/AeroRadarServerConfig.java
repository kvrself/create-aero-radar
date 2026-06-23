package com.lowtierchud.aeroradar.config;

import net.createmod.catnip.config.ConfigBase;

/**
 * Server-side tuning for the aim controllers, surfaced in the Create-styled config GUI (Mods menu -> Create Aero Radar
 * -> Settings) instead of being hardcoded. Values are read live each tick, so edits in-world take effect immediately.
 *
 * <p>Server config because all of this drives server-side aiming/ballistics; it is per-save and synced to clients, the
 * same way Create keeps its kinetics/stress tuning.
 */
public class AeroRadarServerConfig extends ConfigBase {

    // --- Targeting / ballistic intercept lead ---
    public final ConfigGroup targeting = group(0, "targeting", Comments.TARGETING);
    public final ConfigFloat projectileSpeed = f(31.67f, 0.1f, 200.0f, "projectileSpeedBlocksPerTick", Comments.PROJECTILE_SPEED);
    public final ConfigBool ballisticDropCompensation = b(true, "ballisticDropCompensation", Comments.BALLISTIC_DROP);
    public final ConfigFloat projectileGravity = f(-0.024516625f, -1.0f, 1.0f, "projectileGravityBlocksPerTickSq", Comments.PROJECTILE_GRAVITY);
    public final ConfigFloat projectileDrag = f(0.000160362f, 0.0f, 1.0f, "projectileDragPerTick", Comments.PROJECTILE_DRAG);
    public final ConfigBool projectileQuadraticDrag = b(true, "projectileQuadraticDrag", Comments.PROJECTILE_QUAD_DRAG);
    public final ConfigInt maxFlightTicks = i(60, 20, 8000, "maxFlightTicks", Comments.MAX_FLIGHT);
    public final ConfigInt interceptIterations = i(4, 1, 12, "interceptIterations", Comments.INTERCEPT_ITERS);
    public final ConfigFloat extraLeadTicks = f(2.0f, 0.0f, 40.0f, "extraLeadTicks", Comments.EXTRA_LEAD);
    public final ConfigInt maxStaleTicks = i(20, 0, 100, "maxStaleTicks", Comments.MAX_STALE);
    public final ConfigBool directTargetTracking = b(true, "directTargetTracking", Comments.DIRECT_TRACK);
    public final ConfigFloat targetVelocitySmoothing = f(0.7f, 0.05f, 1.0f, "targetVelocitySmoothing", Comments.VEL_SMOOTH);
    public final ConfigBool requireRadarVisibility = b(true, "requireRadarVisibility", Comments.REQUIRE_VIS);
    public final ConfigInt radarVisibilityTicks = i(30, 1, 200, "radarVisibilityTicks", Comments.VIS_TICKS);
    public final ConfigFloat controllerDeadzone = f(5.0f, 0.0f, 512.0f,
            "controllerDeadzoneBlocks", Comments.CONTROLLER_DEADZONE);
    public final ConfigInt sableAutoTargetSeconds = i(15, 1, 600,
            "sableAutoTargetSeconds", Comments.SABLE_AUTO_TARGET_SECONDS);
    public final ConfigInt sableAutoTargetCooldownSeconds = i(60, 0, 3600,
            "sableAutoTargetCooldownSeconds", Comments.SABLE_AUTO_TARGET_COOLDOWN_SECONDS);

    // --- Aim motion / smoothing ---
    public final ConfigGroup motion = group(0, "motion", Comments.MOTION);
    public final ConfigFloat degPerTickPerRpm = f(0.3f, 0.001f, 10.0f, "degPerTickPerRpm", Comments.DEG_PER_TICK);
    public final ConfigFloat approachFraction = f(0.6f, 0.0f, 1.0f, "approachFraction", Comments.APPROACH);
    public final ConfigFloat speedSmoothingFine = f(0.50071526f, 0.01f, 1.0f, "speedSmoothingFine", Comments.SMOOTH_FINE);
    public final ConfigFloat speedSmoothingFast = f(0.4f, 0.01f, 1.0f, "speedSmoothingFast", Comments.SMOOTH_FAST);
    public final ConfigFloat smoothingBlendDeg = f(30.0f, 1.0f, 180.0f, "smoothingBlendDeg", Comments.SMOOTH_BLEND);
    public final ConfigFloat setpointSmoothing = f(0.5f, 0.05f, 1.0f, "setpointSmoothing", Comments.SETPOINT_SMOOTH);
    public final ConfigFloat dampingGain = f(0.5f, 0.0f, 4.0f, "dampingGain", Comments.DAMPING);
    public final ConfigFloat reversalSmoothing = f(0.3f, 0.05f, 1.0f, "reversalSmoothing", Comments.REVERSAL_SMOOTH);

    // --- Two fixed-mount gun parallax ---
    public final ConfigGroup parallax = group(0, "parallax", Comments.PARALLAX);
    public final ConfigBool parallaxGuns = b(true, "parallaxGuns", Comments.PARALLAX_ENABLE);
    public final ConfigFloat parallaxHalfCone = f(44.0f, 1.0f, 45.0f, "parallaxHalfConeDeg", Comments.PARALLAX_CONE);
    public final ConfigFloat parallaxYawSign = f(-1.0f, -1.0f, 1.0f, "parallaxYawSign", Comments.PARALLAX_SIGN);

    @Override
    public String getName() {
        return "server";
    }

    /** Tooltip/.toml comments, kept here so the field list above stays readable. */
    private static final class Comments {
        static final String TARGETING = "Targeting: how the turret leads a moving track like real anti-air.";
        static final String[] PROJECTILE_SPEED = {
                "Defending cannon muzzle speed in blocks/tick. Lead distance = target_speed * range / this.",
                "Default 31.67 matches Going Ballistic flak autocannon with 5 m effective barrel length.",
                "Too low over-leads and over-elevates far shots; too high under-leads and under-elevates." };
        static final String[] BALLISTIC_DROP = {
                "Raise the aim point to compensate projectile drop before the pitch controller sees it.",
                "Yaw is unaffected because it ignores Y. Disable, or set gravity to 0, for hitscan/laser-like weapons." };
        static final String[] PROJECTILE_GRAVITY = {
                "Projectile vertical acceleration in blocks/tick^2. Going Ballistic Earth gravity is about -0.024516625.",
                "More negative means the pitch controller aims higher at range." };
        static final String[] PROJECTILE_DRAG = {
                "Projectile drag applied once per tick while estimating flight. Default is Going Ballistic flak quadratic drag.",
                "0 disables drag compensation; too high makes the pitch controller over-elevate." };
        static final String PROJECTILE_QUAD_DRAG =
                "Use quadratic drag instead of linear drag. Leave true for Going Ballistic autocannon rounds.";
        static final String MAX_FLIGHT =
                "Maximum simulated projectile flight ticks for pitch/drop compensation. CBC steel autocannon lifetime is 60.";
        static final String INTERCEPT_ITERS =
                "Refinement passes for the intercept solve (lead depends on range, range on lead). 4 is plenty.";
        static final String EXTRA_LEAD =
                "Extra lead in ticks on top of the ballistic solution (turret-settle margin). 0 = pure ballistic.";
        static final String MAX_STALE =
                "Cap (ticks) on how far a stale radar scan is advanced to 'now' before leading. Guards bad velocities.";
        static final String[] DIRECT_TRACK = {
                "Read the selected target's position & velocity LIVE from the world each tick, instead of from the radar's",
                "stale, sweep-delayed scan (the radar then only picks WHICH target). Near-zero latency and no stale-scan",
                "jitter. Falls back to the radar scan if the target isn't resolvable live. false = pure radar (laggy)." };
        static final String[] REQUIRE_VIS = {
                "With directTargetTracking on, keep tracking only while the RADAR still actually sees the target (it last",
                "imaged it within radarVisibilityTicks). Stops the turret following a target through the radar's blind",
                "spots (out of FOV cone / range) just because we read the entity live. false = track live regardless." };
        static final String[] VIS_TICKS = {
                "Ticks since the radar last imaged the target before it counts as LOST (out of FOV/range) and the turret",
                "holds. A STATIONARY radar re-images an in-cone target every ~5 ticks, so ~10 is plenty; a SPINNING radar",
                "only re-images once per revolution, so set this to about one revolution or the sweep gap drops the lock." };
        static final String[] CONTROLLER_DEADZONE = {
                "Do not aim at targets closer than this many blocks from the controller's projectile origin/muzzle.",
                "Close/overhead passes demand huge angular velocity and make heavy Simulated contraptions wobble.",
                "Yaw controllers measure this HORIZONTALLY (an overhead pass is 'close' however high it flies);",
                "pitch controllers use true 3D range. A target must leave 115% of this radius to re-acquire." };
        static final String[] VEL_SMOOTH = {
                "Low-pass (EMA) on the velocity derived from the target's position, fraction of the way to the new",
                "measurement per tick. Raw per-tick position deltas are noisy (steps, collisions, sub-level pose",
                "updates) and the noise is amplified by the lead solve, twitching the turret at close range.",
                "1.0 = raw (no smoothing); lower = calmer lead but slower to react to real course changes." };
        static final String SABLE_AUTO_TARGET_SECONDS =
                "Auto-targeting only: seconds to keep firing at one Sable sub-level before rotating to another target.";
        static final String SABLE_AUTO_TARGET_COOLDOWN_SECONDS =
                "Auto-targeting only: seconds before the same Sable sub-level can be auto-picked again after rotation.";

        static final String MOTION = "Motion: how smoothly the bearing slews onto the aim point.";
        static final String DEG_PER_TICK =
                "Bearing degrees turned per tick per 1 RPM of input. CALIBRATE against the real bearing.";
        static final String APPROACH =
                "Proportional gain: fraction of remaining error covered per tick. Higher = snappier, lower = smoother.";
        static final String SMOOTH_FINE =
                "Speed low-pass for tiny corrections (near target): lower = slower, silkier glide.";
        static final String SMOOTH_FAST =
                "Speed low-pass for large swings: higher = snappier catch-up.";
        static final String SMOOTH_BLEND =
                "Angular error (deg) at which damping blends fully from 'fine' to 'fast'.";
        static final String[] SETPOINT_SMOOTH = {
                "Low-pass on the aim ANGLE before the loop uses it: fraction of the way to the new target per tick.",
                "1.0 = no smoothing (snappy, can jitter at close range, esp. pitch); lower = smoother. Try 0.2-0.3 if jittery." };
        static final String[] DAMPING = {
                "Velocity damping that kills the left-right RINGING when a target suddenly changes course: it brakes the",
                "bearing in proportion to how much faster it is slewing than the setpoint moves, so it settles ONTO the",
                "target instead of sailing past and oscillating. 0 = off (original loop); higher = more damped but a touch",
                "slower to whip onto a fast crosser. Try 0.3-1.0." };
        static final String[] REVERSAL_SMOOTH = {
                "Speed low-pass used only when the controller must reverse direction. Higher lets it brake immediately",
                "instead of carrying old smoothed RPM through the target and wobbling. Try 0.5-0.8 for heavy yaw mounts." };
        static final String PARALLAX = "Parallax: aim two side-by-side Create Big Cannons fixed mounts at the same target.";
        static final String PARALLAX_ENABLE =
                "When a yaw controller has two linked fixed cannon mounts, write per-gun yaw corrections to those mounts.";
        static final String PARALLAX_CONE =
                "Maximum fixed-mount yaw correction in degrees. CBC fixed cannon mounts clamp to +/-45.";
        static final String PARALLAX_SIGN =
                "Yaw correction sign for fixed mounts. Use 1 normally; set to -1 if both guns steer away from the target.";

        private Comments() {}
    }
}

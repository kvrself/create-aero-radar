package com.lowtierchud.aeroradar.aim;

/**
 * Pure aiming + closed-loop control math for driving a Simulated swivel bearing at a radar track.
 *
 * <p>Minecraft-free port of {@code swivel_yaw.lua} / {@code swivel_pitch.lua}: compute the world-space angle to a
 * target, map it into the bearing's frame (sign + trim), and derive the signed RPM to feed the bearing so its
 * integrated {@code targetAngleDegrees} converges on that angle without overshoot.
 *
 * <p>{@code DEG_PER_TICK_PER_RPM} converts Create RPM to the bearing's angular rate; calibrate against the real
 * bearing in-game.
 */
public final class SwivelAimMath {

    private SwivelAimMath() {}

    /** Nominal degrees of bearing rotation per tick, per 1 RPM of kinetic input. Tune against the real bearing. */
    public static final double DEG_PER_TICK_PER_RPM = 0.3;

    /**
     * Fraction of the remaining angular error to cover each tick (proportional-control gain). 1.0 = slam the whole
     * error in one tick (snappy/stepping); smaller eases in and decelerates near the target. ~0.35 reads as a smooth
     * continuous turn that still stays glued to a moving target. Lower = smoother but laggier; higher = snappier.
     */
    public static final double APPROACH_FRACTION = 0.6;

    public static double wrap360(double deg) {
        deg %= 360.0;
        if (deg < 0) deg += 360.0;
        return deg;
    }

    public static double wrap180(double deg) {
        deg = wrap360(deg);
        if (deg >= 180.0) deg -= 360.0;
        return deg;
    }

    /** Shortest signed delta from {@code from} to {@code to}, in (-180, 180]. */
    public static double shortestDelta(double from, double to) {
        return ((to - from + 540.0) % 360.0) - 180.0;
    }

    /**
     * World yaw (degrees) from a pivot to a target on the XZ plane, using Create Radar's convention
     * ({@code atan2(dz, dx) + 90}) so values line up with the radar/cannon controllers.
     */
    public static double yawDegToTarget(double pivotX, double pivotZ, double targetX, double targetZ) {
        double dx = targetX - pivotX;
        double dz = targetZ - pivotZ;
        return wrap360(Math.toDegrees(Math.atan2(dz, dx)) + 90.0);
    }

    /**
     * World pitch / elevation (degrees, positive = up) from a pivot to a target in 3D. Yaw-invariant, so a pitch
     * controller on a rotating yaw sub-level can use it safely as long as the pivot is near the yaw axis.
     */
    public static double pitchDegToTarget(double pivotX, double pivotY, double pivotZ,
                                          double targetX, double targetY, double targetZ) {
        double dx = targetX - pivotX;
        double dy = targetY - pivotY;
        double dz = targetZ - pivotZ;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return Math.toDegrees(Math.atan2(dy, horizontal));
    }

    /**
     * Map a world aim angle into the bearing's own frame.
     *
     * @param worldAngleDeg desired world angle (from {@link #yawDegToTarget} / {@link #pitchDegToTarget})
     * @param sign          +1 or -1, flips if the bearing turns the opposite way (the Lua {@code YAW_SIGN}/{@code PITCH_SIGN})
     * @param trimDeg       mechanical trim from the bearing's physical zero to "forward" (the Lua {@code OFFSET})
     */
    public static double toBearingFrame(double worldAngleDeg, double sign, double trimDeg) {
        return wrap360((worldAngleDeg + trimDeg) * sign);
    }

    /** Clamp a desired bearing-frame angle to an allowed arc [minDeg, maxDeg]; full circle if min==max. */
    public static double clampToArc(double desiredDeg, double minDeg, double maxDeg) {
        double d = wrap360(desiredDeg);
        double lo = wrap360(minDeg);
        double hi = wrap360(maxDeg);
        if (Math.abs(shortestDelta(lo, hi)) < 1.0e-6) {
            return d; // no limit
        }
        double arc = wrap360(hi - lo);
        double rel = wrap360(d - lo);
        if (rel <= arc) {
            return d;
        }
        double toLo = Math.abs(shortestDelta(d, lo));
        double toHi = Math.abs(shortestDelta(d, hi));
        return toHi < toLo ? hi : lo;
    }

    /**
     * Closed-loop controller: given where the bearing currently points and where we want it, return the signed RPM
     * to drive this tick so the bearing's integrated angle moves toward the target without overshooting.
     *
     * @param currentDeg current bearing angle ({@code SwivelBearingBlockEntity.getTargetAngleDegrees()})
     * @param desiredDeg desired bearing angle (already in the bearing frame, arc-clamped)
     * @param maxRpm     speed cap (for player-powered drives, the controller's own input shaft speed)
     * @param tolDeg     stop band; within this the controller commands 0 RPM (holds)
     * @return signed RPM in [-maxRpm, maxRpm]; 0 when within tolerance
     */
    public static double closedLoopSpeedRpm(double currentDeg, double desiredDeg, double maxRpm, double tolDeg) {
        double err = shortestDelta(wrap360(currentDeg), wrap360(desiredDeg));
        if (Math.abs(err) <= Math.max(tolDeg, 0.0)) {
            return 0.0;
        }
        // Cover only APPROACH_FRACTION of the remaining error per tick: speed stays proportional to how far off we are,
        // so it eases in and slows near the target instead of snapping. The power cap still allows a fast catch-up.
        double rpmForError = (err * APPROACH_FRACTION) / DEG_PER_TICK_PER_RPM;
        double cap = Math.abs(maxRpm);
        return Math.max(-cap, Math.min(cap, rpmForError));
    }
}

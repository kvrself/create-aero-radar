package com.lowtierchud.aeroradar.link;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import com.lowtierchud.aeroradar.config.AeroRadarConfigs;
import com.lowtierchud.aeroradar.config.AeroRadarServerConfig;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.radar.behavior.IRadar;
import com.happysg.radar.block.radar.track.RadarTrack;
import com.happysg.radar.block.radar.track.RadarTrackUtil;
import com.happysg.radar.block.radar.track.TrackCategory;
import com.happysg.radar.compat.vs2.SableUtils;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The single seam where this addon reads Create: Radars. Given the radar the controller is linked to, return the
 * world position of the network's currently selected target.
 *
 * <p>Create: Radars resolves exactly one target per network ({@code NetworkData.Group#selectedTargetId}), set by
 * <em>either</em> a manual selection on a monitor <em>or</em> the Network Filterer's auto-targeting. We don't care
 * which: we find the network group that uses this radar, read its {@code selectedTargetId}, and resolve it to a live
 * position from the radar track list or direct world tracking. No target
 * selected (or it left the radar's view) -> {@code null} -> the controller holds.
 *
 * <p>All accessors used here are public Create: Radars API; nothing in that mod is modified.
 */
public final class RadarTargeting {

    private RadarTargeting() {}

    @Nullable
    public static Vec3 bestTrackPosition(Level level, BlockPos radarPos) {
        return bestTrackPosition(level, radarPos, radarPos.getCenter(), null);
    }

    @Nullable
    public static Vec3 bestTrackPosition(Level level, BlockPos radarPos, Vec3 shooterOrigin) {
        return bestTrackPosition(level, radarPos, shooterOrigin, null);
    }

    /**
     * @param ownStructurePos optional second block (e.g. the linked muzzle, which rides the pitch sub-level) whose
     *                        carrying ship also counts as "ourselves" - the turret must never aim at its own structure
     */
    @Nullable
    public static Vec3 bestTrackPosition(Level level, BlockPos radarPos, Vec3 shooterOrigin, @Nullable BlockPos ownStructurePos) {
        return bestTrackPosition(level, radarPos, shooterOrigin, ownStructurePos, null);
    }

    @Nullable
    public static Vec3 bestTrackPosition(Level level, BlockPos radarPos, Vec3 shooterOrigin,
                                         @Nullable BlockPos ownStructurePos,
                                         @Nullable BallisticProfile ballisticProfile) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return null;
        }
        BlockEntity be = level.getBlockEntity(radarPos);
        if (!(be instanceof IRadar radar)) {
            return null;
        }

        RadarNetworkLinks links = RadarNetworkLinks.get(serverLevel);
        BlockPos primaryRadarPos = links.primaryRadar(serverLevel.dimension(), radarPos);
        if (primaryRadarPos == null) {
            primaryRadarPos = radarPos;
        }
        NetworkData.Group group = findGroupForRadar(NetworkData.get(serverLevel), serverLevel.dimension(), primaryRadarPos);
        if (group == null || group.selectedTargetId == null) {
            return null;
        }

        // selectedTargetId is the one target the network picked (manual monitor click OR filterer auto-target). We use
        // it only to know WHICH target; then (if directTargetTracking) we read that target's REAL position+velocity
        // from the world this tick instead of the radar's stale, sweep-delayed scan, and aim at the ballistic INTERCEPT
        // point so a shell fired now meets it - real-AA lead by range / muzzle-speed, not where it currently is.
        String id = group.selectedTargetId;
        // The ship carrying the linked radar - the frame its tracks are reported in when it rides a sub-level.
        SubLevelAccess radarShip = shipCarrying(serverLevel, radarPos);
        // A radar standing ON the turret's own structure tracks the ships it is built from: the yaw platform carrying
        // the radars AND the pitch sub-level riding it (a separate ship - the stationary "target" 3 blocks from the
        // bearing). Never aim at either - that is ourselves.
        if (isOwnStructure(serverLevel, id, radarShip, ownStructurePos)) {
            return null;
        }
        RadarTrack track = findTrack(level, links.linkedRadars(serverLevel.dimension(), radarPos), id);
        if (track == null) {
            return null;
        }

        AeroRadarServerConfig cfg = AeroRadarConfigs.server();
        ProjectileBallistics ballistics = ProjectileBallistics.from(cfg, ballisticProfile);
        Vec3 origin = shooterOrigin;
        long now = level.getGameTime();

        // Radar-visibility gate (live tracking only): reading the target live would otherwise let the turret follow it
        // through the radar's blind spots (out of FOV cone / range) for as long as the track lingers (~trackExpiration,
        // several seconds). The radar stamps scannedTime ONLY when it actually images the target in FOV+range on its
        // 5-tick scan, so "imaged within radarVisibilityTicks" == "the radar sees it right now"; if not, hold (lost
        // sight). This reuses the radar's OWN FOV+range decision, already recomputed at its 5-tick cadence, as a single
        // cheap subtraction here - tracking stays 1-tick, the visibility check effectively runs at the radar's 5 ticks.
        if (cfg.directTargetTracking.get() && cfg.requireRadarVisibility.get()
                && now - track.scannedTime() > cfg.radarVisibilityTicks.get()) {
            return null;
        }

        // Direct (live) tracking: ~0 latency, no stale-scan sawtooth. Falls back to the radar's own (now-fresh, since
        // it's in view) scan if the target can't be resolved live right now (e.g. unloaded, or a sub-level lookup miss).
        if (cfg.directTargetTracking.get()) {
            Vec3[] live = liveState(serverLevel, id, track.trackCategory(), origin, track.position(), radarShip);
            if (live != null) {
                Vec3 pos = live[0];
                // Velocity for the LEAD: DERIVE it from the live position change, don't trust the reported velocity. A
                // server-side player (and many contraptions / sub-levels) reports getDeltaMovement()~0 even while clearly
                // moving, which zeroes the lead so projectileSpeed has no visible effect and the turret trails a mover.
                // Position delta is the true per-tick velocity for ANY target.
                Vec3 vel = derivedVelocity(id, pos, now, cfg.targetVelocitySmoothing.getF());
                if (now % 20L == 0L && CreateAeroRadar.getLogger().isDebugEnabled()) {
                    CreateAeroRadar.getLogger().debug("[AeroRadar] LEAD id={} reportedVel={} derivedVel={} (blocks/tick)",
                            id, String.format("%.3f", live[1].length()), String.format("%.3f", vel.length()));
                }
                return interceptFrom(pos, vel, 0L, origin, cfg, ballistics);
            }
        }
        Vec3 pos = track.position();
        if (pos == null) {
            return null;
        }
        // Tracks from a sub-level-mounted radar are in the platform's local plot frame (Y around -2.3 million).
        // Transform via the radar's own ship; if that is impossible, REFUSE the target rather than aim at garbage.
        pos = toWorldSpace(serverLevel, pos, radarShip);
        if (pos == null) {
            return null;
        }
        Vec3 vel = track.velocity();
        if (vel == null) {
            return pos;
        }
        return interceptFrom(pos, vel, Math.max(0L, now - track.scannedTime()), origin, cfg, ballistics);
    }

    @Nullable
    private static RadarTrack findTrack(Level level, Iterable<BlockPos> radarPositions, String id) {
        RadarTrack best = null;
        for (BlockPos radarPos : radarPositions) {
            BlockEntity be = level.getBlockEntity(radarPos);
            if (!(be instanceof IRadar radar)) {
                continue;
            }
            for (RadarTrack t : radar.getTracks()) {
                if (t == null || !id.equals(t.id())) {
                    continue;
                }
                if (best == null || t.scannedTime() > best.scannedTime()) {
                    best = t;
                }
            }
        }
        return best;
    }

    /**
     * Ballistic intercept from an explicit target state. {@code ageTicks} is how stale that state is: 0 for live world
     * data (no stale-scan compensation), or {@code now - scannedTime} for a possibly-stale radar scan. We (1) advance
     * the reported position by {@code velocity * min(ageTicks, maxStaleTicks)}, then (2) solve the deflection lead by
     * flight time, and (3) raise the returned aim point so the pitch controller compensates projectile drop.
     *
     * <p>The controller resolves a CBC/Robins {@link BallisticProfile} from the linked cannon mount before calling this
     * method. When present, that detected round/barrel profile supplies speed, gravity, drag and max flight time for
     * both lead and drop; the server config constants are only the fallback when no cannon profile can be read.
     *
     * @param origin shooter reference point (the radar, adjacent to the turret) - the lead is computed from here
     */
    private static Vec3 interceptFrom(Vec3 pos, Vec3 vel, long ageTicks, Vec3 origin, AeroRadarServerConfig cfg,
                                      ProjectileBallistics ballistics) {
        // 1) Stale-scan compensation (none for live data, ageTicks == 0).
        Vec3 current = pos.add(vel.scale(Math.min(ageTicks, cfg.maxStaleTicks.get().longValue())));

        // 2) Deflection solve: t is re-measured against the drop-corrected aim point each pass.
        double speed = Math.max(1.0e-3, ballistics.speed);
        double t = origin.distanceTo(current) / speed;
        int iterations = cfg.interceptIterations.get();
        Vec3 aim = current;
        for (int i = 0; i < iterations; i++) {
            Vec3 targetAtImpact = current.add(vel.scale(t + cfg.extraLeadTicks.getF()));
            aim = compensateProjectileDrop(origin, targetAtImpact, speed, cfg, ballistics);
            t = estimateFlightTicks(origin, targetAtImpact, aim, speed, cfg, ballistics);
        }
        return aim;
    }

    /** Return an aim point whose geometric pitch is the CBC-style ballistic pitch solution for {@code target}. */
    private static Vec3 compensateProjectileDrop(Vec3 origin, Vec3 target, double speed, AeroRadarServerConfig cfg,
                                                 ProjectileBallistics ballistics) {
        if (!cfg.ballisticDropCompensation.get()
                || Math.abs(ballistics.gravity) < 1.0e-6 && ballistics.drag <= 1.0e-6) {
            return target;
        }

        double horizontal = horizontalDistance(origin, target);
        if (horizontal < 1.0e-6) {
            return target;
        }

        double directPitch = Math.atan2(target.y - origin.y, horizontal);
        double pitch = solveBallisticPitch(origin, target, speed, cfg, ballistics, directPitch);
        return new Vec3(target.x, origin.y + Math.tan(pitch) * horizontal, target.z);
    }

    private static double estimateFlightTicks(Vec3 origin, Vec3 target, Vec3 aim, double speed,
                                              AeroRadarServerConfig cfg, ProjectileBallistics ballistics) {
        if (!cfg.ballisticDropCompensation.get()) {
            return origin.distanceTo(target) / speed;
        }
        return simulateProjectileToHorizontalRange(origin, target, aim, speed, ballistics).ticks;
    }

    /**
     * CBC-style coarse flight sample: move by current velocity, then apply gravity and drag for the next tick. Stop once
     * the projectile has crossed the target's horizontal range; pitch compensation only needs the height there.
     */
    private static FlightSample simulateProjectileToHorizontalRange(Vec3 origin, Vec3 target, Vec3 aim,
                                                                    double speed, ProjectileBallistics ballistics) {
        Vec3 dir = aim.subtract(origin);
        if (dir.lengthSqr() < 1.0e-9) {
            return new FlightSample(0, origin);
        }

        double targetHorizontal = horizontalDistance(origin, target);
        if (targetHorizontal < 1.0e-6) {
            return new FlightSample(0, origin);
        }

        Vec3 position = origin;
        Vec3 projectileVelocity = dir.normalize().scale(speed);
        int maxTicks = ballistics.maxFlightTicks;
        for (int tick = 1; tick <= maxTicks; tick++) {
            Vec3 previous = position;
            position = position.add(projectileVelocity);

            double previousHorizontal = horizontalDistance(origin, previous);
            double currentHorizontal = horizontalDistance(origin, position);
            if (currentHorizontal >= targetHorizontal) {
                double span = Math.max(1.0e-6, currentHorizontal - previousHorizontal);
                double alpha = clamp01((targetHorizontal - previousHorizontal) / span);
                return new FlightSample(tick - 1 + alpha, previous.lerp(position, alpha));
            }

            projectileVelocity = applyProjectileForces(projectileVelocity, ballistics);
            if (projectileVelocity.lengthSqr() < 1.0e-8) {
                return new FlightSample(tick, position);
            }
        }
        return new FlightSample(maxTicks, position);
    }

    private static Vec3 applyProjectileForces(Vec3 velocity, ProjectileBallistics ballistics) {
        Vec3 next = velocity.add(0.0, ballistics.gravity, 0.0);
        double drag = ballistics.drag;
        if (drag <= 0.0) {
            return next;
        }
        if (!ballistics.quadraticDrag) {
            return next.scale(clamp01(1.0 - drag));
        }
        double length = next.length();
        if (length < 1.0e-9) {
            return next;
        }
        return next.scale(1.0 / (1.0 + drag * length));
    }

    private static double solveBallisticPitch(Vec3 origin, Vec3 target, double speed,
                                              AeroRadarServerConfig cfg, ProjectileBallistics ballistics,
                                              double fallbackPitch) {
        double horizontal = horizontalDistance(origin, target);
        double targetY = target.y - origin.y;
        double low = Math.toRadians(-89.0);
        double high = Math.toRadians(89.0);
        double step = Math.toRadians(1.0);

        double bestPitch = fallbackPitch;
        double bestError = Double.POSITIVE_INFINITY;
        double prevPitch = low;
        double prevValue = pitchError(origin, target, horizontal, targetY, speed, ballistics, prevPitch);
        if (Double.isFinite(prevValue)) {
            bestError = Math.abs(prevValue);
            bestPitch = prevPitch;
        }

        for (double pitch = low + step; pitch <= high + 1.0e-9; pitch += step) {
            double value = pitchError(origin, target, horizontal, targetY, speed, ballistics, pitch);
            if (!Double.isFinite(value)) {
                continue;
            }
            double abs = Math.abs(value);
            if (abs < bestError) {
                bestError = abs;
                bestPitch = pitch;
            }
            if (Double.isFinite(prevValue) && prevValue * value <= 0.0) {
                return bisectPitch(origin, target, horizontal, targetY, speed, ballistics, prevPitch, pitch);
            }
            prevPitch = pitch;
            prevValue = value;
        }
        return bestPitch;
    }

    private static double bisectPitch(Vec3 origin, Vec3 target, double horizontal, double targetY, double speed,
                                      ProjectileBallistics ballistics, double low, double high) {
        double lowValue = pitchError(origin, target, horizontal, targetY, speed, ballistics, low);
        for (int i = 0; i < 48; i++) {
            double mid = (low + high) * 0.5;
            double midValue = pitchError(origin, target, horizontal, targetY, speed, ballistics, mid);
            if (!Double.isFinite(midValue)) {
                high = mid;
                continue;
            }
            if (Math.abs(midValue) < 1.0e-5) {
                return mid;
            }
            if (Double.isFinite(lowValue) && lowValue * midValue <= 0.0) {
                high = mid;
            } else {
                low = mid;
                lowValue = midValue;
            }
        }
        return (low + high) * 0.5;
    }

    private static double pitchError(Vec3 origin, Vec3 target, double horizontal, double targetY, double speed,
                                     ProjectileBallistics ballistics, double pitch) {
        double y = ballistics.quadraticDrag
                ? simulatedProjectileYAtPitch(origin, target, horizontal, speed, ballistics, pitch)
                : projectileYAtLinearDrag(speed, horizontal, ballistics.drag,
                pitch, Math.abs(ballistics.gravity));
        return y - targetY;
    }

    /**
     * Same linear-drag height equation shape used by Create: Radars' CBC pitch solver.
     * {@code gravityAbs} is positive downward acceleration.
     */
    private static double projectileYAtLinearDrag(double speed, double horizontal, double drag,
                                                  double pitch, double gravityAbs) {
        double cos = Math.cos(pitch);
        if (cos <= 1.0e-6) {
            return Double.NaN;
        }
        if (drag <= 1.0e-6) {
            double cosSqr = cos * cos;
            return horizontal * Math.tan(pitch)
                    - gravityAbs * horizontal * horizontal / (2.0 * speed * speed * cosSqr);
        }

        double logArg = 1.0 - drag * horizontal / (speed * cos);
        if (logArg <= 0.0) {
            return Double.NaN;
        }
        return horizontal * Math.tan(pitch)
                + horizontal * gravityAbs / (drag * speed * cos)
                + gravityAbs * Math.log(logArg) / (drag * drag);
    }

    private static double simulatedProjectileYAtPitch(Vec3 origin, Vec3 target, double horizontal, double speed,
                                                      ProjectileBallistics ballistics, double pitch) {
        double scale = horizontal <= 1.0e-6 ? 0.0 : 1.0 / horizontal;
        Vec3 horizontalDir = new Vec3((target.x - origin.x) * scale, 0.0, (target.z - origin.z) * scale);
        Vec3 aim = origin.add(horizontalDir.scale(horizontal)).add(0.0, Math.tan(pitch) * horizontal, 0.0);
        return simulateProjectileToHorizontalRange(origin, target, aim, speed, ballistics).position.y - origin.y;
    }

    private record ProjectileBallistics(double speed, double gravity, double drag, boolean quadraticDrag,
                                        int maxFlightTicks) {
        static ProjectileBallistics from(AeroRadarServerConfig cfg, @Nullable BallisticProfile profile) {
            if (profile == null || profile.speed() <= 1.0e-6) {
                return new ProjectileBallistics(
                        cfg.projectileSpeed.getF(),
                        cfg.projectileGravity.getF(),
                        cfg.projectileDrag.getF(),
                        cfg.projectileQuadraticDrag.get(),
                        cfg.maxFlightTicks.get());
            }
            return new ProjectileBallistics(
                    profile.speed(),
                    profile.gravity(),
                    profile.drag(),
                    profile.quadraticDrag(),
                    profile.maxFlightTicks());
        }
    }

    private static double horizontalDistance(Vec3 a, Vec3 b) {
        double dx = b.x - a.x;
        double dz = b.z - a.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private record FlightSample(double ticks, Vec3 position) {
    }

    /**
     * The selected target's LIVE world position+velocity (as {@code {pos, vel}}), read straight from the entity or
     * Sable sub-level this tick, or {@code null} if it can't be resolved right now (unloaded / out of range / not a
     * UUID). This is the "radar only picks the target, we track it ourselves" path - it sidesteps the radar's
     * every-5-tick, sweep-delayed scan latency and the stale-scan jitter that comes from extrapolating it.
     */
    @Nullable
    private static Vec3[] liveState(ServerLevel level, String id, TrackCategory category, Vec3 origin,
                                    @Nullable Vec3 trackPos, @Nullable SubLevelAccess radarShip) {
        UUID uuid;
        try {
            uuid = UUID.fromString(id);
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }

        if (category == TrackCategory.SABLE) {
            // Sub-level ship: the id is a ship UUID, not an entity. The spatial index may hold ships by their PLOT
            // bounds, so query around the track's reported (plot) position as well as around the world origin.
            SubLevel ship = findShip(level, uuid, trackPos, origin);
            if (ship == null) {
                return null;
            }
            Vec3 pos = shipWorldPosition(level, ship);
            if (pos == null) {
                return null; // pose did not yield a world position - fall back to the radar track path
            }
            Vec3 vel = RadarTrackUtil.getVelocity(ship, level);
            return new Vec3[]{ pos, vel == null ? Vec3.ZERO : vel };
        }

        // Everything else (mobs, players, projectiles, items, Create contraption entities) is a normal Entity.
        // An entity RIDING a sub-level (e.g. a player standing on the turret platform) is physically moved into
        // Sable's plot space (Y around -2.3 million), so its position must be mapped back to the world too.
        Entity entity = level.getEntity(uuid);
        if (entity != null && entity.isAlive()) {
            Vec3 world = toWorldSpace(level, entity.position(), radarShip);
            if (world == null) {
                return null; // unmappable plot-frame position - fall back to the radar track path
            }
            return new Vec3[]{ world, entity.getDeltaMovement() };
        }
        return null;
    }

    /** Find a loaded ship by UUID, querying near the track's reported (plot) position and the world origin. */
    @Nullable
    private static SubLevel findShip(ServerLevel level, UUID uuid, @Nullable Vec3 trackPos, Vec3 origin) {
        if (trackPos != null) {
            SubLevel ship = findShipIn(level, uuid, trackPos, 512.0);
            if (ship != null) {
                return ship;
            }
        }
        return findShipIn(level, uuid, origin, SUBLEVEL_SEARCH_RADIUS);
    }

    @Nullable
    private static SubLevel findShipIn(ServerLevel level, UUID uuid, Vec3 center, double r) {
        AABB box = new AABB(center.x - r, center.y - r, center.z - r, center.x + r, center.y + r, center.z + r);
        for (SubLevel ship : SableUtils.getLoadedShips(level, box)) {
            if (ship != null && uuid.equals(ship.getUniqueId())) {
                return ship;
            }
        }
        return null;
    }

    /**
     * Map a plot-frame position back to world space; world positions pass through untouched. Returns null when the
     * position cannot be mapped - callers must refuse the target rather than aim at plot coordinates.
     *
     * <p>Resolution order: the ship whose plot chunk-grid contains the position (entities standing on a sub-level);
     * any ship whose bounds are near it; finally the radar's own ship - tracks from a sub-level-mounted radar are
     * reported in ITS frame, and target positions in that frame usually lie outside every plot (this is why
     * containment-only lookups silently passed garbage through).
     */
    @Nullable
    private static Vec3 toWorldSpace(ServerLevel level, Vec3 pos, @Nullable SubLevelAccess radarShip) {
        if (isWorldFrame(level, pos)) {
            return pos; // already a world position
        }
        SubLevelAccess ship = SableUtils.getShipManagingPos(level, BlockPos.containing(pos.x, pos.y, pos.z));
        if (ship == null) {
            ship = firstShipNear(level, pos, 64.0);
        }
        if (ship == null) {
            ship = radarShip;
        }
        if (ship == null) {
            return null;
        }
        Vector3d world = ship.logicalPose().transformPosition(new Vector3d(pos.x, pos.y, pos.z));
        Vec3 result = new Vec3(world.x(), world.y(), world.z());
        return isWorldFrame(level, result) ? result : null;
    }

    /**
     * The ship carrying the block at {@code plotPos} (a radar / muzzle riding a sub-level). Chunk-grid lookup first;
     * if that misses, take any loaded ship whose bounds intersect a small box around the block - plots are far apart,
     * so the only ship near a plot block is the one it belongs to.
     */
    @Nullable
    private static SubLevelAccess shipCarrying(ServerLevel level, @Nullable BlockPos plotPos) {
        if (plotPos == null || isWorldFrame(level, plotPos.getCenter())) {
            return null; // a world block rides no ship
        }
        SubLevelAccess managed = SableUtils.getShipManagingPos(level, plotPos);
        if (managed != null) {
            return managed;
        }
        return firstShipNear(level, plotPos.getCenter(), 64.0);
    }

    @Nullable
    private static SubLevel firstShipNear(ServerLevel level, Vec3 center, double r) {
        AABB box = new AABB(center.x - r, center.y - r, center.z - r, center.x + r, center.y + r, center.z + r);
        for (SubLevel ship : SableUtils.getLoadedShips(level, box)) {
            if (ship != null) {
                return ship;
            }
        }
        return null;
    }

    // Per-track position history for deriving true velocity (blocks/tick) from the live position change. Server-thread
    // only; advanced at most once per id per tick (multiple controllers share it); seeded/reset after a gap.
    private static final Map<String, double[]> VEL_DERIV = new HashMap<>(); // id -> {px, py, pz, tick, vx, vy, vz}
    private static final long VEL_DERIV_GAP_TICKS = 60;

    /**
     * Velocity (blocks/tick) from how far the target moved since last tick; 0 on first sight / after a gap.
     * The raw per-tick delta is low-passed by {@code smoothing} (EMA): position deltas quantize on steps, collisions
     * and sub-level pose updates, and the lead solve multiplies that noise by flight time - unsmoothed it twitches the
     * setpoint hard at close range, where a fraction of a block is whole degrees of aim.
     */
    private static Vec3 derivedVelocity(String id, Vec3 pos, long now, double smoothing) {
        if (VEL_DERIV.size() > 128) {
            VEL_DERIV.entrySet().removeIf(e -> now - (long) e.getValue()[3] > VEL_DERIV_GAP_TICKS);
        }
        double[] s = VEL_DERIV.get(id);
        if (s == null || now - (long) s[3] > VEL_DERIV_GAP_TICKS || now < (long) s[3]) {
            VEL_DERIV.put(id, new double[]{pos.x, pos.y, pos.z, now, 0.0, 0.0, 0.0});
            return Vec3.ZERO;
        }
        if ((long) s[3] == now) {
            return new Vec3(s[4], s[5], s[6]); // already derived this tick by another controller -> reuse
        }
        double inv = 1.0 / (now - (long) s[3]);
        double a = Math.max(0.05, Math.min(1.0, smoothing));
        double vx = s[4] + a * ((pos.x - s[0]) * inv - s[4]);
        double vy = s[5] + a * ((pos.y - s[1]) * inv - s[5]);
        double vz = s[6] + a * ((pos.z - s[2]) * inv - s[6]);
        s[0] = pos.x; s[1] = pos.y; s[2] = pos.z; s[3] = now; s[4] = vx; s[5] = vy; s[6] = vz;
        return new Vec3(vx, vy, vz);
    }

    /** Half-extent (blocks) of the box we search for a selected sub-level; the radar can't have picked one farther. */
    private static final double SUBLEVEL_SEARCH_RADIUS = 2048.0;

    /** |Y| beyond this is some mod's shipyard slot, not a world position; no real build reaches it. */
    private static final double SHIPYARD_Y_SANITY = 30000.0;

    /**
     * True when {@code pos} is a world position rather than sub-level (plot) storage. Sable keeps sub-level blocks in
     * the SAME dimension, far out on an X/Z plot chunk grid at NORMAL Y - so a Y test alone calls plot positions
     * "world" and silently leaks plot coordinates into world-space math (a radar riding the yaw platform anchored the
     * whole aim solve 200k blocks away). The container's own plot-bounds test is exact, so ask it. Callers mapping
     * positions through {@code SableUtils.getWorldVec} MUST check this: that helper returns its input unchanged when
     * the ship lookup misses.
     */
    public static boolean isWorldFrame(Level level, Vec3 pos) {
        if (Math.abs(pos.y) > SHIPYARD_Y_SANITY) {
            return false;
        }
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        return container == null || !container.inBounds(BlockPos.containing(pos.x, pos.y, pos.z));
    }

    /**
     * World-space center of a block that may live in plot storage: plot positions are mapped through their carrying
     * ship's pose; world blocks (or unmappable plot positions) fall back to the plain block center. This is the only
     * safe way to use a sub-level-mounted block (e.g. a radar riding the yaw platform) as a world-space anchor.
     */
    public static Vec3 blockWorldCenter(Level level, BlockPos pos) {
        Vec3 center = pos.getCenter();
        if (!(level instanceof ServerLevel serverLevel) || isWorldFrame(serverLevel, center)) {
            return center;
        }
        Vec3 world = toWorldSpace(serverLevel, center, shipCarrying(serverLevel, pos));
        return world != null ? world : center;
    }

    /** A ship's world-space center: its plot bounding-box center mapped through the ship's pose; null if unmappable. */
    @Nullable
    private static Vec3 shipWorldPosition(ServerLevel level, SubLevelAccess ship) {
        Vector3d center = ship.boundingBox().center(new Vector3d());
        Vec3 raw = new Vec3(center.x(), center.y(), center.z());
        if (isWorldFrame(level, raw)) {
            return raw; // bounds were already world-space
        }
        Vector3d world = ship.logicalPose().transformPosition(center);
        Vec3 result = new Vec3(world.x(), world.y(), world.z());
        return isWorldFrame(level, result) ? result : null;
    }

    /** Whether {@code id} is a ship the turret itself is built from (carries the radar or the muzzle marker). */
    private static boolean isOwnStructure(ServerLevel level, String id, @Nullable SubLevelAccess radarShip,
                                          @Nullable BlockPos ownStructurePos) {
        if (radarShip != null && radarShip.getUniqueId().toString().equals(id)) {
            return true;
        }
        SubLevelAccess ownShip = shipCarrying(level, ownStructurePos);
        return ownShip != null && ownShip.getUniqueId().toString().equals(id);
    }

    public static boolean isOwnStructureId(Level level, String id, @Nullable BlockPos radarPos,
                                           @Nullable BlockPos... ownStructurePositions) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return false;
        }
        SubLevelAccess radarShip = shipCarrying(serverLevel, radarPos);
        if (radarShip != null && radarShip.getUniqueId().toString().equals(id)) {
            return true;
        }
        if (ownStructurePositions == null) {
            return false;
        }
        for (BlockPos pos : ownStructurePositions) {
            SubLevelAccess ownShip = shipCarrying(serverLevel, pos);
            if (ownShip != null && ownShip.getUniqueId().toString().equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** True when the network's selected target IS the turret's own structure - shown by the status report. */
    public static boolean isOwnStructureSelected(Level level, BlockPos radarPos, @Nullable BlockPos ownStructurePos) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return false;
        }
        RadarNetworkLinks links = RadarNetworkLinks.get(serverLevel);
        BlockPos primaryRadarPos = links.primaryRadar(serverLevel.dimension(), radarPos);
        if (primaryRadarPos == null) {
            primaryRadarPos = radarPos;
        }
        NetworkData.Group group = findGroupForRadar(NetworkData.get(serverLevel), serverLevel.dimension(), primaryRadarPos);
        if (group == null || group.selectedTargetId == null) {
            return false;
        }
        return isOwnStructure(serverLevel, group.selectedTargetId, shipCarrying(serverLevel, radarPos), ownStructurePos);
    }

    /** One-line frame diagnostic for the status report: how the linked radar's position resolves to a frame. */
    public static String frameDebug(Level level, BlockPos radarPos) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return "client";
        }
        if (isWorldFrame(serverLevel, radarPos.getCenter())) {
            return "radar in world frame (y=" + radarPos.getY() + ")";
        }
        SubLevelAccess chunkLookup = SableUtils.getShipManagingPos(serverLevel, radarPos);
        SubLevelAccess ship = chunkLookup != null ? chunkLookup
                : firstShipNear(serverLevel, radarPos.getCenter(), 64.0);
        if (ship == null) {
            return "radar on sub-level (y=" + radarPos.getY() + ") but its ship is UNRESOLVED"
                    + " (chunk lookup miss, no loaded ship near its plot)";
        }
        Vector3d world = ship.logicalPose().transformPosition(
                new Vector3d(radarPos.getX() + 0.5, radarPos.getY() + 0.5, radarPos.getZ() + 0.5));
        return "radar on ship " + ship.getUniqueId().toString().substring(0, 8)
                + (chunkLookup != null ? " (chunk lookup)" : " (plot-box lookup)")
                + ", world pos ~ " + Math.round(world.x()) + ", " + Math.round(world.y()) + ", " + Math.round(world.z());
    }

    /** Find the filter-network group whose radar is {@code radarPos} in the given dimension. */
    @Nullable
    private static NetworkData.Group findGroupForRadar(NetworkData data, ResourceKey<Level> dim, BlockPos radarPos) {
        for (NetworkData.Group group : data.getGroups().values()) {
            if (!dim.equals(group.key.dim())) {
                continue;
            }
            if (radarPos.equals(group.radarPos)) {
                return group;
            }
        }
        return null;
    }

    /** Human-readable explanation of why {@link #bestTrackPosition} is (or isn't) returning a target. Debug only. */
    public static String debugStatus(Level level, BlockPos radarPos) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return "not a server level";
        }
        BlockEntity be = level.getBlockEntity(radarPos);
        if (!(be instanceof IRadar radar)) {
            return "linked block is not an IRadar: " + be;
        }
        RadarNetworkLinks links = RadarNetworkLinks.get(serverLevel);
        BlockPos primaryRadarPos = links.primaryRadar(serverLevel.dimension(), radarPos);
        if (primaryRadarPos == null) {
            primaryRadarPos = radarPos;
        }
        NetworkData.Group group = findGroupForRadar(NetworkData.get(serverLevel), serverLevel.dimension(), primaryRadarPos);
        if (group == null) {
            return "no filter-network group uses this radar (link a Network Filterer to it and select/auto-pick a target); "
                    + links.debugStatus(serverLevel.dimension(), radarPos);
        }
        if (group.selectedTargetId == null) {
            return "group found, but no target is selected or auto-picked yet";
        }
        RadarTrack track = findTrack(level, links.linkedRadars(serverLevel.dimension(), radarPos), group.selectedTargetId);
        Vec3 pos = track == null ? null : track.position();
        return "group found via radar=" + primaryRadarPos + ", selectedTargetId=" + group.selectedTargetId
                + ", resolvedPos=" + pos + ", " + links.debugStatus(serverLevel.dimension(), radarPos)
                + (pos == null ? " (selected track not currently in paired radar tracks)" : "");
    }
}

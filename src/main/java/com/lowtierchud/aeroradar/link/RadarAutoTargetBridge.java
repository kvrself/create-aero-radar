package com.lowtierchud.aeroradar.link;

import com.lowtierchud.aeroradar.block.controller.MechanicalAimControllerBlockEntity;
import com.lowtierchud.aeroradar.config.AeroRadarConfigs;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.behavior.networks.config.DetectionConfig;
import com.happysg.radar.block.behavior.networks.config.TargetingConfig;
import com.happysg.radar.block.radar.behavior.IRadar;
import com.happysg.radar.block.radar.track.RadarTrack;
import com.happysg.radar.block.radar.track.TrackCategory;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/**
 * Create: Radars 0.4.9.2 only auto-selects a target when its filter network has a Create auto pitch/yaw weapon
 * endpoint. Our mechanical controllers are not those classes, so they can be valid saved-data endpoints without
 * satisfying the filterer's internal engagement gate. This bridge keeps the same NetworkData selectedTargetId contract
 * but performs the missing auto-pick for filter groups that explicitly include one of this addon's controllers.
 */
public final class RadarAutoTargetBridge {

    private static final Map<String, AutoState> AUTO_STATE = new HashMap<>();
    private static final Map<String, Map<String, Long>> SABLE_COOLDOWNS = new HashMap<>();
    private static final Map<String, Map<String, Long>> YAW_DEADZONE_COOLDOWNS = new HashMap<>();
    private static final long YAW_DEADZONE_COOLDOWN_TICKS = 20L * 10L;

    private RadarAutoTargetBridge() {}

    public static void ensureAutoTarget(Level level, @Nullable BlockPos radarPos,
                                        MechanicalAimControllerBlockEntity controller,
                                        Vec3 pivotOrigin, Vec3 projectileOrigin,
                                        @Nullable BlockPos... ownStructurePositions) {
        if (!(level instanceof ServerLevel serverLevel) || radarPos == null) {
            return;
        }
        BlockPos controllerPos = controller.getBlockPos();

        NetworkData data = NetworkData.get(serverLevel);
        ResourceKey<Level> dim = serverLevel.dimension();
        BlockPos primaryRadarPos = RadarNetworkLinks.get(serverLevel).primaryRadar(dim, radarPos);
        if (primaryRadarPos == null) {
            primaryRadarPos = radarPos;
        }

        NetworkData.Group group = findGroupForRadar(data, dim, primaryRadarPos);
        if (group == null || !group.weaponEndpoints.contains(controllerPos)) {
            return;
        }

        String stateKey = dim.location() + "|" + group.key.filtererPos().asLong() + "|" + controllerPos.asLong();
        AutoState state = AUTO_STATE.get(stateKey);
        long now = serverLevel.getGameTime();
        long sableTargetTicks = secondsToTicks(AeroRadarConfigs.server().sableAutoTargetSeconds.get());
        long sableCooldownTicks = secondsToTicks(AeroRadarConfigs.server().sableAutoTargetCooldownSeconds.get());
        if (group.selectedTargetId != null && hasTrack(level, primaryRadarPos, group.selectedTargetId)) {
            if (state == null || !group.selectedTargetId.equals(state.targetId)) {
                return;
            }
            RadarTrack current = findTrack(level, primaryRadarPos, group.selectedTargetId);
            if (current != null && current.position() != null
                    && controller.isAutoTargetCandidateBlocked(pivotOrigin, projectileOrigin, current.position())) {
                YAW_DEADZONE_COOLDOWNS.computeIfAbsent(stateKey, ignored -> new HashMap<>())
                        .put(group.selectedTargetId, now + YAW_DEADZONE_COOLDOWN_TICKS);
                data.setSelectedTargetId(group, null);
                AUTO_STATE.remove(stateKey);
            } else if (current == null || current.trackCategory() != TrackCategory.SABLE
                    || now - state.selectedAtTick < sableTargetTicks) {
                return;
            } else {
                if (sableCooldownTicks > 0L) {
                    SABLE_COOLDOWNS.computeIfAbsent(stateKey, ignored -> new HashMap<>())
                            .put(group.selectedTargetId, now + sableCooldownTicks);
                }
                data.setSelectedTargetId(group, null);
                AUTO_STATE.remove(stateKey);
            }
        } else if (group.selectedTargetId != null && (state == null || !group.selectedTargetId.equals(state.targetId))) {
            return;
        }

        RadarTrack picked = pickTarget(serverLevel, group, primaryRadarPos, controller, pivotOrigin, projectileOrigin,
                stateKey,
                ownStructurePositions);
        data.setSelectedTargetId(group, picked == null ? null : picked.getId());
        if (picked == null) {
            AUTO_STATE.remove(stateKey);
        } else {
            AUTO_STATE.put(stateKey, new AutoState(picked.getId(), now));
        }
    }

    public static void rejectCurrentAutoTarget(Level level, @Nullable BlockPos radarPos,
                                               MechanicalAimControllerBlockEntity controller) {
        if (!(level instanceof ServerLevel serverLevel) || radarPos == null) {
            return;
        }
        NetworkData data = NetworkData.get(serverLevel);
        ResourceKey<Level> dim = serverLevel.dimension();
        BlockPos primaryRadarPos = RadarNetworkLinks.get(serverLevel).primaryRadar(dim, radarPos);
        if (primaryRadarPos == null) {
            primaryRadarPos = radarPos;
        }

        NetworkData.Group group = findGroupForRadar(data, dim, primaryRadarPos);
        if (group == null || group.selectedTargetId == null || !group.weaponEndpoints.contains(controller.getBlockPos())) {
            return;
        }

        String stateKey = dim.location() + "|" + group.key.filtererPos().asLong() + "|"
                + controller.getBlockPos().asLong();
        AutoState state = AUTO_STATE.get(stateKey);
        TargetingConfig targeting = TargetingConfig.fromTag(group.targetingTag);
        if ((state == null || !group.selectedTargetId.equals(state.targetId)) && !targeting.autoTarget()) {
            return;
        }

        YAW_DEADZONE_COOLDOWNS.computeIfAbsent(stateKey, ignored -> new HashMap<>())
                .put(group.selectedTargetId, serverLevel.getGameTime() + YAW_DEADZONE_COOLDOWN_TICKS);
        data.setSelectedTargetId(group, null);
        AUTO_STATE.remove(stateKey);
    }

    @Nullable
    private static NetworkData.Group findGroupForRadar(NetworkData data, ResourceKey<Level> dim, BlockPos radarPos) {
        for (NetworkData.Group group : data.getGroups().values()) {
            if (dim.equals(group.key.dim()) && radarPos.equals(group.radarPos)) {
                return group;
            }
        }
        return null;
    }

    private static boolean hasTrack(Level level, BlockPos radarPos, String id) {
        return findTrack(level, radarPos, id) != null;
    }

    @Nullable
    private static RadarTrack findTrack(Level level, BlockPos radarPos, String id) {
        for (BlockPos pos : RadarNetworkLinks.get((ServerLevel) level).linkedRadars(level.dimension(), radarPos)) {
            BlockEntity be = level.getBlockEntity(pos);
            if (!(be instanceof IRadar radar) || !radar.isRunning()) {
                continue;
            }
            for (RadarTrack track : radar.getTracks()) {
                if (track != null && id.equals(track.getId())) {
                    return track;
                }
            }
        }
        return null;
    }

    @Nullable
    private static RadarTrack pickTarget(ServerLevel level, NetworkData.Group group, BlockPos radarPos,
                                         MechanicalAimControllerBlockEntity controller,
                                         Vec3 pivotOrigin, Vec3 projectileOrigin, String stateKey,
                                         @Nullable BlockPos... ownStructurePositions) {
        TargetingConfig targeting = TargetingConfig.fromTag(group.targetingTag);
        if (!targeting.autoTarget()) {
            return null;
        }
        DetectionConfig detection = DetectionConfig.fromTag(group.detectionTag);
        Map<String, Long> cooldowns = SABLE_COOLDOWNS.computeIfAbsent(stateKey, ignored -> new HashMap<>());
        cooldowns.entrySet().removeIf(entry -> entry.getValue() <= level.getGameTime());
        Map<String, Long> yawDeadzoneCooldowns = YAW_DEADZONE_COOLDOWNS.computeIfAbsent(stateKey, ignored -> new HashMap<>());
        yawDeadzoneCooldowns.entrySet().removeIf(entry -> entry.getValue() <= level.getGameTime());

        RadarTrack best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos controllerPos = controller.getBlockPos();
        Vec3 origin = controllerPos.getCenter();
        for (BlockPos pos : RadarNetworkLinks.get(level).linkedRadars(level.dimension(), radarPos)) {
            BlockEntity be = level.getBlockEntity(pos);
            if (!(be instanceof IRadar radar) || !radar.isRunning()) {
                continue;
            }
            for (RadarTrack track : radar.getTracks()) {
                if (track == null || track.position() == null) {
                    continue;
                }
                if (!detection.test(track) || !targeting.test(track.trackCategory())) {
                    continue;
                }
                if (yawDeadzoneCooldowns.containsKey(track.getId())) {
                    continue;
                }
                if (track.trackCategory() == TrackCategory.SABLE) {
                    if (RadarTargeting.isOwnStructureId(level, track.getId(), radarPos, ownStructurePositions)) {
                        continue;
                    }
                    if (cooldowns.containsKey(track.getId())) {
                        continue;
                    }
                }
                if (controller.isAutoTargetCandidateBlocked(pivotOrigin, projectileOrigin, track.position())) {
                    continue;
                }
                double dist = track.position().distanceToSqr(origin);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = track;
                }
            }
        }
        return best;
    }

    private record AutoState(String targetId, long selectedAtTick) {
    }

    private static long secondsToTicks(int seconds) {
        return Math.max(0L, seconds * 20L);
    }
}

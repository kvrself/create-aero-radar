package com.lowtierchud.aeroradar.link;

import com.happysg.radar.block.radar.track.RadarTrack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RadarTrackMerging {

    private RadarTrackMerging() {
    }

    public static Collection<RadarTrack> merge(Level level, BlockPos radarPos, Collection<RadarTrack> original) {
        if (!(level instanceof ServerLevel serverLevel) || original == null) {
            return original;
        }

        List<BlockPos> linked = RadarNetworkLinks.get(serverLevel).linkedRadars(serverLevel.dimension(), radarPos);
        if (linked.size() <= 1) {
            return original;
        }

        Map<String, RadarTrack> byId = new LinkedHashMap<>();
        addFreshest(byId, original);
        for (BlockPos linkedRadar : linked) {
            if (linkedRadar.equals(radarPos)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(linkedRadar);
            if (be instanceof RawRadarTrackProvider provider) {
                addFreshest(byId, provider.createAeroRadar$rawTracks());
            }
        }
        return List.copyOf(byId.values());
    }

    private static void addFreshest(Map<String, RadarTrack> byId, Collection<RadarTrack> tracks) {
        if (tracks == null) {
            return;
        }
        for (RadarTrack track : tracks) {
            if (track == null || track.id() == null) {
                continue;
            }
            RadarTrack existing = byId.get(track.id());
            if (existing == null || track.scannedTime() > existing.scannedTime()) {
                byId.put(track.id(), track);
            }
        }
    }
}

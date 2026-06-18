package com.lowtierchud.aeroradar.link;

import com.happysg.radar.block.radar.track.RadarTrack;

import java.util.Collection;

public interface RawRadarTrackProvider {
    Collection<RadarTrack> createAeroRadar$rawTracks();
}

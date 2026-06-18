package com.lowtierchud.aeroradar.mixin;

import com.lowtierchud.aeroradar.link.RadarTrackMerging;
import com.lowtierchud.aeroradar.link.RawRadarTrackProvider;
import com.happysg.radar.block.radar.behavior.RadarScanningBlockBehavior;
import com.happysg.radar.block.radar.plane.StationaryRadarBlockEntity;
import com.happysg.radar.block.radar.track.RadarTrack;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.List;

@Mixin(StationaryRadarBlockEntity.class)
public abstract class StationaryRadarBlockEntityMixin implements RawRadarTrackProvider {

    @Shadow(remap = false)
    private RadarScanningBlockBehavior scanningBehavior;

    @Override
    public Collection<RadarTrack> createAeroRadar$rawTracks() {
        return scanningBehavior == null ? List.of() : scanningBehavior.getRadarTracks();
    }

    @Inject(method = "getTracks", at = @At("RETURN"), cancellable = true, remap = false)
    private void createAeroRadar$mergePairedRadarTracks(CallbackInfoReturnable<Collection<RadarTrack>> cir) {
        BlockEntity self = (BlockEntity) (Object) this;
        Level level = self.getLevel();
        BlockPos pos = self.getBlockPos();
        cir.setReturnValue(RadarTrackMerging.merge(level, pos, cir.getReturnValue()));
    }
}

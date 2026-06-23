package com.lowtierchud.aeroradar.mixin;

import com.lowtierchud.aeroradar.block.controller.MechanicalYawControllerBlockEntity;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(SwivelBearingBlockEntity.class)
public abstract class SwivelBearingBlockEntityMixin {

    @Redirect(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getBestNeighborSignal(Lnet/minecraft/core/BlockPos;)I"
            ),
            remap = false
    )
    private int createAeroRadar$ignoreManualYawRedstoneLock(Level level, BlockPos pos) {
        if (MechanicalYawControllerBlockEntity.shouldBypassSwivelBearingRedstoneLock(level, pos)) {
            return 0;
        }
        return level.getBestNeighborSignal(pos);
    }
}

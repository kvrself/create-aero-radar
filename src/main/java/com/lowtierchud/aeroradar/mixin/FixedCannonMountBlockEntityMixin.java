package com.lowtierchud.aeroradar.mixin;

import com.lowtierchud.aeroradar.link.CbcFixedMounts;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "rbasamoyai.createbigcannons.cannon_control.fixed_cannon_mount.FixedCannonMountBlockEntity")
public abstract class FixedCannonMountBlockEntityMixin {

    @Inject(method = "applyRotation", at = @At("RETURN"), remap = false)
    private void createAeroRadar$applyFractionalParallaxYaw(CallbackInfo ci) {
        CbcFixedMounts.applyFractionalYaw(this);
    }
}

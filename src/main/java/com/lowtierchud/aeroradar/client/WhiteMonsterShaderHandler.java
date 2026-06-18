package com.lowtierchud.aeroradar.client;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import com.lowtierchud.aeroradar.registry.AeroRadarEffects;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

public class WhiteMonsterShaderHandler {

    private static final ResourceLocation SHADER =
            ResourceLocation.fromNamespaceAndPath(CreateAeroRadar.MODID, "shaders/post/white_monster.json");

    private static boolean shaderActive;

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean shouldUseShader = minecraft.player != null
                && minecraft.level != null
                && minecraft.player.hasEffect(AeroRadarEffects.WHITE_MONSTER);

        if (shouldUseShader) {
            if (!shaderActive || minecraft.gameRenderer.currentEffect() == null) {
                minecraft.gameRenderer.loadEffect(SHADER);
                shaderActive = true;
            }
            return;
        }

        if (shaderActive) {
            minecraft.gameRenderer.shutdownEffect();
            minecraft.gameRenderer.checkEntityPostEffect(minecraft.getCameraEntity());
            shaderActive = false;
        }
    }
}

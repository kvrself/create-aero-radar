package com.lowtierchud.aeroradar.link;

import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.content.contraptions.OrientedContraptionEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollValueBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Runtime-only compatibility with Create Big Cannons fixed cannon mounts. */
public final class CbcFixedMounts {

    private static final ResourceLocation FIXED_MOUNT_ID =
            ResourceLocation.fromNamespaceAndPath("createbigcannons", "fixed_cannon_mount");
    private static final String FIXED_SCROLL_CLASS =
            "rbasamoyai.createbigcannons.cannon_control.fixed_cannon_mount.FixedCannonMountBlockEntity$FixedCannonMountScrollValueBehaviour";
    private static final Map<Object, Double> FRACTIONAL_YAW =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static Field mountedContraptionField;

    private CbcFixedMounts() {}

    public static boolean isFixedMount(Level level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return false;
        }
        ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock());
        return FIXED_MOUNT_ID.equals(blockId) || be.getClass().getName().endsWith(".FixedCannonMountBlockEntity");
    }

    public static boolean setYawAdjustment(Level level, BlockPos pos, double degrees) {
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof SmartBlockEntity smart)) {
            return false;
        }
        ScrollValueBehaviour yaw = findFixedMountYawBehaviour(smart);
        if (yaw == null) {
            return false;
        }
        int wholeDegrees = (int) Math.round(degrees);
        yaw.setValue(wholeDegrees);
        double remainder = degrees - wholeDegrees;
        if (Math.abs(remainder) < 1.0e-4) {
            FRACTIONAL_YAW.remove(be);
        } else {
            FRACTIONAL_YAW.put(be, remainder);
        }
        return true;
    }

    public static boolean setFiring(Level level, BlockPos pos, boolean firing) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return false;
        }
        try {
            Method method = be.getClass().getMethod("onRedstoneUpdate",
                    boolean.class, boolean.class, boolean.class, boolean.class, int.class);
            method.setAccessible(true);
            method.invoke(be, firing, false, false, false, firing ? 15 : 0);
            return true;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException
                 | RuntimeException ignored) {
            return false;
        }
    }

    public static void applyFractionalYaw(Object fixedMountBlockEntity) {
        double fractional = FRACTIONAL_YAW.getOrDefault(fixedMountBlockEntity, 0.0);
        if (Math.abs(fractional) < 1.0e-4) {
            return;
        }
        Object mountedContraption = mountedContraption(fixedMountBlockEntity);
        if (mountedContraption instanceof OrientedContraptionEntity oriented) {
            oriented.yaw += (float) fractional;
        }
    }

    private static ScrollValueBehaviour findFixedMountYawBehaviour(SmartBlockEntity smart) {
        for (BlockEntityBehaviour behaviour : smart.getAllBehaviours()) {
            if (!(behaviour instanceof ScrollValueBehaviour scroll)
                    || !FIXED_SCROLL_CLASS.equals(behaviour.getClass().getName())) {
                continue;
            }
            if (!setsPitch(behaviour)) {
                return scroll;
            }
        }
        return null;
    }

    private static boolean setsPitch(BlockEntityBehaviour behaviour) {
        try {
            Method method = behaviour.getClass().getMethod("setsPitch");
            Object value = method.invoke(behaviour);
            return value instanceof Boolean pitch && pitch;
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return false;
        }
    }

    private static Object mountedContraption(Object fixedMountBlockEntity) {
        try {
            Field field = mountedContraptionField;
            if (field == null || field.getDeclaringClass() != fixedMountBlockEntity.getClass()) {
                field = fixedMountBlockEntity.getClass().getDeclaredField("mountedContraption");
                field.setAccessible(true);
                mountedContraptionField = field;
            }
            return field.get(fixedMountBlockEntity);
        } catch (NoSuchFieldException | IllegalAccessException ignored) {
            return null;
        }
    }
}

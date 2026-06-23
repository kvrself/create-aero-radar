package com.lowtierchud.aeroradar.item;

import com.lowtierchud.aeroradar.block.controller.MechanicalYawControllerBlockEntity;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

public class BallisticsDebugStickItem extends Item {

    public BallisticsDebugStickItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        BlockEntity be = level.getBlockEntity(context.getClickedPos());
        if (!(be instanceof MechanicalYawControllerBlockEntity controller)) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide && context.getPlayer() != null) {
            for (Component line : controller.ballisticsDebugReport()) {
                context.getPlayer().displayClientMessage(line, false);
            }
        }
        return InteractionResult.SUCCESS;
    }
}

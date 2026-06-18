package com.lowtierchud.aeroradar.block.controller;

import com.simibubi.create.content.kinetics.base.IRotate;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.content.kinetics.simpleRelays.ICogWheel;
import com.simibubi.create.foundation.block.IBE;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.function.Supplier;

/**
 * Shared block for the Mechanical Yaw / Pitch Controllers. It is a small {@link ICogWheel} (axis from placement, like
 * any Create cogwheel) so it meshes directly with the adjacent Simulated swivel bearing's cogwheel. The block entity
 * generates the controlled rotation that aims the bearing. One block class, registered twice with different BE types.
 *
 * <p>Orient it like a normal cog: for a yaw swivel the cog axis is vertical (place it beside the bearing so the teeth
 * mesh); for a pitch swivel the axis is horizontal. Power is sensed from the two axis-end faces (see the block entity).
 */
public class MechanicalAimControllerBlock extends RotatedPillarKineticBlock implements ICogWheel, IBE<MechanicalAimControllerBlockEntity> {

    private final Supplier<BlockEntityType<? extends MechanicalAimControllerBlockEntity>> beType;
    private final boolean yawController;

    public MechanicalAimControllerBlock(Properties properties,
                                        Supplier<BlockEntityType<? extends MechanicalAimControllerBlockEntity>> beType,
                                        boolean yawController) {
        super(properties);
        this.beType = beType;
        this.yawController = yawController;
    }

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return state.getValue(AXIS);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        BlockState state = super.getStateForPlacement(context);
        return state == null ? null : state.setValue(AXIS, placementAxis(context));
    }

    /**
     * Pick the cog axis that can actually drive this controller's bearing instead of trusting the clicked face.
     * A yaw swivel always rotates on Y, so a yaw controller's cog must be vertical - replacing one by clicking a side
     * face used to leave a horizontal cog that silently never matched/meshed its bearing (the turret just held). A
     * pitch controller copies the nearest horizontal-axis swivel bearing if one is in mesh-search range, else falls
     * back to the clicked face (never vertical).
     */
    private Direction.Axis placementAxis(BlockPlaceContext context) {
        if (yawController) {
            return Direction.Axis.Y;
        }
        Direction.Axis nearest = nearestHorizontalBearingAxis(context.getLevel(), context.getClickedPos());
        if (nearest != null) {
            return nearest;
        }
        Direction.Axis clicked = context.getClickedFace().getAxis();
        return clicked == Direction.Axis.Y ? context.getHorizontalDirection().getAxis() : clicked;
    }

    /** Rotation axis of the closest horizontal-axis swivel bearing within the block entity's bearing-search radius. */
    @Nullable
    private static Direction.Axis nearestHorizontalBearingAxis(Level level, BlockPos pos) {
        int r = 3;
        Direction.Axis best = null;
        double bestDistSqr = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-r, -r, -r), pos.offset(r, r, r))) {
            if (!(level.getBlockEntity(p) instanceof SwivelBearingBlockEntity bearing)) continue;
            BlockState state = bearing.getBlockState();
            if (!(state.getBlock() instanceof IRotate rotate)) continue;
            Direction.Axis axis = rotate.getRotationAxis(state);
            if (axis == null || axis == Direction.Axis.Y) continue;
            double d = pos.distSqr(p);
            if (d < bestDistSqr) {
                bestDistSqr = d;
                best = axis;
            }
        }
        return best;
    }

    @Override
    public boolean hasShaftTowards(LevelReader world, BlockPos pos, BlockState state, Direction face) {
        // Pure cog: it transmits only through its teeth (meshing the swivel), never through an end shaft. This keeps
        // a player-powered shaft on the axis faces as a SEPARATE network we can sense without a rotation conflict.
        return false;
    }

    @Override
    public boolean isDedicatedCogWheel() {
        return true;
    }

    @Override
    public Class<MechanicalAimControllerBlockEntity> getBlockEntityClass() {
        return MechanicalAimControllerBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends MechanicalAimControllerBlockEntity> getBlockEntityType() {
        return beType.get();
    }
}

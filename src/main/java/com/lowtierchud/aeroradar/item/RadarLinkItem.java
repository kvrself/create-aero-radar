package com.lowtierchud.aeroradar.item;

import com.lowtierchud.aeroradar.block.controller.MechanicalAimControllerBlockEntity;
import com.lowtierchud.aeroradar.link.CbcFixedMounts;
import com.lowtierchud.aeroradar.link.RadarNetworkLinks;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.behavior.networks.WeaponNetworkData;
import com.happysg.radar.block.controller.networkcontroller.NetworkFiltererBlockEntity;
import com.happysg.radar.block.radar.behavior.IRadar;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.jetbrains.annotations.Nullable;

/**
 * Two-click linking tool that binds a Create: Radars radar to one of this addon's aim controllers, with zero
 * changes to Create: Radars. Right-click a radar (anything implementing {@link IRadar}) to remember it, then
 * right-click a {@link MechanicalAimControllerBlockEntity} to store that radar's position via
 * {@link MechanicalAimControllerBlockEntity#setLinkedRadar(BlockPos)}. Sneak-click to clear a pending selection.
 * Sneak-right-click any non-controller block with no pending selection to remember it as a muzzle/reference point, then
 * right-click a controller to bind it via {@link MechanicalAimControllerBlockEntity#setLinkedMuzzle(BlockPos)}.
 *
 * <p>The link is handled in {@link #onRightClickBlock(PlayerInteractEvent.RightClickBlock)} instead of
 * {@link Item#useOn} so it always wins over a block's own right-click (e.g. the radar bearing opens a GUI) - the
 * same reason Create: Radars routes its data-link item through an interaction event. Nothing on the radar side
 * participates: the radar exposes {@link IRadar#getTracks()} publicly, so this is purely an addon-side binding.
 */
public class RadarLinkItem extends Item {

    private static final String RADAR_KEY = "LinkedRadar";
    private static final String MUZZLE_KEY = "LinkedMuzzle";
    private static final String MUZZLE_FACE_KEY = "LinkedMuzzleFace";
    private static final String GUN_A_KEY = "LinkedParallaxGunA";
    private static final String GUN_B_KEY = "LinkedParallaxGunB";
    private static final String FILTERER_KEY = "LinkedFilterer";

    public RadarLinkItem(Properties properties) {
        super(properties);
    }

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        ItemStack stack = event.getItemStack();
        if (!(stack.getItem() instanceof RadarLinkItem)) {
            return;
        }

        InteractionResult result = handle(event.getLevel(), event.getPos(), event.getFace(), event.getEntity(), stack);
        if (result != null) {
            event.setCanceled(true);
            event.setCancellationResult(result);
        }
    }

    @Nullable
    private static InteractionResult handle(Level level, BlockPos pos, @Nullable Direction face, Player player, ItemStack stack) {
        // Sneak clears a pending selection (only intercept when there is one, so it doesn't eat other clicks).
        if (player.isShiftKeyDown() && hasSelection(stack)) {
            if (!level.isClientSide) {
                clearSelection(stack);
                player.displayClientMessage(Component.translatable("item.create_aero_radar.radar_link.cleared"), true);
            }
            return InteractionResult.SUCCESS;
        }

        BlockEntity be = level.getBlockEntity(pos);

        // Parallax gun selection: right-click two CBC fixed cannon mounts, then right-click the yaw controller.
        if (CbcFixedMounts.isFixedMount(level, pos)) {
            if (!level.isClientSide) {
                BlockPos gunA = getSelectedGunA(stack);
                BlockPos gunB = getSelectedGunB(stack);
                if (gunA == null || gunB != null) {
                    setSelectedGunA(stack, pos);
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.gun_a_selected",
                                    pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.AQUA), true);
                } else if (gunA.equals(pos)) {
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.gun_duplicate")
                                    .withStyle(ChatFormatting.RED), true);
                } else {
                    setSelectedGunB(stack, pos);
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.gun_b_selected",
                                    pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.AQUA), true);
                }
            }
            return InteractionResult.SUCCESS;
        }

        // Create: Radars auto-target bridge: click a Network Filterer, then this addon's controller. Create: Radars
        // only auto-picks targets for filter networks that have a weapon group/endpoint.
        if (be instanceof NetworkFiltererBlockEntity) {
            if (!level.isClientSide) {
                setSelectedFilterer(stack, pos);
                player.displayClientMessage(
                        Component.translatable("item.create_aero_radar.radar_link.filterer_selected",
                                pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.AQUA), true);
            }
            return InteractionResult.SUCCESS;
        }

        // Click 2 for radar pairing: click a spinning radar, then a plane/non-spinning radar. The spinning radar stays
        // the Create: Radars network owner; the plane radar contributes its narrow lock FOV/tracks.
        if (be instanceof IRadar) {
            BlockPos selectedRadar = getSelectedRadar(stack);
            if (selectedRadar != null && !selectedRadar.equals(pos)) {
                if (!level.isClientSide) {
                    linkRadarPair(level, selectedRadar, pos, player, stack);
                }
                return InteractionResult.SUCCESS;
            }

            // Click 1: pick a radar.
            if (!level.isClientSide) {
                setSelectedRadar(stack, pos);
                player.displayClientMessage(
                        Component.translatable("item.create_aero_radar.radar_link.radar_selected",
                                pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.AQUA), true);
            }
            return InteractionResult.SUCCESS;
        }

        // Click 2: bind the remembered radar to a controller.
        if (be instanceof MechanicalAimControllerBlockEntity controller) {
            BlockPos radarPos = getSelectedRadar(stack);
            BlockPos muzzlePos = getSelectedMuzzle(stack);
            BlockPos gunA = getSelectedGunA(stack);
            BlockPos gunB = getSelectedGunB(stack);
            BlockPos filtererPos = getSelectedFilterer(stack);
            if (radarPos == null && muzzlePos == null && gunA == null && gunB == null && filtererPos == null) {
                // Nothing pending -> the click is an inspection: report why the controller is or isn't aiming.
                if (!level.isClientSide) {
                    for (Component line : controller.statusReport()) {
                        player.displayClientMessage(line, false);
                    }
                }
                return InteractionResult.SUCCESS;
            }
            if (!level.isClientSide) {
                if (radarPos != null) {
                    controller.setLinkedRadar(radarPos);
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.linked",
                                    radarPos.getX(), radarPos.getY(), radarPos.getZ()).withStyle(ChatFormatting.GREEN), true);
                    for (Component line : controller.statusReport()) {
                        player.displayClientMessage(line, false);
                    }
                } else if (muzzlePos != null) {
                    controller.setLinkedMuzzle(muzzlePos, getSelectedMuzzleFace(stack));
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.muzzle_linked",
                                    muzzlePos.getX(), muzzlePos.getY(), muzzlePos.getZ()).withStyle(ChatFormatting.GREEN), true);
                } else if (gunA != null && gunB != null) {
                    controller.setParallaxGuns(gunA, gunB);
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.guns_linked",
                                    gunA.getX(), gunA.getY(), gunA.getZ(),
                                    gunB.getX(), gunB.getY(), gunB.getZ()).withStyle(ChatFormatting.GREEN), true);
                } else if (filtererPos != null) {
                    linkControllerToFilterer(level, filtererPos, pos, player);
                } else {
                    player.displayClientMessage(
                            Component.translatable("item.create_aero_radar.radar_link.gun_pair_incomplete")
                                    .withStyle(ChatFormatting.RED), true);
                }
                clearSelection(stack);
            }
            return InteractionResult.SUCCESS;
        }

        // Alternate click 1: sneak-pick a muzzle/reference block. This marker should be at the actual projectile spawn
        // point or the closest block center to it; on Sable sub-levels it is transformed to world space every tick.
        // The CLICKED FACE is remembered too: it tells the yaw controller which side of the build is the barrel.
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide) {
                setSelectedMuzzle(stack, pos, face);
                player.displayClientMessage(
                        Component.translatable("item.create_aero_radar.radar_link.muzzle_selected",
                                pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.AQUA), true);
            }
            return InteractionResult.SUCCESS;
        }

        return null; // neither a radar nor a controller - let the click pass through untouched
    }

    private static void linkControllerToFilterer(Level level, BlockPos filtererPos, BlockPos controllerPos,
                                                 Player player) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        if (!(level.getBlockEntity(filtererPos) instanceof NetworkFiltererBlockEntity filterer)) {
            player.displayClientMessage(
                    Component.translatable("item.create_aero_radar.radar_link.filterer_missing")
                            .withStyle(ChatFormatting.RED), true);
            return;
        }

        WeaponNetworkData weaponData = WeaponNetworkData.get(serverLevel);
        WeaponNetworkData.Group weaponGroup = weaponData.getOrCreateGroup(serverLevel.dimension(), controllerPos);
        weaponData.tryMergeIntoGroup(weaponGroup, controllerPos, null, null);

        NetworkData filterData = NetworkData.get(serverLevel);
        NetworkData.Group filterGroup = filterData.getOrCreateGroup(serverLevel.dimension(), filtererPos);
        if (!filterData.canAttachWeaponEndpoint(filterGroup, controllerPos, controllerPos)) {
            player.displayClientMessage(
                    Component.translatable("item.create_aero_radar.radar_link.weapon_group_denied")
                            .withStyle(ChatFormatting.RED), true);
            return;
        }
        filterData.attachWeaponEndpoint(filterGroup, controllerPos, controllerPos);
        filterer.applyFiltersToNetwork();

        player.displayClientMessage(
                Component.translatable("item.create_aero_radar.radar_link.weapon_group_linked",
                        filtererPos.getX(), filtererPos.getY(), filtererPos.getZ())
                        .withStyle(ChatFormatting.GREEN), true);
    }

    private static void linkRadarPair(Level level, BlockPos firstPos, BlockPos secondPos, Player player, ItemStack stack) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        BlockEntity firstBe = level.getBlockEntity(firstPos);
        BlockEntity secondBe = level.getBlockEntity(secondPos);
        if (!(firstBe instanceof IRadar firstRadar) || !(secondBe instanceof IRadar secondRadar)) {
            player.displayClientMessage(Component.translatable("item.create_aero_radar.radar_link.radar_pair_missing")
                    .withStyle(ChatFormatting.RED), true);
            clearSelection(stack);
            return;
        }

        String firstType = firstRadar.getRadarType();
        String secondType = secondRadar.getRadarType();
        boolean firstSpinning = "spinning".equals(firstType);
        boolean secondSpinning = "spinning".equals(secondType);
        if (firstSpinning == secondSpinning) {
            player.displayClientMessage(Component.translatable("item.create_aero_radar.radar_link.radar_pair_wrong_types")
                    .withStyle(ChatFormatting.RED), true);
            clearSelection(stack);
            return;
        }

        BlockPos spinning = firstSpinning ? firstPos : secondPos;
        BlockPos plane = firstSpinning ? secondPos : firstPos;
        RadarNetworkLinks.get(serverLevel).link(serverLevel.dimension(), spinning, plane);
        clearSelection(stack);
        player.displayClientMessage(
                Component.translatable("item.create_aero_radar.radar_link.radar_pair_linked",
                        spinning.getX(), spinning.getY(), spinning.getZ(),
                        plane.getX(), plane.getY(), plane.getZ()).withStyle(ChatFormatting.GREEN), true);
    }

    // --- pending-selection state, stored per-stack in CUSTOM_DATA (mirrors Create: Radars' link item) ---

    private static CompoundTag tagOf(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    private static void setSelectedRadar(ItemStack stack, BlockPos pos) {
        CompoundTag tag = tagOf(stack);
        tag.remove(MUZZLE_KEY);
        tag.remove(MUZZLE_FACE_KEY);
        tag.remove(GUN_A_KEY);
        tag.remove(GUN_B_KEY);
        tag.remove(FILTERER_KEY);
        tag.putLong(RADAR_KEY, pos.asLong());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    private static void setSelectedMuzzle(ItemStack stack, BlockPos pos, @Nullable Direction face) {
        CompoundTag tag = tagOf(stack);
        tag.remove(RADAR_KEY);
        tag.remove(GUN_A_KEY);
        tag.remove(GUN_B_KEY);
        tag.remove(FILTERER_KEY);
        tag.putLong(MUZZLE_KEY, pos.asLong());
        if (face != null) {
            tag.putInt(MUZZLE_FACE_KEY, face.get3DDataValue());
        } else {
            tag.remove(MUZZLE_FACE_KEY);
        }
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    @Nullable
    private static Direction getSelectedMuzzleFace(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(MUZZLE_FACE_KEY, Tag.TAG_INT)
                ? Direction.from3DDataValue(tag.getInt(MUZZLE_FACE_KEY)) : null;
    }

    private static void setSelectedGunA(ItemStack stack, BlockPos pos) {
        CompoundTag tag = tagOf(stack);
        tag.remove(RADAR_KEY);
        tag.remove(MUZZLE_KEY);
        tag.remove(MUZZLE_FACE_KEY);
        tag.remove(FILTERER_KEY);
        tag.remove(GUN_B_KEY);
        tag.putLong(GUN_A_KEY, pos.asLong());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    private static void setSelectedFilterer(ItemStack stack, BlockPos pos) {
        CompoundTag tag = tagOf(stack);
        tag.remove(RADAR_KEY);
        tag.remove(MUZZLE_KEY);
        tag.remove(MUZZLE_FACE_KEY);
        tag.remove(GUN_A_KEY);
        tag.remove(GUN_B_KEY);
        tag.putLong(FILTERER_KEY, pos.asLong());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    private static void setSelectedGunB(ItemStack stack, BlockPos pos) {
        CompoundTag tag = tagOf(stack);
        tag.putLong(GUN_B_KEY, pos.asLong());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    @Nullable
    private static BlockPos getSelectedRadar(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(RADAR_KEY, Tag.TAG_LONG) ? BlockPos.of(tag.getLong(RADAR_KEY)) : null;
    }

    @Nullable
    private static BlockPos getSelectedMuzzle(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(MUZZLE_KEY, Tag.TAG_LONG) ? BlockPos.of(tag.getLong(MUZZLE_KEY)) : null;
    }

    @Nullable
    private static BlockPos getSelectedGunA(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(GUN_A_KEY, Tag.TAG_LONG) ? BlockPos.of(tag.getLong(GUN_A_KEY)) : null;
    }

    @Nullable
    private static BlockPos getSelectedGunB(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(GUN_B_KEY, Tag.TAG_LONG) ? BlockPos.of(tag.getLong(GUN_B_KEY)) : null;
    }

    @Nullable
    private static BlockPos getSelectedFilterer(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(FILTERER_KEY, Tag.TAG_LONG) ? BlockPos.of(tag.getLong(FILTERER_KEY)) : null;
    }

    private static boolean hasSelection(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        return tag.contains(RADAR_KEY, Tag.TAG_LONG)
                || tag.contains(MUZZLE_KEY, Tag.TAG_LONG)
                || tag.contains(GUN_A_KEY, Tag.TAG_LONG)
                || tag.contains(GUN_B_KEY, Tag.TAG_LONG)
                || tag.contains(FILTERER_KEY, Tag.TAG_LONG);
    }

    private static void clearSelection(ItemStack stack) {
        CompoundTag tag = tagOf(stack);
        tag.remove(RADAR_KEY);
        tag.remove(MUZZLE_KEY);
        tag.remove(MUZZLE_FACE_KEY);
        tag.remove(GUN_A_KEY);
        tag.remove(GUN_B_KEY);
        tag.remove(FILTERER_KEY);
        if (tag.isEmpty()) {
            stack.remove(DataComponents.CUSTOM_DATA);
        } else {
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        }
    }
}

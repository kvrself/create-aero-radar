package com.lowtierchud.aeroradar.link;

import com.lowtierchud.aeroradar.config.AeroRadarServerConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.Container;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;

/** Optional runtime bridge to Create: Radars' CBC ballistics helpers. */
public final class CbcBallisticsResolver {

    private static final int MOUNT_SEARCH_RADIUS = 8;
    private static final int AMMO_BOX_SEARCH_RADIUS = 6;
    private static final double ENTITY_SEARCH_RADIUS = 16.0;
    private static final int REFLECTIVE_SCAN_DEPTH = 5;
    private static final double ROBINS_COEFFICIENT = 1991.0;
    private static final double ROBINS_METERS_PER_SECOND_TO_BLOCKS_PER_TICK = 1.0 / 80.0;
    private static final double FULL_BIG_CARTRIDGE_MASS_KG = 252.0605;
    private static final double AUTOCANNON_CARTRIDGE_MASS_KG = 11.8153;

    private CbcBallisticsResolver() {}

    @Nullable
    public static BallisticProfile resolve(Level level, @Nullable BlockPos markerPos, Vec3 origin,
                                           AeroRadarServerConfig cfg) {
        if (!(level instanceof ServerLevel serverLevel) || markerPos == null) {
            return null;
        }
        Object mountedCannon = findMountedCannon(serverLevel, markerPos, origin);
        if (mountedCannon == null) {
            return null;
        }
        try {
            Class<?> cannonUtil = Class.forName("com.happysg.radar.compat.cbc.CannonUtil");
            int barrelLength = (int) number(invokeStatic(cannonUtil, "getBarrelLength", mountedCannon), 0.0);
            RobinsLoad robinsLoad = robinsLoad(mountedCannon, serverLevel, markerPos);
            double speed = robinsLoad == null ? 0.0 : robinsVelocityBlocksPerTick(robinsLoad, barrelLength);
            String source = robinsLoad == null ? mountedCannon.getClass().getSimpleName()
                    : "Robins " + robinsLoad.projectileName;
            if (speed <= 1.0e-6) {
                speed = number(invokeStatic(cannonUtil, "getInitialVelocity", mountedCannon, serverLevel), 0.0);
            }
            if (speed <= 1.0e-6) {
                return null;
            }
            double gravity = number(invokeStatic(cannonUtil, "getProjectileGravity", mountedCannon, serverLevel),
                    cfg.projectileGravity.getF());
            double drag = number(invokeStatic(cannonUtil, "getProjectileDrag", mountedCannon, serverLevel),
                    cfg.projectileDrag.getF());
            boolean quadratic = cfg.projectileQuadraticDrag.get();
            Object ballistics = invokeStatic(cannonUtil, "getBallistics", mountedCannon, serverLevel);
            if (ballistics != null) {
                quadratic = bool(invokeNoArg(ballistics, "isQuadraticDrag"), quadratic);
            }
            int maxFlightTicks = (int) number(invokeStatic(cannonUtil, "getAutocannonLifetimeTicks", mountedCannon),
                    cfg.maxFlightTicks.get());
            if (maxFlightTicks <= 0) {
                maxFlightTicks = cfg.maxFlightTicks.get();
            }

            // Create: Radars treats gravity magnitude in some solvers; this addon integrates with negative Y gravity.
            double addonGravity = gravity > 0.0 ? -gravity : gravity;
            return new BallisticProfile(speed, addonGravity, drag, quadratic, maxFlightTicks, barrelLength,
                    source);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    public static boolean hasMountedCannon(Level level, @Nullable BlockPos markerPos, Vec3 origin) {
        return level instanceof ServerLevel serverLevel
                && markerPos != null
                && findMountedCannon(serverLevel, markerPos, origin) != null;
    }

    @Nullable
    private static Object findMountedCannon(ServerLevel level, BlockPos markerPos, Vec3 origin) {
        Object direct = mountedCannonFromBlockEntity(level.getBlockEntity(markerPos));
        if (direct != null) {
            return direct;
        }

        for (BlockPos pos : BlockPos.betweenClosed(
                markerPos.offset(-MOUNT_SEARCH_RADIUS, -MOUNT_SEARCH_RADIUS, -MOUNT_SEARCH_RADIUS),
                markerPos.offset(MOUNT_SEARCH_RADIUS, MOUNT_SEARCH_RADIUS, MOUNT_SEARCH_RADIUS))) {
            Object found = mountedCannonFromBlockEntity(level.getBlockEntity(pos));
            if (found != null) {
                return found;
            }
        }

        AABB box = AABB.ofSize(origin, ENTITY_SEARCH_RADIUS * 2.0, ENTITY_SEARCH_RADIUS * 2.0,
                ENTITY_SEARCH_RADIUS * 2.0);
        Object best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity entity : level.getEntitiesOfClass(Entity.class, box)) {
            Object contraption = mountedCannonFromPitchEntity(entity);
            if (contraption == null) {
                continue;
            }
            double dist = entity.position().distanceToSqr(origin);
            if (dist < bestDist) {
                bestDist = dist;
                best = contraption;
            }
        }
        return best;
    }

    @Nullable
    private static RobinsLoad robinsLoad(Object mountedCannon, ServerLevel level, BlockPos markerPos) {
        Object present = fieldValue(mountedCannon, "presentBlockEntities");
        if (!(present instanceof Map<?, ?> blockEntities)) {
            return null;
        }

        double projectileMass = 0.0;
        String projectileName = null;
        double powderMass = 0.0;
        for (Object value : blockEntities.values()) {
            if (!(value instanceof BlockEntity be)) {
                continue;
            }
            ProjectileMass inventoryProjectile = findProjectileInObject(be, new IdentityHashMap<>(), 0);
            if (inventoryProjectile != null && inventoryProjectile.name.startsWith("Autocannon")) {
                projectileMass = inventoryProjectile.massKg;
                projectileName = inventoryProjectile.name;
            }
            Object blockInfo = cannonBlockInfo(be);
            Object state = blockInfo == null ? be.getBlockState() : invokeNoArg(blockInfo, "state");
            Object blockObject = state == null ? null : invokeNoArg(state, "getBlock");
            String blockId = blockId(blockObject);
            if (blockId == null) {
                continue;
            }

            ProjectileMass projectile = projectileMass(blockId);
            if (projectile != null) {
                projectileMass = projectile.massKg;
                projectileName = projectile.name;
                continue;
            }

            double powder = powderMassKg(blockId, blockObject, blockInfo);
            if (powder > 0.0) {
                powderMass += powder;
            }
        }
        if (projectileName != null && projectileName.startsWith("Autocannon") && powderMass <= 0.0) {
            powderMass = AUTOCANNON_CARTRIDGE_MASS_KG;
        }
        if ((projectileMass <= 0.0 || projectileName == null) && mountedCannon.getClass().getName().toLowerCase().contains("autocannon")) {
            ProjectileMass attachedProjectile = findProjectileInObject(mountedCannon, new IdentityHashMap<>(), 0);
            if (attachedProjectile != null && attachedProjectile.name.startsWith("Autocannon")) {
                projectileMass = attachedProjectile.massKg;
                projectileName = attachedProjectile.name + " from attached ammo";
                powderMass = AUTOCANNON_CARTRIDGE_MASS_KG;
            }
        }
        if (projectileMass <= 0.0 || powderMass <= 0.0 || projectileName == null) {
            RobinsLoad autocannonLoad = autocannonAmmoBoxLoad(level, markerPos);
            return autocannonLoad != null ? autocannonLoad : null;
        }
        return new RobinsLoad(projectileMass, powderMass, powderMass / FULL_BIG_CARTRIDGE_MASS_KG, projectileName);
    }

    @Nullable
    private static RobinsLoad autocannonAmmoBoxLoad(ServerLevel level, BlockPos markerPos) {
        for (BlockPos pos : BlockPos.betweenClosed(
                markerPos.offset(-AMMO_BOX_SEARCH_RADIUS, -AMMO_BOX_SEARCH_RADIUS, -AMMO_BOX_SEARCH_RADIUS),
                markerPos.offset(AMMO_BOX_SEARCH_RADIUS, AMMO_BOX_SEARCH_RADIUS, AMMO_BOX_SEARCH_RADIUS))) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be == null) {
                continue;
            }
            ProjectileMass projectile = findProjectileInObject(be, new IdentityHashMap<>(), 0);
            if (projectile != null && projectile.name.startsWith("Autocannon")) {
                return new RobinsLoad(
                        projectile.massKg,
                        AUTOCANNON_CARTRIDGE_MASS_KG,
                        AUTOCANNON_CARTRIDGE_MASS_KG / FULL_BIG_CARTRIDGE_MASS_KG,
                        projectile.name + " from ammo box");
            }
        }
        return null;
    }

    @Nullable
    private static ProjectileMass findProjectileInObject(@Nullable Object object, IdentityHashMap<Object, Boolean> seen,
                                                         int depth) {
        if (object == null || depth > REFLECTIVE_SCAN_DEPTH || seen.containsKey(object)) {
            return null;
        }
        seen.put(object, Boolean.TRUE);

        if (object instanceof ItemStack stack) {
            return projectileMass(stack);
        }
        if (object instanceof Container container) {
            for (int slot = 0; slot < container.getContainerSize(); slot++) {
                ProjectileMass projectile = findProjectileInObject(container.getItem(slot), seen, depth + 1);
                if (projectile != null) {
                    return projectile;
                }
            }
            return null;
        }
        if (object instanceof Iterable<?> iterable) {
            for (Object entry : iterable) {
                ProjectileMass projectile = findProjectileInObject(entry, seen, depth + 1);
                if (projectile != null) {
                    return projectile;
                }
            }
            return null;
        }
        if (object instanceof Map<?, ?> map) {
            for (Object entry : map.values()) {
                ProjectileMass projectile = findProjectileInObject(entry, seen, depth + 1);
                if (projectile != null) {
                    return projectile;
                }
            }
            return null;
        }
        if (object instanceof Object[] array) {
            for (Object entry : array) {
                ProjectileMass projectile = findProjectileInObject(entry, seen, depth + 1);
                if (projectile != null) {
                    return projectile;
                }
            }
            return null;
        }
        if (!shouldReflectInto(object)) {
            return null;
        }

        boolean broad = isAmmoLikeObject(object);
        for (Method method : object.getClass().getMethods()) {
            if (method.getParameterCount() != 0 || method.getReturnType() == Void.TYPE) {
                continue;
            }
            String name = method.getName().toLowerCase();
            if (!broad && !name.contains("item") && !name.contains("stack") && !name.contains("inventory")
                    && !name.contains("container") && !name.contains("ammo")) {
                continue;
            }
            try {
                method.setAccessible(true);
                ProjectileMass projectile = findProjectileInObject(method.invoke(object), seen, depth + 1);
                if (projectile != null) {
                    return projectile;
                }
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException ignored) {
            }
        }

        for (Field field : allFields(object.getClass())) {
            String name = field.getName().toLowerCase();
            if (!broad && !name.contains("item") && !name.contains("stack") && !name.contains("inventory")
                    && !name.contains("container") && !name.contains("ammo")) {
                continue;
            }
            try {
                field.setAccessible(true);
                ProjectileMass projectile = findProjectileInObject(field.get(object), seen, depth + 1);
                if (projectile != null) {
                    return projectile;
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return null;
    }

    private static boolean shouldReflectInto(Object object) {
        String className = object.getClass().getName();
        return !className.startsWith("java.")
                && !className.startsWith("javax.")
                && !className.startsWith("jdk.")
                && !className.startsWith("sun.");
    }

    private static boolean isAmmoLikeObject(Object object) {
        String name = object.getClass().getName().toLowerCase();
        return name.contains("ammo") || name.contains("munition") || name.contains("container")
                || name.contains("inventory") || name.contains("magazine") || name.contains("autocannon");
    }

    private static List<Field> allFields(Class<?> type) {
        java.util.ArrayList<Field> fields = new java.util.ArrayList<>();
        while (type != null) {
            fields.addAll(List.of(type.getDeclaredFields()));
            type = type.getSuperclass();
        }
        return fields;
    }

    private static String itemId(ItemStack stack) {
        if (stack.isEmpty()) {
            return "";
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    @Nullable
    private static ProjectileMass projectileMass(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        ProjectileMass componentProjectile = projectileMass(stack.getComponents().toString());
        if (componentProjectile != null) {
            return componentProjectile;
        }
        ProjectileMass itemProjectile = projectileMass(itemId(stack));
        if (itemProjectile != null) {
            return itemProjectile;
        }
        String path = itemId(stack).substring(itemId(stack).indexOf(':') + 1);
        if (path.contains("autocannon_cartridge")) {
            return new ProjectileMass("Autocannon Shell (AP, cartridge fallback)", 33.9);
        }
        return null;
    }

    @Nullable
    private static Object cannonBlockInfo(BlockEntity be) {
        Object behavior = invokeNoArg(be, "cannonBehavior");
        return behavior == null ? null : invokeNoArg(behavior, "block");
    }

    @Nullable
    private static String blockId(@Nullable Object blockObject) {
        if (!(blockObject instanceof Block block)) {
            return null;
        }
        return BuiltInRegistries.BLOCK.getKey(block).toString();
    }

    @Nullable
    private static ProjectileMass projectileMass(String blockId) {
        String path = blockId.substring(blockId.indexOf(':') + 1).toLowerCase();
        if (path.contains("solid_shot")) return new ProjectileMass("Solid Shot", 3519.5);
        if (path.contains("ap_shot")) return new ProjectileMass("AP Shot", 3455.5);
        if (path.contains("shrapnel_shell")) return new ProjectileMass("Shrapnel Shell", 3410.6);
        if (path.contains("ap_shell")) return new ProjectileMass("AP Shell", 3159.9);
        if (path.contains("he_shell") || path.contains("high_explosive_shell")) return new ProjectileMass("HE Shell", 2922.4);
        if (path.contains("fluid_shell")) return new ProjectileMass("Fluid Shell", 2400.0);
        if (path.contains("drop_mortar_shell")) return new ProjectileMass("Drop Mortar Shell", 2255.5);
        if (path.contains("mortar_stone")) return new ProjectileMass("Mortar Stone", 1162.3);
        if (path.contains("smoke_shell")) return new ProjectileMass("Smoke Shell", 1037.0);
        if (path.contains("grapeshot")) return new ProjectileMass("Grapeshot Shell", 731.1);
        if (path.contains("machine_gun_bullet")) return new ProjectileMass("Machine Gun Bullet", 0.012);
        if ((path.contains("flak") || path.contains("ha_hef")) && (path.contains("autocannon") || path.contains("machine_gun") || path.contains("cbc_at"))) {
            return new ProjectileMass("Autocannon Shell (Flak)", 32.1);
        }
        if (path.contains("autocannon_cartridge")) {
            return new ProjectileMass("Autocannon Shell (AP, cartridge fallback)", 33.9);
        }
        if (path.contains("autocannon") && (path.contains("ap") || path.contains("armor_piercing")
                || path.contains("shell") || path.contains("round"))
                || path.contains("machine_gun_round") || path.contains("machine_gun_ammo")
                || path.contains("ha_ap")) {
            return new ProjectileMass("Autocannon Shell (AP)", 33.9);
        }
        return null;
    }

    private static double powderMassKg(String blockId, @Nullable Object blockObject, @Nullable Object blockInfo) {
        double chargePower = number(invoke(blockObject, "getChargePower", blockInfo), Double.NaN);
        if (Double.isFinite(chargePower) && chargePower > 0.0) {
            return chargePower * 63.0151;
        }

        String path = blockId.substring(blockId.indexOf(':') + 1);
        if (path.contains("autocannon_cartridge")) return 11.8153;
        if (path.contains("machine_gun_cartridge")) return 0.0035;
        if (path.contains("big_cartridge")) return FULL_BIG_CARTRIDGE_MASS_KG;
        if (path.contains("powder_charge")) return 63.0151;
        return 0.0;
    }

    private static double robinsVelocityBlocksPerTick(RobinsLoad load, int barrelLength) {
        double powderLength = load.powderLengthMeters;
        double barrelLengthMeters = barrelLength;
        if (powderLength <= 0.0 || barrelLengthMeters <= powderLength) {
            return 0.0;
        }
        double reducedMass = load.projectileMassKg + load.powderMassKg / 3.0;
        double energyTerm = load.powderMassKg / reducedMass * Math.log(barrelLengthMeters / powderLength);
        return energyTerm <= 0.0 ? 0.0
                : ROBINS_COEFFICIENT * Math.sqrt(energyTerm) * ROBINS_METERS_PER_SECOND_TO_BLOCKS_PER_TICK;
    }

    public static List<Component> debugAmmoScan(Level level, @Nullable BlockPos markerPos) {
        return debugAmmoScan(level, markerPos, null);
    }

    public static List<Component> debugAmmoScan(Level level, @Nullable BlockPos markerPos, @Nullable Vec3 origin) {
        List<Component> lines = new ArrayList<>();
        if (!(level instanceof ServerLevel serverLevel) || markerPos == null) {
            return lines;
        }
        if (origin != null) {
            Object mountedCannon = findMountedCannon(serverLevel, markerPos, origin);
            if (mountedCannon != null) {
                List<String> ids = new ArrayList<>();
                collectItemIds(mountedCannon, new IdentityHashMap<>(), 0, ids);
                if (!ids.isEmpty()) {
                    lines.add(Component.literal("Mounted ammo scan " + mountedCannon.getClass().getSimpleName()
                            + ": " + String.join(", ", ids)));
                } else {
                    lines.add(Component.literal("Mounted ammo scan " + mountedCannon.getClass().getSimpleName()
                            + ": no item stacks found; ammo fields " + String.join(", ", ammoFieldNames(mountedCannon))));
                }
            }
        }
        for (BlockPos pos : BlockPos.betweenClosed(
                markerPos.offset(-AMMO_BOX_SEARCH_RADIUS, -AMMO_BOX_SEARCH_RADIUS, -AMMO_BOX_SEARCH_RADIUS),
                markerPos.offset(AMMO_BOX_SEARCH_RADIUS, AMMO_BOX_SEARCH_RADIUS, AMMO_BOX_SEARCH_RADIUS))) {
            BlockEntity be = serverLevel.getBlockEntity(pos);
            if (be == null) {
                continue;
            }
            List<String> ids = new ArrayList<>();
            collectItemIds(be, new IdentityHashMap<>(), 0, ids);
            if (!ids.isEmpty()) {
                lines.add(Component.literal("Ammo scan " + pos.getX() + ", " + pos.getY() + ", " + pos.getZ()
                        + " " + be.getClass().getSimpleName() + ": " + String.join(", ", ids)));
                if (lines.size() >= 6) {
                    break;
                }
            }
        }
        return lines;
    }

    private static void collectItemIds(@Nullable Object object, IdentityHashMap<Object, Boolean> seen, int depth,
                                       List<String> ids) {
        if (object == null || depth > REFLECTIVE_SCAN_DEPTH || seen.containsKey(object) || ids.size() >= 12) {
            return;
        }
        seen.put(object, Boolean.TRUE);

        if (object instanceof ItemStack stack) {
            if (!stack.isEmpty()) {
                String details = itemId(stack) + " x" + stack.getCount() + " (" + stack.getHoverName().getString() + ")";
                String components = stack.getComponents().toString();
                if ((details.contains("autocannon") || components.contains("projectile"))
                        && !components.equals("{}")) {
                    details += " components=" + abbreviate(components, 180);
                }
                ids.add(details);
            }
            return;
        }
        if (object instanceof Container container) {
            for (int slot = 0; slot < container.getContainerSize(); slot++) {
                collectItemIds(container.getItem(slot), seen, depth + 1, ids);
            }
            return;
        }
        if (object instanceof Iterable<?> iterable) {
            for (Object entry : iterable) {
                collectItemIds(entry, seen, depth + 1, ids);
            }
            return;
        }
        if (object instanceof Map<?, ?> map) {
            for (Object entry : map.values()) {
                collectItemIds(entry, seen, depth + 1, ids);
            }
            return;
        }
        if (object instanceof Object[] array) {
            for (Object entry : array) {
                collectItemIds(entry, seen, depth + 1, ids);
            }
            return;
        }
        if (!shouldReflectInto(object)) {
            return;
        }

        boolean broad = isAmmoLikeObject(object);
        for (Method method : object.getClass().getMethods()) {
            if (method.getParameterCount() != 0 || method.getReturnType() == Void.TYPE) {
                continue;
            }
            String name = method.getName().toLowerCase();
            if (!broad && !name.contains("item") && !name.contains("stack") && !name.contains("inventory")
                    && !name.contains("container") && !name.contains("ammo")) {
                continue;
            }
            try {
                method.setAccessible(true);
                collectItemIds(method.invoke(object), seen, depth + 1, ids);
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException ignored) {
            }
        }

        for (Field field : allFields(object.getClass())) {
            String name = field.getName().toLowerCase();
            if (!broad && !name.contains("item") && !name.contains("stack") && !name.contains("inventory")
                    && !name.contains("container") && !name.contains("ammo")) {
                continue;
            }
            try {
                field.setAccessible(true);
                collectItemIds(field.get(object), seen, depth + 1, ids);
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
    }

    private static List<String> ammoFieldNames(Object object) {
        List<String> names = new ArrayList<>();
        for (Field field : allFields(object.getClass())) {
            String name = field.getName().toLowerCase();
            if (name.contains("item") || name.contains("stack") || name.contains("inventory")
                    || name.contains("container") || name.contains("ammo") || name.contains("magazine")) {
                names.add(field.getName());
                if (names.size() >= 8) {
                    break;
                }
            }
        }
        if (names.isEmpty()) {
            names.add("none");
        }
        return names;
    }

    private static String abbreviate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - 3) + "...";
    }

    @Nullable
    private static Object mountedCannonFromBlockEntity(@Nullable BlockEntity be) {
        if (be == null) {
            return null;
        }
        Object pitchEntity = invokeNoArg(be, "getContraption");
        Object mounted = mountedCannonFromPitchEntity(pitchEntity);
        if (mounted != null) {
            return mounted;
        }
        Object fieldEntity = fieldValue(be, "mountedContraption");
        return mountedCannonFromPitchEntity(fieldEntity);
    }

    @Nullable
    private static Object mountedCannonFromPitchEntity(@Nullable Object pitchEntity) {
        if (pitchEntity == null) {
            return null;
        }
        if (isMountedCannonContraption(pitchEntity)) {
            return pitchEntity;
        }
        Object contraption = invokeNoArg(pitchEntity, "getContraption");
        return isMountedCannonContraption(contraption) ? contraption : null;
    }

    private static boolean isMountedCannonContraption(@Nullable Object object) {
        if (object == null) {
            return false;
        }
        Class<?> type = object.getClass();
        while (type != null) {
            if ("rbasamoyai.createbigcannons.cannon_control.contraption.AbstractMountedCannonContraption"
                    .equals(type.getName())) {
                return true;
            }
            type = type.getSuperclass();
        }
        return false;
    }

    @Nullable
    private static Object invokeStatic(Class<?> owner, String name, Object... args) {
        for (Method method : owner.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(null, args);
            } catch (IllegalAccessException | IllegalArgumentException | InvocationTargetException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static Object invokeNoArg(Object target, String name) {
        try {
            Method method = target.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return null;
        }
    }

    @Nullable
    private static Object invoke(@Nullable Object target, String name, @Nullable Object... args) {
        if (target == null) {
            return null;
        }
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(target, args);
            } catch (IllegalAccessException | IllegalArgumentException | InvocationTargetException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static Object fieldValue(Object target, String name) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (IllegalAccessException ignored) {
                return null;
            }
        }
        return null;
    }

    private static double number(@Nullable Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static boolean bool(@Nullable Object value, boolean fallback) {
        return value instanceof Boolean bool ? bool : fallback;
    }

    private record RobinsLoad(double projectileMassKg, double powderMassKg, double powderLengthMeters,
                              String projectileName) {
    }

    private record ProjectileMass(String name, double massKg) {
    }
}

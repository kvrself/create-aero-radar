package com.lowtierchud.aeroradar.link;

import com.lowtierchud.aeroradar.CreateAeroRadar;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Addon-side radar pairing. A spinning radar remains the network/target-selection owner; a plane radar can be paired
 * to it as a lock radar on the turret sub-level. Targeting then reads the selected target from the spinning radar's
 * network and resolves tracks from both radars.
 */
public class RadarNetworkLinks extends SavedData {

    private static final String DATA_NAME = CreateAeroRadar.MODID + "_radar_links";
    private static final SavedData.Factory<RadarNetworkLinks> FACTORY =
            new SavedData.Factory<>(RadarNetworkLinks::new, RadarNetworkLinks::load);

    private final List<Link> links = new ArrayList<>();

    public static RadarNetworkLinks get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    private static RadarNetworkLinks load(CompoundTag tag, HolderLookup.Provider registries) {
        RadarNetworkLinks data = new RadarNetworkLinks();
        ListTag list = tag.getList("Links", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag linkTag = list.getCompound(i);
            ResourceLocation dim = ResourceLocation.tryParse(linkTag.getString("Dim"));
            if (dim == null || !linkTag.contains("Spinning", Tag.TAG_LONG) || !linkTag.contains("Plane", Tag.TAG_LONG)) {
                continue;
            }
            data.links.add(new Link(dim, BlockPos.of(linkTag.getLong("Spinning")), BlockPos.of(linkTag.getLong("Plane"))));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Link link : links) {
            CompoundTag linkTag = new CompoundTag();
            linkTag.putString("Dim", link.dimension().toString());
            linkTag.putLong("Spinning", link.spinningRadar().asLong());
            linkTag.putLong("Plane", link.planeRadar().asLong());
            list.add(linkTag);
        }
        tag.put("Links", list);
        return tag;
    }

    public void link(ResourceKey<Level> dimension, BlockPos spinningRadar, BlockPos planeRadar) {
        ResourceLocation dim = dimension.location();
        BlockPos spinning = spinningRadar.immutable();
        BlockPos plane = planeRadar.immutable();
        links.removeIf(link -> link.dimension().equals(dim)
                && (link.spinningRadar().equals(spinning) || link.planeRadar().equals(plane)
                || link.spinningRadar().equals(plane) || link.planeRadar().equals(spinning)));
        links.add(new Link(dim, spinning, plane));
        setDirty();
    }

    @Nullable
    public BlockPos primaryRadar(ResourceKey<Level> dimension, BlockPos radarPos) {
        ResourceLocation dim = dimension.location();
        for (Link link : links) {
            if (!link.dimension().equals(dim)) {
                continue;
            }
            if (link.spinningRadar().equals(radarPos) || link.planeRadar().equals(radarPos)) {
                return link.spinningRadar();
            }
        }
        return null;
    }

    public List<BlockPos> linkedRadars(ResourceKey<Level> dimension, BlockPos radarPos) {
        ResourceLocation dim = dimension.location();
        Set<BlockPos> result = new LinkedHashSet<>();
        result.add(radarPos);
        for (Link link : links) {
            if (!link.dimension().equals(dim)) {
                continue;
            }
            if (link.spinningRadar().equals(radarPos) || link.planeRadar().equals(radarPos)) {
                result.add(link.spinningRadar());
                result.add(link.planeRadar());
                break;
            }
        }
        return List.copyOf(result);
    }

    public String debugStatus(ResourceKey<Level> dimension, BlockPos radarPos) {
        List<BlockPos> radars = linkedRadars(dimension, radarPos);
        return radars.size() == 1 ? "no addon radar pair" : "addon radar pair=" + radars;
    }

    private record Link(ResourceLocation dimension, BlockPos spinningRadar, BlockPos planeRadar) {
    }
}

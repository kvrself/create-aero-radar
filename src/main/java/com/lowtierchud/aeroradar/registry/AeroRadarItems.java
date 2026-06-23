package com.lowtierchud.aeroradar.registry;

import com.lowtierchud.aeroradar.item.BallisticsDebugStickItem;
import com.lowtierchud.aeroradar.item.RadarLinkItem;
import com.lowtierchud.aeroradar.item.WhiteMonsterItem;
import com.tterrag.registrate.util.entry.ItemEntry;

import static com.lowtierchud.aeroradar.CreateAeroRadar.REGISTRATE;

public class AeroRadarItems {

    public static final ItemEntry<RadarLinkItem> RADAR_LINK =
            REGISTRATE.item("radar_link", RadarLinkItem::new).register();

    public static final ItemEntry<BallisticsDebugStickItem> BALLISTICS_DEBUG_STICK =
            REGISTRATE.item("ballistics_debug_stick", BallisticsDebugStickItem::new)
                    .properties(properties -> properties.stacksTo(1))
                    .register();

    public static final ItemEntry<WhiteMonsterItem> WHITE_MONSTER =
            REGISTRATE.item("white_monster", WhiteMonsterItem::new)
                    .properties(properties -> properties.stacksTo(1))
                    .register();

    /** Calling this forces class-init so the Registrate entry above is created. */
    public static void register() {}
}

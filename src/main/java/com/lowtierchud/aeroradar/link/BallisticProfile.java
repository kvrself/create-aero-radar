package com.lowtierchud.aeroradar.link;

public record BallisticProfile(
        double speed,
        double gravity,
        double drag,
        boolean quadraticDrag,
        int maxFlightTicks,
        int barrelLength,
        String source
) {
}

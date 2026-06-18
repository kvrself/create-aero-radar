# Create Aero Radar (addon)

A **separate addon** for [Create: Radars](https://modrinth.com/mod/create-radars) that aims
[Simulated](https://maven.ryanhcode.dev) **swivel bearings** at targets that are locked by radar

## Blocks

A turret uses two stacked swivel bearings (one for yaw, one for pitch — two sub-levels), so there are two controllers:

- **Mechanical Yaw Controller** — drives the yaw bearing (world bearing on the XZ plane)
- **Mechanical Pitch Controller** — drives the pitch bearing (world elevation, yaw-invariant)

Each is placed alongside its bearing (shaft meshes with the bearing's cogwheel), linked to a Create Radar

## How it works

Each server tick a controller: reads the linked radar's target (`RadarTargeting`), computes the desired bearing
angle, reads the bearing's `getTargetAngleDegrees()`, and sets its generated
RPM via a closed-loop controller so the bearing integrates that rotation toward the target.

**Player-powered:** the swivel bearing has no angle setter — it integrates kinetic input into its angle — so in
Create's model the controller must be the *source* of the bearing's rotation. It only does so while the player feeds
real rotation into it, and aiming speed scales with that input (`availablePowerRpm()`): no power, no aiming.

## Building

`./gradlew build`. The official Create: Radars jar is pulled from Modrinth
(`maven.modrinth:create-radars:<create_radar_version>` in `build.gradle`) as `compileOnly` — enough to compile.
To test, drop the built addon jar into a modpack that already has Create: Radars + Simulated + their deps.

## Status

v1 scaffold: two controller blocks + aiming/control math + radar-read seam. The `// VERIFY` markers flag the few
external-API touchpoints (Create stress transform, Registrate DSL, Create Radars track accessors) to confirm once the
jars are on the classpath.
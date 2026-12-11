# Z2L's leakfix

**English** | [简体中文](README.zh-CN.md)

A small client-side NeoForge mod that clears known stale static caches when you change dimension,
leave a world or switch saves. It was written for a specific Minecraft 1.21.1 modpack where
switching between saves slowly accumulated old `ClientLevel` / `LocalPlayer` / `IntegratedServer`
instances until the game ran out of memory.

The mod does not change gameplay. Its cleanups are reflection-based, guarded by `try/catch`,
and log failures as `z2l-leakfix` WARN entries (`FAIL ...`) instead of crashing.

## Requirements

- Minecraft 1.21.1
- NeoForge 21.1.x
- Java 21 or newer
- Client side only (singleplayer / integrated server)

## What it fixes

Client-side caches:

- **Presence Footsteps** – pending delayed sounds for unloaded levels
- **Flywheel / Create** – `LevelAttached` caches keyed by `VirtualRenderWorld`
- **Sophisticated Core** – static `lastRequestedMenu`
- **Quark** – `ToretoiseModel.entity` cached on the singleton renderer
- **Xaero's Minimap / World Map** – `lastRenderEntity` and `MinimapWriter.prevWorld`
- **YesSteveModel** – static player-model cache and the 10 preview models of the model screen
- **Touhou Little Maid** – `currentAnimatable` cached on the singleton renderer
- **Immersive Melodies** – static `MelodyProgressManager.progress` map

Integrated-server caches (singleplayer save switching):

- **Tom's Simple Storage** – `WorldStates.cableNetworks` / `trackers`
- **Create: New Age** – `NetworkTicker.networks`
- **Create** – `BrassTunnelBlockEntity.distributed` / `full`

Server-side maps are cleaned on the server thread when a server is running, and only entries
belonging to an old server are removed. Entries of the current save (including all its
dimensions) are never touched.

## Dimension switching

Changing dimension (Overworld, Nether, End or a modded dimension) replaces `Minecraft.level`
while the same integrated server keeps running. The mod treats that as a level change and clears
the client-side caches that still point at the previous `ClientLevel` (Flywheel virtual worlds,
Xaero's `prevWorld` / `lastRenderEntity`, YesSteveModel preview models, the maid renderer cache,
Immersive Melodies progress and Presence Footsteps pending sounds), so the previous dimension and
its players can be garbage-collected.

Server-side caches are only pruned for old servers; the current save's other dimensions are
never touched, so cross-dimension contraptions and teleport logic keep working.

## How it works

A daemon thread watches `Minecraft.level`. When it changes — a dimension change, returning to the
title screen or loading another save — the mod waits 1.5 s and runs a cleanup pass on the client
thread; the pass is repeated at 5 s, 10 s and 20 s so late-created objects are also covered. The
optional server-side pass is dispatched through `MinecraftServer.execute`.

## Notes

- Field names are bound to the mod versions this was developed against. After a mod update,
  a cleanup may stop working; the log will contain a `z2l-leakfix` WARN entry (`FAIL ...`) and
  nothing else happens.
- The mod is client-side and does not affect dedicated servers.
- Create contraptions / Create Aeronautics cross-dimension trains and Xaero map teleport are
  intentionally left alone.

## Building

The Gradle wrapper and the two compile-only NeoForge API jars in `libs/` are included, so the
build works offline:

```
./gradlew build
```

The jar is written to `build/libs/z2l-leakfix-1.1.0.jar`.

Building requires JDK 21 or newer; the compiler targets Java 21 bytecode (`--release 21`).

## License

MIT. See [LICENSE](LICENSE).

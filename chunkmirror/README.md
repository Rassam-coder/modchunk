# Chunk Mirror (Fabric, Minecraft Java 26.2)

Mirrors every **player-caused** block placement and break to the **same chunk-local
coordinates** in **every loaded chunk**, across **every dimension** (Overworld, Nether,
End, and modded dimensions). Place a block at local `(5, 64, 5)` of your chunk and the
same block state appears at local `(5, 64, 5)` of every other chunk everywhere.

- **Loader:** Fabric Loader + Fabric API
- **Game version:** Minecraft Java Edition 26.2 (unobfuscated, official Mojang names)
- **Java:** 25+ (required by Minecraft 26.x)

---

## Building

```bash
# One-time: provision the wrapper JAR (any locally installed Gradle 8.5+ works).
# gradle/wrapper/gradle-wrapper.properties pins the actual version (9.1).
gradle wrapper

# Build the mod
./gradlew build        # Windows: gradlew build

# Run the coordinate-math unit tests
./gradlew test
```

The finished JAR lands in `build/libs/chunkmirror-1.0.0.jar`
(ignore the `-sources` JAR).

> **Note on the wrapper:** this archive ships `gradle-wrapper.properties` but not the
> binary `gradle-wrapper.jar`; running `gradle wrapper` once regenerates it. If you
> import the project into IntelliJ IDEA with the Minecraft Development plugin, IntelliJ
> handles this for you.

### Version pinning

`gradle.properties` pins four toolchain versions. If Gradle fails to resolve any of
them (versions move fast), get the current recommended set from
<https://fabricmc.net/develop> with **26.2** selected and update:

| Property            | What it is                          |
|---------------------|-------------------------------------|
| `minecraft_version` | 26.2                                |
| `loader_version`    | Fabric Loader                       |
| `loom_version`      | Fabric Loom (Gradle plugin, 1.17.x) |
| `fabric_version`    | Fabric API build for 26.2           |

Because 26.x is unobfuscated there is **no mappings entry** and the Loom plugin ID is
`net.fabricmc.fabric-loom` (the legacy `fabric-loom` ID is for obfuscated <= 1.21.11).
If your Loom setup still demands a mappings block for some reason, add
`mappings loom.officialMojangMappings()` to `dependencies` -- but on a current 26.2
toolchain you should not need it.

## Installing

1. Install the Fabric Loader profile for 26.2 (<https://fabricmc.net/use/installer/>).
2. Drop **Fabric API** for 26.2 into your `mods/` folder (<https://modrinth.com/mod/fabric-api>).
3. Drop `build/libs/chunkmirror-1.0.0.jar` into the same `mods/` folder.
4. Works in singleplayer (integrated server) and on dedicated servers. Clients joining
   a dedicated server do **not** need the mod -- all logic is server-side and block
   changes reach vanilla clients as normal block updates.

## How it works

```
src/main/java/com/primmato/chunkmirror/
├── ChunkMirrorMod.java          # entrypoint: wires Fabric events to the engine
├── MirrorEngine.java            # layout map + write queue + batched tick application
├── MirrorMath.java              # pure coordinate math (unit-tested, no MC imports)
└── mixin/BlockItemPlaceMixin.java  # detects successful player placements
src/test/java/.../MirrorMathTest.java # JUnit 5 tests incl. the spec's worked example
```

1. **Detection.** Placements are caught by a mixin at the tail of
   `BlockItem#place` (success only, real `ServerPlayer` only). Breaks are caught via
   Fabric's `PlayerBlockBreakEvents.AFTER`, which only ever fires for player breaks.
   World generation, explosions, pistons, and other mods' `setBlock` calls pass through
   neither hook, so they never trigger mirroring.
2. **Canonical layout.** Each player action stores `local(x, y, z) -> BlockState` in one
   map (breaks store air = "reset"). This map is the single source of truth.
3. **Fan-out + stamping.** The action queues one write per currently loaded chunk in
   every dimension. Chunks that load *later* are stamped from the layout on
   `CHUNK_LOAD` -- that is the "queue for unloaded chunks" mechanism; nothing is ever
   force-loaded.
4. **Batched application.** A FIFO queue drains at most 4096 writes at the end of each
   server tick (`END_SERVER_TICK`), entirely on the main thread -- no async world
   access, no `ConcurrentModificationException`, no off-thread crashes. Writes use
   update flag `2` (`Block.UPDATE_CLIENTS`): clients get the change, but neighbor
   updates are suppressed so thousands of mirrored writes cannot cascade physics,
   fluids, or redstone.

### Loop prevention (three layers)

1. Mirrored writes call `ServerLevel#setBlock` directly, which cannot re-enter either
   player hook.
2. An `applyingMirror` flag is set during application; both hooks bail while it is up.
3. Writes whose target state is already present are skipped (idempotence), so any
   hypothetical cycle terminates immediately.

### Edge cases handled

- **Negative coordinates:** chunk-local math uses `& 15` / `floorMod` semantics
  (world `x = -1` -> local 15 of chunk -1). Verified by unit tests.
- **Different build heights:** Y is mirrored absolutely; positions outside a
  dimension's height range (Nether 0..255 vs Overworld -64..319) are skipped for that
  dimension only.
- **Chunk unload races:** a queued write whose chunk unloaded is dropped; the chunk is
  re-stamped from the layout when it next loads, so state converges.
- **Dimension unload:** queued writes hold a dimension *key*, not a level reference;
  vanished dimensions resolve to `null` and the write is dropped safely.
- **Block entities / NBT:** only the block **state** is mirrored, never block-entity
  NBT. Mirroring chest contents would be an item-duplication machine; mirrored
  containers are empty by design.
- **Latest-action-wins:** FIFO ordering guarantees the newest player action is applied
  last for any contested position.

### Known limitations (by design, documented honestly)

- The layout lives in memory: it applies to chunks loaded **during the current server
  session** and resets on restart. (Blocks already mirrored into the world of course
  persist in the save.) Persisting the layout via `SavedData` is a straightforward
  extension if you want restart-proof stamping of never-yet-loaded chunks.
- Multi-part blocks (doors, beds, tall plants) mirror only the clicked/base half --
  the placement hook reports one position. The mirrored halves may look incomplete.
- Mirroring **overwrites whatever occupies the target position**, bedrock included.
  That is what "every chunk mirrors the same internal layout" means; scope it to a
  build-height band in `MirrorEngine` if you want gentler behavior.
- A break resets the position to **air** everywhere -- including spots where natural
  terrain used to be. "Reset" per the spec means "make it match the layout", not
  "restore original terrain".

## License

MIT (c) 2026 primmato

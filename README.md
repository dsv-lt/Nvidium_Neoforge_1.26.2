# Nvidium (NeoForge Port for Minecraft 26.2)

NeoForge port of **Nvidium** `0.4.4-beta6-26.2` based on [`drouarb/nvidium` branch `26.2`](https://github.com/drouarb/nvidium/tree/26.2) (originally created by [MCRcortex](https://github.com/MCRcortex/nvidium)).

Nvidium is an alternate rendering backend for Sodium that leverages NVIDIA mesh shader and bindless OpenGL extensions to render large volumes of terrain geometry with high performance.

## Requirements

- **GPU:** NVIDIA Turing or newer (GTX 16xx, RTX 20xx/30xx/40xx/50xx) with drivers supporting:
  - `GL_NV_mesh_shader`
  - `GL_NV_uniform_buffer_unified_memory`
  - `GL_NV_vertex_buffer_unified_memory`
  - `GL_NV_representative_fragment_test`
  - `GL_ARB_sparse_buffer`
  - `GL_NV_bindless_multi_draw_indirect`
- **Minecraft:** `26.2` (CalVer; Mojang unobfuscated client)
- **NeoForge:** `26.2.0.0-beta` or newer (tested against `26.2.0.95`)
- **Sodium:** `0.9.1+mc26.2` – `0.9.4+mc26.2` (`[0.9.1,0.10)`)
- **Iris (optional):** `1.11.5+26.2-neoforge` or newer (Sodium `0.9.4` marks Iris `< 1.11.5` incompatible; Nvidium automatically disables itself while a shader pack is active)
- **Java:** Java 25 (`LTS`)

## Important Runtime Notes (Minecraft 26.2 / NeoForge)

1. **Graphics API:** Minecraft `26.2` ships both OpenGL and Vulkan Blaze3D backends. This port targets the OpenGL backend (`drouarb/nvidium@26.2`). If **Graphics API** is set to **Vulkan**, Nvidium safely disables itself via `Nvidium.isGlBackendActive()` and terrain falls back to Sodium's renderer without crashing.
2. **Blaze3D Validation Layer:** If `enableB3DValidationLayer = true` is set in `config/neoforge-client.toml` (development/debug setups), NeoForge may wrap the OpenGL device. Set `enableB3DValidationLayer = false` (production default) or pass `-Dneoforge.disableGlValidation=true`.
3. **Linux Driver Behavior:** On native Linux NVIDIA drivers, Nvidium keeps its upstream fallback buffer path (`SUPPORTS_PERSISTENT_SPARSE_ADDRESSABLE_BUFFER = false`), increasing VRAM usage.

## Build & Automated Verification

```bash
# Standard build and JUnit 5 verification (recommended on machines with > 4 GiB RAM)
./gradlew clean build

# Low-RAM build (skips Vineflower source decompilation via binary patching)
./gradlew clean build -Pneoforge.disableRecompilation=true --no-daemon
```

Release artifact:

```text
build/libs/nvidium-neoforge-0.4.4-beta6-26.2.jar
```

The Gradle test suite runs 16 JUnit 5 checks inspecting:

- Release JAR integrity, `META-INF/MANIFEST.MF`, `LICENSE.txt`, Java 25 bytecode version (`69`), `compatibilityLevel: JAVA_25`, zero `fabricmc` references in bytecode and text resources, zero leaked test dependencies, and zero JPMS split-package overlap with `sodium-neoforge-mod:0.9.4+mc26.2`.
- `META-INF/neoforge.mods.toml` parsing via NightConfig, exact version/commit expansion, dependency ordering and ranges aligned with Sodium `0.9.4`'s Iris incompatibility range, and strictly single `@ConfigEntryPointForge("nvidium")` registration matching Sodium's `ConfigLoaderForge`.
- AccessTransformer (`com.mojang.blaze3d.opengl.GlDevice` made `public`), 1-to-1 `nvidium.mixins.json` coverage across all 16 mixins, handler/return/argument signature validation against real Minecraft `26.2` and `sodium-neoforge-mod:0.9.4+mc26.2` bytecode, and `MixinOptionFlag.<clinit>` `$VALUES` ordering.
- `GlslPreprocessor` preprocessing and `#version` line-1 preservation across config permutations (including `DEBUG`) and cross-mod `#moj_import <sodium:include/fog.glsl>` resolution.
- `Nvidium.shouldEnable` truth table, `Nvidium.isGlDevice` guards (OpenGL, Vulkan, wrapper, throwing accessor, `null`, uninitialized `RenderSystem`), `IrisCheck` in an isolated classloader without Iris, and `NvidiumConfig` edge cases.

See [`PORTING_REPORT.md`](PORTING_REPORT.md) for the complete technical porting report and Windows GPU verification checklist.

## License & Attribution

Licensed under **LGPL-3.0-only** — see [`LICENSE.txt`](LICENSE.txt).

- Original author: **MCRcortex** ([MCRcortex/nvidium](https://github.com/MCRcortex/nvidium))
- Minecraft `26.2` / Sodium `0.9.x` maintenance: **drouarb** ([drouarb/nvidium](https://github.com/drouarb/nvidium))
- NeoForge `26.2` port: this repository

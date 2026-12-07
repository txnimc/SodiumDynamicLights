# Changelog

## 2.0.0

- Now for Minecraft 26.3, 26.1.2, 1.21.1 and 1.20.1 (Fabric and NeoForge, Forge on 1.20.1), rebuilt on the new mod template.
- The settings page is built with Sodium Options API 2.0 (mod id `sodium_options_api`): it shows up in official Sodium's settings on Minecraft 1.21.1 and up, and in Sodium 0.5 with Reese's Sodium Options or Embeddium on 1.20.1.
- No config library is needed any more (Forge Config API Port on Fabric is gone). The settings stay in `config/sodiumdynamiclights-client.toml`, in the same layout, so they carry over.
- Fabric API is no longer needed on Fabric.
- The mod id is now `sodium_dynamic_lights` (was `sodiumdynamiclights`): official Sodium marks the old id as incompatible. Mods and packs that refer to this one by id need the new one. The config file keeps its name.
- The dynamic lights line on the F3 screen is only there before Minecraft 26.1.

## 1.x

- port to 1.21.5

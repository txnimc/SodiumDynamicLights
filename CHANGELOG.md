# Changelog

## 2.0.0

- Now for Minecraft 26.3, 26.1.2, 1.21.1 and 1.20.1 (Fabric and NeoForge, Forge on 1.20.1), rebuilt on the new mod template.
- The settings page is built with Sodium Options API 2.0 (mod id `sodium_options_api`): it shows up in official Sodium's settings on Minecraft 1.21.1 and up, and in Sodium 0.5 with Reese's Sodium Options or Embeddium on 1.20.1.
- No config library is needed any more (Forge Config API Port on Fabric is gone). The settings stay in `config/sodiumdynamiclights-client.toml`, in the same layout, so they carry over.
- Fabric API is no longer needed on Fabric.
- The mod id is now `sodium_dynamic_lights` (was `sodiumdynamiclights`): official Sodium marks the old id as incompatible. Mods and packs that refer to this one by id need the new one. The config file keeps its name.
- The dynamic lights line on the F3 screen is only there before Minecraft 26.1.
- Starts next to LambDynamicLights and next to mods that bundle its API (Ars Nouveau and others): the jar no longer contains the `dev.lambdaurora.lambdynlights.api` package, which made NeoForge refuse to start. With LambDynamicLights itself installed, it does the lighting and this mod stays off.
- Item and entity lights written for LambDynamicLights 4 are read (`assets/<namespace>/dynamiclights/item` and `entity`, the `match` format), so mods and resource packs that only support LambDynamicLights light up here too. Limits: in `match` only `items` (items) and `type` (entities), and for entities only fixed, water sensitive and wet sensitive values; other files are skipped. Mods that use LambDynamicLights' Java interface instead of files still need LambDynamicLights.
- A file that names an item replaces the light it would get from its block: `"luminance": 0` switches an item's light off.
- For developers: this mod's own handlers moved to `toni.sodiumdynamiclights.api` (`DynamicLightHandlers`, `DynamicLightsInitializer` with the `sodiumdynamiclights` entrypoint on Fabric).
- Fixed: when the game crashed early for another reason, the crash report could name this mod instead.

## 1.x

- port to 1.21.5

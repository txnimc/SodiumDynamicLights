# Compile-time stubs for optional mods

Put minimal stand-ins for classes of mods you integrate with *optionally* here, under their real package path
(e.g. `dev/stubs/me/jellysquid/mods/sodium/client/SodiumClientMod.java`). The root `compatStubs` task compiles them
and every target gets them as `compileOnly`, so your code can reference those classes without the mod being a
build dependency. Nothing here is ever shipped.

Only reference stubbed classes from code that runs when the mod is present:
- a mixin with `@Pseudo` that targets the other mod's class by name, or
- code behind `Platform.get().isModLoaded("<modid>")`.

Prefer a real `compileOnly` dependency when the mod publishes an API artifact on a maven; stubs are for mods that don't.

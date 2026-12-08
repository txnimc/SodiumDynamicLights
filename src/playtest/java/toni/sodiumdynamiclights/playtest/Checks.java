package toni.sodiumdynamiclights.playtest;

import toni.sodiumdynamiclights.*;

import ol1v3.comparator.api.CheckSet;

/** Sodium Dynamic Lights's playtest checks (`java <name>` in dev/playtest scripts). Only part of dev runs, never of the release jar. */
public final class Checks implements CheckSet {
    @Override
    public void register() {
        LightChecks.register();
    }
}

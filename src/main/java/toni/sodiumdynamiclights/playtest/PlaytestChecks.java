package toni.sodiumdynamiclights.playtest;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Named checks written in Java, run from a playtest script with {@code java <name> [argument]}: for what a command
 * can't see (client state, your mod's internals, what was drawn). Register them at client init; they cost nothing
 * until a playtest runs them, on the client thread, inside the world. A check may also act (turn a feature off for a
 * comparison shot) and pass. No Minecraft classes here.
 */
public final class PlaytestChecks {
    public record Result(boolean pass, String detail) {
    }

    private static final Map<String, Function<String, Result>> CHECKS = new TreeMap<>();
    private static final Set<String> NO_ARGUMENT = new TreeSet<>();

    private PlaytestChecks() {
    }

    /** A check without an argument: {@code java <name>}. */
    public static void register(String name, Supplier<Result> check) {
        CHECKS.put(name, arg -> check.get());
        NO_ARGUMENT.add(name);
    }

    /** A check that takes the rest of the line: {@code java <name> <argument...>}. */
    public static void registerWithArgument(String name, Function<String, Result> check) {
        CHECKS.put(name, check);
        NO_ARGUMENT.remove(name);
    }

    public static Result result(boolean pass, String detail) {
        return new Result(pass, detail);
    }

    static Function<String, Result> get(String name) {
        return CHECKS.get(name);
    }

    /** The checks a script can run without an argument (the director's built-in script runs them all). */
    static Iterable<String> names() {
        return NO_ARGUMENT;
    }
}

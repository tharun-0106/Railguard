package io.railguard.experiments;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Entry point of the experiments jar ({@code scripts/experiments.cmd} / {@code .sh}).
 *
 * <p>Placeholder: it validates and echoes the command line but runs no experiments yet. The runner
 * (seeds x scenarios x policies, results and charts) replaces this body when it exists.
 */
public final class ExperimentsMain {

    static final String USAGE = """
            usage: experiments [--set train|holdout] [--policies all|<name,...>] [--seeds N] [--tune] [--help]
            """;

    /** Parsed command line. */
    record Options(String set, String policies, int seeds, boolean tune, boolean help) {}

    private ExperimentsMain() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** Runs with the given arguments and returns the process exit code. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        Options options;
        try {
            options = parse(List.of(args));
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            err.print(USAGE);
            return 2;
        }
        if (options.help()) {
            out.print(USAGE);
            return 0;
        }
        out.printf("set=%s policies=%s seeds=%d tune=%b%n",
                options.set(), options.policies(), options.seeds(), options.tune());
        out.println("No experiments are implemented yet; nothing was run.");
        return 0;
    }

    static Options parse(List<String> args) {
        String set = "holdout";
        String policies = "all";
        int seeds = 1;
        boolean tune = false;
        boolean help = false;
        List<String> rest = new ArrayList<>(args);
        while (!rest.isEmpty()) {
            String flag = rest.removeFirst();
            switch (flag) {
                case "--set" -> {
                    set = value(flag, rest);
                    if (!set.equals("train") && !set.equals("holdout")) {
                        throw new IllegalArgumentException("--set must be train or holdout, was " + set);
                    }
                }
                case "--policies" -> policies = value(flag, rest);
                case "--seeds" -> {
                    String raw = value(flag, rest);
                    try {
                        seeds = Integer.parseInt(raw);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("--seeds must be a positive integer, was " + raw);
                    }
                    if (seeds <= 0) {
                        throw new IllegalArgumentException("--seeds must be a positive integer, was " + raw);
                    }
                }
                case "--tune" -> tune = true;
                case "--help", "-h" -> help = true;
                default -> throw new IllegalArgumentException("unknown argument " + flag);
            }
        }
        if (tune && set.equals("holdout")) {
            throw new IllegalArgumentException("--tune is only allowed on --set train");
        }
        return new Options(set, policies, seeds, tune, help);
    }

    private static String value(String flag, List<String> rest) {
        if (rest.isEmpty() || rest.getFirst().startsWith("--")) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return rest.removeFirst();
    }
}

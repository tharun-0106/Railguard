package io.railguard.loadtest;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** What the load test ran on, for the report: CPU, cores, memory, OS and JDK of this machine. */
final class MachineSpecs {

    /** One "name: value" line of the report. */
    record Spec(String name, String value) {}

    private MachineSpecs() {}

    static List<Spec> collect() {
        List<Spec> specs = new ArrayList<>();
        specs.add(new Spec("CPU", cpuModel()));
        specs.add(new Spec("Logical cores", String.valueOf(Runtime.getRuntime().availableProcessors())));
        specs.add(new Spec("RAM", memory()));
        specs.add(new Spec("OS", System.getProperty("os.name") + " " + System.getProperty("os.version") + " ("
                + System.getProperty("os.arch") + ")"));
        specs.add(new Spec("JDK", System.getProperty("java.vm.vendor") + " " + System.getProperty("java.runtime.version")));
        return specs;
    }

    private static String memory() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return String.format(Locale.ROOT, "%.1f GiB", os.getTotalMemorySize() / (1024.0 * 1024 * 1024));
        }
        return "unknown";
    }

    private static String cpuModel() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("win")) {
                String out = run("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0", "/v",
                        "ProcessorNameString");
                for (String line : out.split("\\R")) {
                    int i = line.indexOf("REG_SZ");
                    if (i >= 0) {
                        return line.substring(i + "REG_SZ".length()).trim();
                    }
                }
            } else if (os.contains("mac")) {
                return run("sysctl", "-n", "machdep.cpu.brand_string").trim();
            } else {
                Path cpuinfo = Path.of("/proc/cpuinfo");
                if (Files.isReadable(cpuinfo)) {
                    for (String line : Files.readAllLines(cpuinfo, StandardCharsets.UTF_8)) {
                        if (line.startsWith("model name")) {
                            return line.substring(line.indexOf(':') + 1).trim();
                        }
                    }
                }
            }
        } catch (IOException e) {
            // fall through
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String id = System.getenv("PROCESSOR_IDENTIFIER");
        return id == null ? "unknown" : id;
    }

    private static String run(String... command) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroyForcibly();
        }
        return new String(out, StandardCharsets.UTF_8);
    }
}

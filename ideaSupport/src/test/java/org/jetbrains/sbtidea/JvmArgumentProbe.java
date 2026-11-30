package org.jetbrains.sbtidea;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/** Records values observed by the JVM, rather than interpreting serialized arguments in the test. */
public final class JvmArgumentProbe {
    public static void main(String[] args) throws Exception {
        recordObservations(args, ProcessHandle.current().info().arguments());
    }

    static void recordObservations(String[] args, Optional<String[]> processArguments) throws Exception {
        Properties observed = new Properties();
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("probe.")) {
                observed.setProperty(name, System.getProperty(name));
            }
        }
        List<String> input = ManagementFactory.getRuntimeMXBean().getInputArguments();
        observed.setProperty("jvm.count", Integer.toString(input.size()));
        for (int i = 0; i < input.size(); i++) {
            observed.setProperty("jvm." + i, input.get(i));
        }
        // Windows JDK 17 leaves this metadata unavailable; do not use orElseThrow() for it.
        processArguments.ifPresent(arguments -> {
            observed.setProperty("process.count", Integer.toString(arguments.length));
            for (int i = 0; i < arguments.length; i++) {
                observed.setProperty("process." + i, arguments[i]);
            }
        });
        observed.setProperty("args.count", Integer.toString(args.length - 1));
        for (int i = 1; i < args.length; i++) {
            observed.setProperty("args." + (i - 1), args[i]);
        }
        try (var output = Files.newOutputStream(Path.of(args[0]))) {
            observed.store(output, "Values observed by the JVM");
        }
    }
}

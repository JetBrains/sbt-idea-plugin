package org.jetbrains.sbtidea;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

/** Records values observed by the JVM, rather than interpreting serialized arguments in the test. */
public final class JvmArgumentProbe {
    public static void main(String[] args) throws Exception {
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
        observed.setProperty("args.count", Integer.toString(args.length - 1));
        for (int i = 1; i < args.length; i++) {
            observed.setProperty("args." + (i - 1), args[i]);
        }
        try (var output = Files.newOutputStream(Path.of(args[0]))) {
            observed.store(output, "Values observed by the JVM");
        }
    }
}

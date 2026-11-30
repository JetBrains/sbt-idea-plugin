import com.intellij.util.execution.ParametersListUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Parses XML-decoded VM parameters using IDEA's parser, then starts a fresh SDK JVM. */
public final class WelcomeProjectLaunchProbe {
    public static void main(String[] args) throws Exception {
        boolean parseOnly = args[0].equals("--parse-only");
        List<String> parsed = ParametersListUtil.parse(Files.readString(Path.of(args[1])));
        Properties observed = new Properties();
        observed.setProperty("argument.count", Integer.toString(parsed.size()));
        for (int i = 0; i < parsed.size(); i++) observed.setProperty("argument." + i, parsed.get(i));
        Path output = Path.of(parseOnly ? args[2] : args[4] + ".arguments");
        try (var stream = Files.newOutputStream(output)) { observed.store(stream, "IDEA parser output"); }
        if (parseOnly) return;
        List<String> command = new ArrayList<>();
        command.add(args[0]);
        command.addAll(parsed);
        command.add("-Didea.home.path=" + args[2]);
        command.add("-Duser.home=" + args[3]);
        command.add("WelcomeProjectProbe");
        command.add(args[4]);
        int exitCode = new ProcessBuilder(command).inheritIO().start().waitFor();
        if (exitCode != 0) {
            throw new AssertionError("Welcome-project JVM failed with exit code " + exitCode);
        }
    }
}

import com.intellij.util.execution.ParametersListUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Parses XML-decoded VM parameters using IDEA's parser, then starts a fresh SDK JVM. */
public final class WelcomeProjectLaunchProbe {
    public static void main(String[] args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(args[0]);
        command.addAll(ParametersListUtil.parse(Files.readString(Path.of(args[1]))));
        command.add("-Didea.home.path=" + args[2]);
        command.add("-Duser.home=" + args[3]);
        command.add("-cp");
        command.add(args[4]);
        command.add("WelcomeProjectProbe");
        command.add(args[5]);
        int exitCode = new ProcessBuilder(command).inheritIO().start().waitFor();
        if (exitCode != 0) {
            throw new AssertionError("Welcome-project JVM failed with exit code " + exitCode);
        }
    }
}

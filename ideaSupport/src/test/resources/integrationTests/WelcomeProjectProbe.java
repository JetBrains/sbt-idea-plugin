import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Compiled against the target SDK and run in a fresh JVM: the real provider creates the directory. */
public final class WelcomeProjectProbe extends WelcomeScreenProjectProvider {
    @Override
    public boolean canOpenFilesFromSystemFileManager(Path path) { return false; }

    @Override
    protected boolean doIsForceDisabledFileColors() { return false; }

    @Override
    protected String doGetCreateNewFileProjectPrefix() { return ""; }

    public static void main(String[] args) throws Exception {
        PathManager.loadProperties();
        Path project = new WelcomeProjectProbe().getWelcomeScreenProjectPathForInternalUsage();
        Properties observed = new Properties();
        observed.setProperty("project", project.toString());
        observed.setProperty("resolved.config", PathManager.getConfigPath());
        observed.setProperty("idea.properties.file", System.getProperty("idea.properties.file", "<absent>"));
        observed.setProperty("created", Boolean.toString(Files.isDirectory(project)));
        observed.setProperty("home.projects.created", Boolean.toString(
                Files.exists(Path.of(System.getProperty("user.home"), "IdeaProjects"))));
        try (OutputStream out = Files.newOutputStream(Path.of(args[0]))) {
            observed.store(out, "Welcome project created by the target IntelliJ SDK");
        }
    }
}

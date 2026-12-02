package org.jetbrains.sbtidea.integrationTests;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/** Checks the SDK's real modular frontend loading without starting a graphical IDE. */
public final class SplitFrontendBootstrapProbe {
    public static void main(String[] args) throws Exception {
        // Use reflection so the test runs with the selected SDK's JBR, independently of sbt's JDK.
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        Class<?> repositoryType = loader.loadClass("com.intellij.platform.runtime.repository.RuntimeModuleRepository");
        Object repository = repositoryType.getMethod("create", Path.class).invoke(null,
                Paths.get(System.getProperty("intellij.platform.runtime.repository.path")));
        Object bootstrap = repositoryType.getMethod("getBootstrapClasspath", String.class)
                .invoke(repository, "intellij.platform.bootstrap");
        loader.getClass().getMethod("addFiles", List.class).invoke(loader, bootstrap);
        Class<?> strategyType = loader.loadClass("com.intellij.platform.bootstrap.ModuleBasedProductLoadingStrategy");
        Object strategy = strategyType.getConstructor(repositoryType).newInstance(repository);
        strategyType.getMethod("addMainModuleGroupToClassPath", ClassLoader.class).invoke(strategy, loader);
        Class<?> pathManager = loader.loadClass("com.intellij.openapi.application.PathManager");
        pathManager.getMethod("loadProperties").invoke(null);
        Path config = Paths.get((String) pathManager.getMethod("getConfigPath").invoke(null));
        Path plugins = Paths.get((String) pathManager.getMethod("getPluginsPath").invoke(null));
        if (!plugins.equals(config.resolve("plugins"))) {
            throw new AssertionError("Frontend plugins must use their own config: " + plugins);
        }
        System.out.println("Loaded frontend product " + System.getProperty("intellij.platform.root.module"));
    }
}

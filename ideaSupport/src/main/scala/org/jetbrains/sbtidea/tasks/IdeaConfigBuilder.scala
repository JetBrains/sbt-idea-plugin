package org.jetbrains.sbtidea.tasks

import org.jetbrains.sbtidea.IdeaConfigBuildingOptions.AdditionalRunConfigData
import org.jetbrains.sbtidea.IntellijRuntimeProperties
import org.jetbrains.sbtidea.IntellijTestRuntimeDirectories.RuntimeDirectories
import org.jetbrains.sbtidea.Keys.IdeaConfigBuildingOptions
import org.jetbrains.sbtidea.PluginLogger as log
import org.jetbrains.sbtidea.jvmargs.{JvmArgumentSerialization, ParsedJvmArgument}
import org.jetbrains.sbtidea.packaging.hasProdTestSeparationEnabled
import org.jetbrains.sbtidea.productInfo.ProductInfoExtraDataProvider
import org.jetbrains.sbtidea.runIdea.{CustomIntellijVMOptions, IntellijAwareRunner, IntellijVMOptionsBuilder}
import sbt.*

import java.io.File

/**
 * The class is responsible to create all Run Configurations required for the plugin development.
 * That includes:
 *  - main configuration to run development instance of IDE
 *  - extra configurations to run development instance of IDE with additional parameters (VM options, arguments, etc.)
 *  - configuration template for JUnit tests
 *
 * For the similar logic made for SBT commands see [[org.jetbrains.sbtidea.runIdea.IdeaRunner]]
 *
 * @param testPluginRoots contains only those plugins which are listed in the project IntelliJ plugin dependencies and their transitive dependencies
 * @param dataDir         base directory of IntelliJ Platform config and system directories for this plugin
 * @param ownProductDirs  TODO: add description of the parameter
 */
class IdeaConfigBuilder(
  projectName: String,
  dataDir: File,
  intellijBaseDir: File,
  dotIdeaFolder: File,
  ownProductDirs: Seq[File],
  testPluginRoots: Seq[File],
  testClasspath: Seq[String],

  runIntellijVMOptions: CustomIntellijVMOptions,
  testIntellijVMOptions: CustomIntellijVMOptions,
  intellijVMOptionsBuilder: IntellijVMOptionsBuilder,

  productInfoExtraDataProvider: ProductInfoExtraDataProvider,
  options: IdeaConfigBuildingOptions,
  testIntellijVMOptionsBuilder: Option[IntellijVMOptionsBuilder] = None,
  clientRuntimeDirectories: Option[RuntimeDirectories] = None,
  clientPluginRoots: Seq[File] = Nil,
) {
  private def xml(value: String): String = JvmArgumentSerialization.xmlAttribute(value)

  private val runConfigDir = dotIdeaFolder / "runConfigurations"

  private val artifactName = projectName

  def build(): Unit = {
    if (options.generateDefaultRunConfig) {
      val configurationName = artifactName
      val content = buildRunConfigurationXML(
        configurationName = configurationName,
        vmOptions = runIntellijVMOptions,
        programParams = options.programParams,
        envVars = options.ideaRunEnv,
      )
      writeToFile(runConfigDir / s"$configurationName.xml", content)
    }

    options.additionalRunConfigs.foreach { data: AdditionalRunConfigData =>
      val configurationName = artifactName + data.configurationNameSuffix
      val content = buildRunConfigurationXML(
        configurationName = configurationName,
        vmOptions = runIntellijVMOptions.withExtraOptions(data.extraVmOptions),
        programParams = options.programParams,
        envVars = options.ideaRunEnv
      )
      writeToFile(runConfigDir / s"$configurationName.xml", content)
    }

    if (options.generateRunConfigForSplitMode) {
      buildSplitModeRunConfigurations() match {
        case Right(configurations) =>
          configurations.foreach { case (name, content) => writeToFile(runConfigDir / s"$name.xml", content) }
          // The embedded launch replaces standalone Applications generated earlier for another SDK.
          val generated = configurations.map(_._1).toSet
          Seq(splitBackendName, splitFrontendName).filterNot(generated).foreach(name => IO.delete(runConfigDir / s"$name.xml"))
        case Left(error) =>
          log.warn(s"Can't generate run configuration for split mode: $error")
      }
    }

    if (options.generateJUnitTemplate)
      writeToFile(runConfigDir / "_template__of_JUnit.xml", buildJUnitTemplate)
  }

  private def splitBackendName: String = artifactName + " (backend)"
  private def splitFrontendName: String = artifactName + " (frontend)"
  private def splitCompoundName: String = artifactName + " (split mode)"

  private def buildSplitModeRunConfigurations(): Either[String, Seq[(String, String)]] = {
    if (options.splitModePort < 1 || options.splitModePort > 65535)
      return Left(s"splitModePort must be between 1 and 65535: ${options.splitModePort}")
    val bundledJre = IntellijAwareRunner.getBundledJRE(intellijBaseDir.toPath).getOrElse {
      return Left(s"Can't detect bundled JRE path in $intellijBaseDir required for IDE client")
    }
    val (clientPropertiesFile, clientDirectories) = writeClientProperties()

    // The embedded launch needs only the bundled JBR and client properties, so keep it whenever the
    // standalone frontend is unavailable, including platforms whose frontend can't be resolved.
    val frontend = ProductInfoExtraDataProvider.frontendLaunch(
      intellijBaseDir, intellijVMOptionsBuilder.platform, productInfoExtraDataProvider.launchData) match {
      case Right(launch) if launch.supportsDirectConnection => Some(launch)
      case Right(_) =>
        log.info("The SDK has no standalone tcp-direct client connection handler; retaining the embedded split-mode launch")
        None
      case Left(error) =>
        log.warn(s"Can't use a standalone split-mode frontend; retaining the embedded split-mode launch: $error")
        None
    }
    Right(frontend match {
      case Some(launch) => buildStandaloneSplitModeRunConfigurations(launch, clientPropertiesFile, clientDirectories)
      case None => Seq(splitCompoundName -> buildEmbeddedSplitModeRunConfiguration(bundledJre.root.toString, clientPropertiesFile))
    })
  }

  /** The host spawns the client itself; IDEA debugs only the host directly. */
  private def buildEmbeddedSplitModeRunConfiguration(clientJdk: String, clientPropertiesFile: File): String =
    buildRunConfigurationXML(
      configurationName = splitCompoundName,
      // A VM option can't be passed to the client in its properties file. The host starts the client with a debug
      // agent when this registry value is set, and a host system property sets the registry value (see `RegistryValue`).
      vmOptions = runIntellijVMOptions.withExtraOption("-Drdct.embedded.client.debug.port=7777"),
      programParams = s"${options.programParams} splitMode",
      envVars = options.ideaRunEnv ++ Map(
        "JETBRAINS_CLIENT_JDK" -> clientJdk,
        "JETBRAINS_CLIENT_PROPERTIES" -> clientPropertiesFile.toString,
      ),
    )

  private def buildStandaloneSplitModeRunConfigurations(
    frontend: ProductInfoExtraDataProvider.FrontendLaunchData,
    clientPropertiesFile: File,
    clientDirectories: RuntimeDirectories,
  ): Seq[(String, String)] = {
    // Pausing either process at a breakpoint must not time out the client/host connection, as in Gradle:
    // https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/tasks/RunIdeTask.kt#L638-L645
    val sharedEnvironment = Map("CWM_NO_TIMEOUTS" -> "1")
    // A backend restart (e.g. on the first client join) would otherwise relaunch through the SDK's native launcher,
    // dropping this configuration's VM options and debugger. Exit instead, so the user can rerun it, as Gradle does:
    // https://github.com/JetBrains/intellij-platform-gradle-plugin/commit/fdf64f3710bd7b47d2f49ffc4a53dc285116e57a
    val backendEnvironment = sharedEnvironment + ("IDEA_RESTART_VIA_EXIT_CODE" -> "88")

    val backend = buildRunConfigurationXML(
      configurationName = splitBackendName,
      vmOptions = runIntellijVMOptions.withExtraOption(s"-Didea.required.plugins.id=$backendRequiredPlugins"),
      // The command and its connection flags must precede application arguments (e.g. a project path).
      programParams = s"serverMode -l 127.0.0.1 -p ${options.splitModePort} --no-join-token ${options.programParams}".trim,
      envVars = backendEnvironment ++ options.ideaRunEnv,
    )
    // Frontend defaults replace builder host defaults but precede consumer options, which may still override them.
    // Identity and directory options follow consumer options: shared host values must not select the backend's.
    val frontendOptions = runIntellijVMOptions.copy(
      extraOptions = frontend.defaultVmOptions ++ runIntellijVMOptions.extraOptions,
    ).withExtraOptions(frontend.identityVmOptions ++ Seq(
      s"-Didea.properties.file=$clientPropertiesFile",
      s"-Didea.plugins.path=${clientDirectories.config.resolve("plugins")}",
      s"-Dplugin.path=$clientPluginPath",
    ))
    val frontendConfig = buildRunConfigurationXML(
      configurationName = splitFrontendName,
      vmOptions = frontendOptions,
      programParams = s"thinClient ${frontend.connectionUrl(options.splitModePort)}",
      envVars = sharedEnvironment ++ options.ideaRunEnv,
      vmOptionsBuilder = intellijVMOptionsBuilder.copy(productInfoExtraDataProvider = frontend.vmOptionsProvider)
        .withRuntimeDirectories(clientDirectories),
      bootClasspath = frontend.classpath,
      mainClass = frontend.mainClass,
      includeJpsLog = false,
    )
    val compound = s"""<component name="ProjectRunConfigurationManager">
       |  <configuration default="false" name="${xml(splitCompoundName)}" type="CompoundRunConfigurationType">
       |    <toRun name="${xml(splitBackendName)}" type="Application" />
       |    <toRun name="${xml(splitFrontendName)}" type="Application" />
       |    <method v="2" />
       |  </configuration>
       |</component>""".stripMargin

    Seq(splitBackendName -> backend, splitFrontendName -> frontendConfig, splitCompoundName -> compound)
  }

  private def customArguments: Seq[ParsedJvmArgument] = ParsedJvmArgument.literals(runIntellijVMOptions.extraOptions)

  /** The backend hosts remote development, in addition to plugins the consumer already requires. */
  private def backendRequiredPlugins: String =
    (IntellijRuntimeProperties.value(customArguments, "idea.required.plugins.id")
      .toSeq.flatMap(_.split(",")) :+ "com.jetbrains.remoteDevelopment")
      .filter(_.nonEmpty).distinct.mkString(",")

  /**
   * Writes the client directories as a properties file, referenced by both the standalone and embedded launches.
   * Each key becomes a client system property (see `PathManager.loadProperties`), unless set as a VM option.
   * Existing client customizations may still reference this file.
   */
  private def writeClientProperties(): (File, RuntimeDirectories) = {
    val propertiesFile = runConfigDir / "idea_client.properties"
    val system = clientRuntimeDirectories.map(_.system.toFile).getOrElse(dataDir / "system_client")
    val config = clientRuntimeDirectories.map(_.config.toFile).getOrElse(dataDir / "config_client")
    val logs = clientRuntimeDirectories.map(_.log.toFile).getOrElse(system / "log")

    val properties = Seq(
      "idea.system.path" -> system.toString,
      "idea.config.path" -> config.toString,
      "idea.log.path" -> logs.toString,
      "idea.plugins.path" -> (config / "plugins").toString,
      "plugin.path" -> clientPluginPath,
    ) ++ IntellijRuntimeProperties.welcomeProjectDefaults(intellijVMOptionsBuilder.platform, config.toPath)
    writeToFile(propertiesFile, buildClientProperties(properties *))
    (propertiesFile, RuntimeDirectories(system.toPath, config.toPath, logs.toPath))
  }

  /**
   * The development plugin and its declared external dependencies. Bundled plugins come from the SDK; unrelated
   * plugins installed interactively in the backend's `custom-plugins` directory are not exposed to the frontend.
   */
  private lazy val clientPluginPath: String = {
    // IntelliJ splits plugin.path literally, without unquoting it.
    val developmentPlugin = IntellijRuntimeProperties.value(customArguments, "plugin.path")
      .getOrElse(intellijVMOptionsBuilder.pluginPath.toString)
    val bundledPlugins = intellijBaseDir.toPath.toAbsolutePath.normalize().resolve("plugins")
    val dependencies = clientPluginRoots.filterNot(_.toPath.toAbsolutePath.normalize().startsWith(bundledPlugins))
    (developmentPlugin +: dependencies.map(_.toString)).distinct.mkString(File.pathSeparator)
  }

  private def buildClientProperties(properties: (String, String)*): String =
    properties
      .map { case (key, value) => s"$key=${escapeBackslash(value)}" }
      .mkString("", "\n", "\n")

  private def writeToFile(file: File, content: =>String): Unit = {
    try {
      IO.write(file, content)
    }
    catch {
      case e: Throwable =>
        val message = s"can't generate $file: ${e.getMessage}"
        throw new RuntimeException(message, e)
    }
  }

  private lazy val jreSettings: String = {
    val bundledJre = IntellijAwareRunner.getBundledJRE(intellijBaseDir.toPath)
    bundledJre match {
      case None       => ""
      case Some(jbr)  =>
        s"""    <option name="ALTERNATIVE_JRE_PATH" value="${xml(jbr.root.toString)}" />
           |    <option name="ALTERNATIVE_JRE_PATH_ENABLED" value="true" />
           |    <shortenClasspath name="ARGS_FILE" />""".stripMargin
    }
  }

  private def createEnvironmentVariablesSection(env: Map[String, String]): String = {
    val elems = env
      .map { case (k, v) => s"""<env name="${xml(k)}" value="${xml(v)}" />"""}
      .mkString("\n")
    if (elems.nonEmpty)
      s"""<envs>
         |     $elems
         |    </envs>
         |""".stripMargin
    else ""
  }

  private def buildRunConfigurationXML(
    configurationName: String,
    vmOptions: CustomIntellijVMOptions,
    programParams: String,
    envVars: Map[String, String],
    vmOptionsBuilder: IntellijVMOptionsBuilder = intellijVMOptionsBuilder,
    bootClasspath: Seq[File] = productInfoExtraDataProvider.bootClasspathJars,
    mainClass: String = "com.intellij.idea.Main",
    includeJpsLog: Boolean = true,
  ): String = {
    val envVarsSection = createEnvironmentVariablesSection(envVars)
    val vmOptionsStr = buildRunVmOptionsString(vmOptions, vmOptionsBuilder, bootClasspath)
    val moduleName = generateModuleName(sourceSetModuleSuffix =  "main")

    // We only run the "Build Artifacts" before lunch.
    // It transitively triggers the "Build" under the hood, ensuring incremental compilation of any changes.
    val buildArtifactsStepText = s"""<option name="BuildArtifacts" enabled="true"><artifact name="${xml(artifactName)}" /></option>"""

    val logDirectory = vmOptionsBuilder.devRuntimeDirectories.map(_.log.toFile)
      .getOrElse(dataDir / "system" / "log")
    val ideaLog = xml((logDirectory / "idea.log").toString)
    val jpsLog = xml((logDirectory / "build-log" / "build.log").toString)
    val jpsLogFile = if (includeJpsLog) s"""<log_file alias="JPS LOG" path="$jpsLog" />""" else ""

    s"""<component name="ProjectRunConfigurationManager">
       |  <configuration default="false" name="${xml(configurationName)}" type="Application" factoryName="Application">
       |    $jreSettings
       |    <log_file alias="IJ LOG" path="$ideaLog" />
       |    $jpsLogFile
       |    <option name="MAIN_CLASS_NAME" value="${xml(mainClass)}" />
       |    <module name="${xml(moduleName)}" />
       |    <option name="VM_PARAMETERS" value="$vmOptionsStr" />
       |    <RunnerSettings RunnerId="Debug">
       |      <option name="DEBUG_PORT" value="" />
       |      <option name="TRANSPORT" value="0" />
       |      <option name="LOCAL" value="true" />
       |    </RunnerSettings>
       |    <option name="PROGRAM_PARAMETERS" value="${xml(programParams)}" />
       |    <RunnerSettings RunnerId="Profile " />
       |    <RunnerSettings RunnerId="Run" />
       |    <ConfigurationWrapper RunnerId="Debug" />
       |    <ConfigurationWrapper RunnerId="Run" />
       |    $envVarsSection
       |    <method v="2">
       |      $buildArtifactsStepText
       |    </method>
       |  </configuration>
       |</component>""".stripMargin
  }

  private def buildRunVmOptionsString(
    vmOptions: CustomIntellijVMOptions,
    builder: IntellijVMOptionsBuilder,
    bootClasspath: Seq[File],
  ): String = {
    val classpathOptions = ParsedJvmArgument.literals(Seq(
      IntellijVMOptionsBuilder.PathClassLoaderOption, "-cp", bootClasspath.mkString(File.pathSeparator)))
    val arguments = classpathOptions ++ builder.buildArguments(vmOptions, forTests = false)
    xml(JvmArgumentSerialization.intellijRunConfigurationArguments(arguments))
  }

  private def generateModuleName(sourceSetModuleSuffix: String): String =
    if (hasProdTestSeparationEnabled) s"$projectName.$sourceSetModuleSuffix"
    else projectName

  private def buildJUnitTemplate: String = {
    val env = createEnvironmentVariablesSection(options.ideaTestEnv)
    val vmOptionsStr = buildTestVmOptionsString

    val argFilePath = runConfigDir / "junit_template_argfile.txt"
    writeToFile(argFilePath, vmOptionsStr)

    val templateArguments = ParsedJvmArgument.literals(Seq("-cp", "", "@" + argFilePath.getAbsolutePath))
    val vmOptionsStrArgfile = xml(JvmArgumentSerialization.intellijRunConfigurationArguments(templateArguments))

    val moduleName = generateModuleName(sourceSetModuleSuffix = "test")

    val searchScope = if (options.testSearchScope.nonEmpty)
      s"""<option name="TEST_SEARCH_SCOPE">
         |      <value defaultName="${xml(options.testSearchScope)}" />
         |    </option>""".stripMargin
    else ""

    // The VM_PARAMETERS option must contain a fake -cp option (with an empty string as a classpath),
    // otherwise the platform will enforce the module classpath on our tests
    // and completely disregard our classpath vm options.
    // We then "override" this fake -cp argument with the -cp argument
    // written to the argfile and we pass the whole argfile to java using the @argfile syntax.
    s"""<component name="ProjectRunConfigurationManager">
       |  <configuration default="true" type="JUnit" factoryName="JUnit">
       |    <useClassPathOnly />
       |    $jreSettings
       |    <option name="MAIN_CLASS_NAME" value="" />
       |    <option name="METHOD_NAME" value="" />
       |    <option name="TEST_OBJECT" value="class" />
       |    <module name="${xml(moduleName)}" />
       |    <option name="VM_PARAMETERS" value="$vmOptionsStrArgfile" />
       |    <option name="WORKING_DIRECTORY" value="${xml(options.workingDir)}" />
       |    $searchScope
       |    <RunnerSettings RunnerId="Profile " />
       |    <RunnerSettings RunnerId="Run" />
       |    <ConfigurationWrapper RunnerId="Run" />
       |    $env
       |    <method v="2">
       |      <!-- We need to explicitly build the project, build artifact doesn't compile the tests -->
       |      <option name="Make" enabled="true" />
       |      <option name="BuildArtifacts" enabled="true">
       |        <artifact name="${xml(artifactName)}" />
       |      </option>
       |    </method>
       |  </configuration>
       |</component>""".stripMargin
  }

  private def escapeBackslash(s: String): String = s.replace("\\", "\\\\")

  private def buildTestVmOptionsString: String = {
    val classpathOptions = ParsedJvmArgument.literals(Seq("-cp", testClasspath.mkString(File.pathSeparator)))
    val vmOptions = testIntellijVMOptionsBuilder.getOrElse(intellijVMOptionsBuilder)
      .buildArguments(testIntellijVMOptions, forTests = true)
    JvmArgumentSerialization.javaArgumentFileArguments(classpathOptions ++ vmOptions)
  }
}

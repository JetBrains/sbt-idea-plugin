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
      val configurationName = artifactName + " (split mode)"
      buildSplitModeRunConfigurationXml(configurationName) match {
        case Right(content) =>
          writeToFile(runConfigDir / s"$configurationName.xml", content)
        case Left(error) =>
          log.warn(s"Can't generate run configuration for split mode: $error")
      }
    }

    if (options.generateJUnitTemplate)
      writeToFile(runConfigDir / "_template__of_JUnit.xml", buildJUnitTemplate)
  }

  // NOTE: most client-specific parameters are hardcoded
  // (like client debug port and client properties location)
  // We might consider parametrizing them once this configuration generation is +- stable
  private def buildSplitModeRunConfigurationXml(configurationName: String): Either[String, String] = {
    val programParams = s"${options.programParams} splitMode"

    val bundledJre = IntellijAwareRunner.getBundledJRE(intellijBaseDir.toPath).getOrElse {
      return Left(s"Can't detect bundled JRE path in $intellijBaseDir required for IDE client")
    }

    // NOTE: writing client properties to the run configuration directory just for simplicity,
    // to keep related configurations close to each other
    val ideClientPropertiesFile = runConfigDir / "idea_client.properties"
    val envVars = options.ideaRunEnv ++ Map(
      "JETBRAINS_CLIENT_JDK" -> s"${bundledJre.root}",
      "JETBRAINS_CLIENT_PROPERTIES" -> s"$ideClientPropertiesFile"
    )

    // The IDE passes the file to the client as `-Didea.properties.file`, so it must be a properties file,
    // not a list of VM options: each key becomes a system property of the client (see `PathManager.loadProperties`)
    val clientSystemPath = clientRuntimeDirectories.map(_.system.toFile).getOrElse(dataDir / "system_client")
    val clientConfigPath = clientRuntimeDirectories.map(_.config.toFile).getOrElse(dataDir / "config_client")
    val clientLogPath    = clientSystemPath / "log"
    val baseClientProperties = Seq(
      "idea.system.path" -> clientSystemPath.toString,
      "idea.config.path" -> clientConfigPath.toString,
      "idea.log.path"    -> clientLogPath.toString,
      // the client needs the plugin as well, otherwise none of its modules can be loaded on the frontend
      "plugin.path"      -> intellijVMOptionsBuilder.pluginPath.toString,
    )
    val welcomeProjectProperties =
      IntellijRuntimeProperties.welcomeProjectDefaults(intellijVMOptionsBuilder.platform, clientConfigPath.toPath)
    val clientProperties = baseClientProperties ++ welcomeProjectProperties
    val clientPropertiesContent = buildClientProperties(clientProperties *)
    writeToFile(ideClientPropertiesFile, clientPropertiesContent)

    // A VM option can't be passed to the client in the properties file.
    // The IDE starts the client with a debug agent when the registry value is set,
    // and a registry value can be set by a system property of the IDE (see `RegistryValue`)
    val clientDebugPort = 7777
    val vmOptions = runIntellijVMOptions.withExtraOption(s"-Drdct.embedded.client.debug.port=$clientDebugPort")

    Right(buildRunConfigurationXML(
      configurationName = configurationName,
      vmOptions = vmOptions,
      programParams = programParams,
      envVars = envVars
    ))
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
  ): String = {
    val envVarsSection = createEnvironmentVariablesSection(envVars)
    val vmOptionsStr = buildRunVmOptionsString(vmOptions)
    val moduleName = generateModuleName(sourceSetModuleSuffix =  "main")

    // We only run the "Build Artifacts" before lunch.
    // It transitively triggers the "Build" under the hood, ensuring incremental compilation of any changes.
    val buildArtifactsStepText = s"""<option name="BuildArtifacts" enabled="true"><artifact name="${xml(artifactName)}" /></option>"""

    val logDirectory = intellijVMOptionsBuilder.devRuntimeDirectories.map(_.log.toFile)
      .getOrElse(dataDir / "system" / "log")
    val ideaLog = xml((logDirectory / "idea.log").toString)
    val jpsLog = xml((logDirectory / "build-log" / "build.log").toString)

    s"""<component name="ProjectRunConfigurationManager">
       |  <configuration default="false" name="${xml(configurationName)}" type="Application" factoryName="Application">
       |    $jreSettings
       |    <log_file alias="IJ LOG" path="$ideaLog" />
       |    <log_file alias="JPS LOG" path="$jpsLog" />
       |    <option name="MAIN_CLASS_NAME" value="com.intellij.idea.Main" />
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

  private def buildRunVmOptionsString(vmOptions: CustomIntellijVMOptions): String = {
    val bootClasspath = productInfoExtraDataProvider.bootClasspathJars.mkString(File.pathSeparator)
    val classpathOptions = ParsedJvmArgument.literals(Seq(
      IntellijVMOptionsBuilder.PathClassLoaderOption, "-cp", bootClasspath))
    val arguments = classpathOptions ++ intellijVMOptionsBuilder.buildArguments(vmOptions, forTests = false)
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

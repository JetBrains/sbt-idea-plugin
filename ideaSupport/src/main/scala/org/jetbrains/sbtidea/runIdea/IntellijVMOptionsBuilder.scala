package org.jetbrains.sbtidea.runIdea

import org.jetbrains.sbtidea.*
import org.jetbrains.sbtidea.download.api.IdeInstallationContext
import org.jetbrains.sbtidea.jvmargs.{JvmArgumentSerialization, JvmArgumentSerializationFormat, ParsedJvmArgument}
import org.jetbrains.sbtidea.productInfo.ProductInfoExtraDataProvider
import org.jetbrains.sbtidea.runIdea.CustomIntellijVMOptions.DebugInfo

import java.nio.file.{Path, Paths}
import scala.collection.mutable

/**
 * The class is responsible for constructing the list of VM options passed to the dev IDE process or to tests.
 * The class is not meant to be customizable by users directly.
 * Any customization comes from the class parameters (see keys in [[org.jetbrains.sbtidea.Keys]]).
 *
 * Note it doesn't add the classpath VM option - the classpath in other places:
 * [[org.jetbrains.sbtidea.tasks.IdeaConfigBuilder]]
 * or [[org.jetbrains.sbtidea.tasks.classpath.TestClasspathTasks.fullTestClasspathForSbt]]
 *
 * @param pluginPath                     path to the directory in which the current plugin is assembled (usually `target/plugin/PluginName`
 * @param ideaHome                       this path will be used as idea home when you run IDEA or unit tests<br>
 *                                       example: {{{ <userHome>/.ScalaPluginIU }}}
 * @param intellijDirectory              example: {{{ <userHome>/.ScalaPluginIU/sdk/223.6160 }}}
 * @param customSystemAndConfigDirPrefix if specified, the system and config directories will have it as prefix:
 *                                        - -Didea.system.path=ideaHome/$$customSystemAndConfigDirPrefix-system
 *                                        - -Didea.config.path==ideaHome/$$customSystemAndConfigDirPrefix-config
 *
 * @note usnig "case" class primarily to be able to copy the class
 */
final case class IntellijVMOptionsBuilder(
  platform: IntelliJPlatform,
  productInfoExtraDataProvider: ProductInfoExtraDataProvider,
  pluginPath: Path,
  ideaHome: Path,
  intellijDirectory: Path,
  customSystemAndConfigDirPrefix: Option[String] = None,
  testRuntimeDirectories: Option[IntellijTestRuntimeDirectories.RuntimeDirectories] = None,
  devRuntimeDirectories: Option[IntellijTestRuntimeDirectories.RuntimeDirectories] = None,
) {

  def withRuntimeDirectories(directories: IntellijTestRuntimeDirectories.RuntimeDirectories): IntellijVMOptionsBuilder =
    copy(devRuntimeDirectories = Some(directories))

  def withCustomSystemAndConfigDir(dirsPrefix: String): IntellijVMOptionsBuilder =
    copy(customSystemAndConfigDirPrefix = Some(dirsPrefix))

  /** Builds literal arguments once; output encodings belong to the launcher boundary. */
  private[sbtidea] def buildArguments(
    vmOptions: CustomIntellijVMOptions,
    forTests: Boolean,
  ): Seq[ParsedJvmArgument] = {
    val arguments = buildOptions(vmOptions, forTests)
    val selectedDirectories = if (forTests) testRuntimeDirectories else devRuntimeDirectories
    selectedDirectories match {
      case Some(directories) =>
        arguments.filterNot(argument => IntellijTestRuntimeDirectories.isIntellijDirectoryOption(argument.value)) ++
          ParsedJvmArgument.literals(directories.jvmOptions)
      case None =>
        arguments
    }
  }

  /**
   * Compatibility adapter returning literal arguments for sbt or XML-encoded IntelliJ
   * run-configuration parameter fragments.
   *
   * @param vmOptions custom options; every extraOptions entry is one literal JVM argument
   * @param forTests whether to select test defaults and directories
   * @param quoteValues false for literal argv; true for XML-encoded IntelliJ run-configuration syntax
   * @return arguments in launch order, encoded only when quoteValues is true
   */
  def build(
    vmOptions: CustomIntellijVMOptions,
    forTests: Boolean,
    quoteValues: Boolean,
  ): Seq[String] = {
    val arguments = buildArguments(vmOptions, forTests)
    if (quoteValues)
      arguments.map(JvmArgumentSerialization.intellijRunConfigurationArgument)
        .map { argument =>
          JvmArgumentSerialization.xmlAttribute(
            argument.textFor(JvmArgumentSerializationFormat.IntellijRunConfiguration))
        }
    else
      ParsedJvmArgument.values(arguments)
  }

  /**
   * Compatibility adapter producing one Java argument-file token per argument, with no XML encoding.
   *
   * @param vmOptions custom options whose strings contain literal values, including literal quotes
   * @param forTests whether to select test defaults and directories
   * @return tokens suitable for a Java argument file, in launch order
   */
  def buildQuotedNoEscapeXml(
    vmOptions: CustomIntellijVMOptions,
    forTests: Boolean,
  ): Seq[String] =
    buildArguments(vmOptions, forTests).map(JvmArgumentSerialization.javaArgumentFileArgument)
      .map(_.textFor(JvmArgumentSerializationFormat.JavaArgumentFile))

  private def buildOptions(options: CustomIntellijVMOptions, forTests: Boolean): Seq[ParsedJvmArgument] = {
    val sdkOptions = productInfoExtraDataProvider.vmOptionsAll.filterNot { option =>
      IntellijRuntimeProperties.isOption(option, IntellijRuntimeProperties.Selector) ||
        IntellijRuntimeProperties.isOption(option, IntellijRuntimeProperties.PropertiesFile) ||
        forTests && option.startsWith("-Djava.system.class.loader=")
    }.filter(_.nonEmpty)
    val extraOptions = mutable.ArrayBuffer.empty[ParsedJvmArgument]
    def add(value: String): Unit = extraOptions += ParsedJvmArgument.literal(value)

    options.debugInfo.foreach { case DebugInfo(debugPort, suspend) =>
      val suspendValue = if (suspend) "y" else "n"
      add(s"-agentlib:jdwp=transport=dt_socket,server=y,suspend=$suspendValue,address=$debugPort")
    }
    if (!forTests)
      add("-Didea.is.internal=true")

    add(s"-Dplugin.path=$pluginPath")
    val (systemDirName, configDirName) = customSystemAndConfigDirPrefix match {
      case Some(prefix) =>
        (s"$prefix-system", s"$prefix-config")
      case None =>
        if (forTests) ("test-system", "test-config")
        else ("system", "config")
    }
    val systemPath = ideaHome.resolve(systemDirName)
    val configPath = ideaHome.resolve(configDirName)
    val customArguments = ParsedJvmArgument.literals(options.extraOptions)
    // Managed keys win; only legacy builders select config through a custom -D option.
    val selectedDirectories = if (forTests) testRuntimeDirectories else devRuntimeDirectories
    val effectiveConfig = selectedDirectories.map(_.config).getOrElse {
      IntellijRuntimeProperties.unquotedValue(customArguments, "idea.config.path")
        .map(Paths.get(_)).getOrElse(configPath)
    }
    val defaults = IntellijRuntimeProperties.defaults(effectiveConfig) ++
      IntellijRuntimeProperties.welcomeProjectDefaults(platform, effectiveConfig)
    defaults.foreach { case (key, value) => add(s"-D$key=$value") }

    // Test dependencies are on the classpath; do not discover plugins imported into Dev IDEA.
    val customPluginsPath = if (forTests)
      IntellijTestRuntimeDirectories.pluginsDirectory(testRuntimeDirectories.map(_.config).getOrElse(configPath))
    else
      intellijDirectory.resolve(IdeInstallationContext.customPluginsDirName)
    // IntelliJ requires these paths when idea.paths.selector is set.
    // See com.intellij.idea.SystemHealthMonitor#checkIdeDirectories.
    add(s"-Didea.system.path=$systemPath")
    add(s"-Didea.config.path=$configPath")
    add(s"-Didea.plugins.path=$customPluginsPath")
    add(s"-Didea.log.path=${systemPath.resolve("log")}")

    // The development SDK is selected by the build, so disable platform updates.
    add("-Dide.no.platform.update=true")
    add("-Didea.initially.ask.config=true")
    val platformPrefix = platform.platformPrefix
    if (platformPrefix.nonEmpty)
      add(s"-Didea.platform.prefix=$platformPrefix")

    if (forTests) {
      add("-Didea.use.core.classloader.for.plugin.path=true")
      add("-Didea.force.use.core.classloader=true")
    }
    // Set log level to warning explicitly, as 262+ IDEs disable it by default.
    add("-Dintellij.console.log.level=warning")
    options.xmx.foreach(value => add(s"-Xmx${value}m"))
    options.xms.foreach(value => add(s"-Xms${value}m"))
    // Appending preserves the JVM's last-value-wins semantics for custom options.
    ParsedJvmArgument.literals(sdkOptions) ++ extraOptions ++ customArguments
  }
}

private[sbtidea]
object IntellijVMOptionsBuilder {
  val PathClassLoaderOption = "-Djava.system.class.loader=com.intellij.util.lang.PathClassLoader"
}

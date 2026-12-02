package org.jetbrains.sbtidea.productInfo

import org.jetbrains.sbtidea.{IntelliJPlatform, IntellijRuntimeProperties, JbrPlatform}
import org.jetbrains.sbtidea.download.jbr.JbrInstaller
import org.jetbrains.sbtidea.jvmargs.ParsedJvmArgument
import org.jetbrains.sbtidea.moduleDescriptors.ModuleDescriptor
import sbt.{IO, fileToRichFile}

import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Properties
import java.util.jar.JarFile
import scala.util.control.NonFatal
import scala.util.Using

trait ProductInfoExtraDataProvider {
  /** Literal arguments: one option per SDK file line or product-info array entry; quotes are data. */
  def vmOptionsAll: Seq[String]
  def bootClasspathJars: Seq[File]
  def productModulesJars: Seq[File]
  def testFrameworkJars: Seq[File]
  private[sbtidea] def launchData: Option[Launch] = None
}

object ProductInfoExtraDataProvider {
  private[sbtidea] case class FrontendLaunchData(
    mainClass: String,
    classpath: Seq[File],
    vmOptionsProvider: ProductInfoExtraDataProvider,
    /** Frontend replacements for host-oriented builder defaults; consumer VM options still override them. */
    defaultVmOptions: Seq[String],
    identityVmOptions: Seq[String],
    connectionParameters: String,
    supportsDirectConnection: Boolean,
  ) {
    def connectionUrl(port: Int): String = s"tcp-direct://127.0.0.1:$port#$connectionParameters&remoteId=Split%20Mode"
  }

  private val FrontendMainClass = "com.intellij.platform.runtime.loader.IntellijLoader"
  private val ConnectionModule = "intellij.platform.frontend.split.connection"
  private val ConnectionHandler = "com/intellij/platform/frontend/split/connection/handler/TcpDirectConnectionHandler.class"

  /**
   * Prefer the SDK's thinClient command; Maven SDKs without it need a small product-metadata fallback.
   * Metadata selection and VM-option defaults follow Gradle's JetBrainsClientArgumentProvider:
   * https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/argumentProviders/JetBrainsClientArgumentProvider.kt#L41-L84
   */
  private[sbtidea] def frontendLaunch(
    sdk: File,
    platform: IntelliJPlatform,
    selectedLaunch: Option[Launch] = None,
  ): Either[String, FrontendLaunchData] = try {
    val product = ProductInfoParser.parse(sdk / "product-info.json")
    val launch = selectedLaunch.getOrElse(product.launchFor(JbrPlatform.auto))
    val command = launch.customCommands.find(_.commands.contains("thinClient"))
    val modules = ModuleDescriptor.parseDescriptors((sdk / "modules" / "module-descriptors.jar").toPath)

    // Match Gradle's minimal bootstrap fallback; IntellijLoader resolves the remaining dependencies itself:
    // https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/tasks/tasks.kt#L473-L485
    val jars = command.flatMap(_.bootClassPathJarNames).filter(_.nonEmpty).getOrElse(Seq("platform-loader.jar"))
    val classpath = jars.map(sdk / "lib" / _)
    classpath.foreach(file => require(file.isFile, s"Missing frontend bootstrap JAR: $file"))

    // Managed client directories already provide isolation, including exact config/system/log overrides.
    val additional = command.flatMap(_.additionalJvmArguments).getOrElse(launch.additionalJvmArguments).filterNot {
      _ == "-Didea.paths.customizer=com.intellij.platform.ide.impl.startup.multiProcess.FrontendProcessPathCustomizer"
    }
    val vmOptionsFile = command.flatMap(_.vmOptionsFilePath)
      .orElse(Some("bin/jetbrains_client.vmoptions").filter(path => (sdk / path).isFile))
      .getOrElse(launch.vmOptionsFilePath)
    val productOptions = if (command.isEmpty) fallbackProductOptions(sdk, platform, modules) else Nil
    val provider = new FrontendVmOptionsProvider(new ProductInfoExtraDataProviderImpl(sdk, product, launch.copy(
      vmOptionsFilePath = vmOptionsFile,
      bootClassPathJarNames = jars,
      additionalJvmArguments = additional ++ productOptions,
    )))

    Right(FrontendLaunchData(
      mainClass = command.flatMap(_.mainClass).getOrElse(FrontendMainClass),
      classpath = classpath,
      vmOptionsProvider = provider,
      defaultVmOptions = if (command.isEmpty) fallbackClientDefaults(product) else Nil,
      identityVmOptions = identityVmOptions(provider),
      connectionParameters = connectionParameters(product, jbrBuild(sdk)),
      supportsDirectConnection = supportsDirectConnection(sdk, modules),
    ))
  } catch {
    case NonFatal(error) => Left(s"Can't read embedded frontend launch metadata: ${error.getMessage}")
  }

  /**
   * Identifies the frontend product the thinClient command would declare.
   * Gradle's product-root mapping is the reference; legacy and CLion aliases also follow SDK descriptors:
   * https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/models/ProductInfo.kt#L188-L205
   */
  private def fallbackProductOptions(sdk: File, platform: IntelliJPlatform, modules: Seq[ModuleDescriptor]): Seq[String] = {
    val roots = platform.name match {
      case "ideaIU" | "ideaIC" => Seq("intellij.idea.frontend.split", "intellij.idea.frontend")
      case "pycharmPY" | "pycharmPC" => Seq("intellij.pycharm.frontend.split", "intellij.pycharm.frontend")
      case "clion" => Seq("intellij.clion.ide.frontend.split", "intellij.clion.frontend")
      case _ => Nil
    }
    // Newer SDKs keep the plugin headers required by frontend products in the compact repository.
    val compact = sdk / "modules" / "module-descriptors.dat"
    val repository = if (compact.isFile) compact else sdk / "modules" / "module-descriptors.jar"
    val root = roots.find(name => modules.exists(_.name == name)).getOrElse {
      throw new IllegalArgumentException(s"No embedded frontend product module for $platform in $repository")
    }
    Seq("-Didea.platform.prefix=JetBrainsClient", s"-Dintellij.platform.root.module=$root",
      "-Dintellij.platform.product.mode=frontend", s"-Dintellij.platform.runtime.repository.path=$repository")
  }

  /**
   * Client properties the thinClient command would declare, as in Gradle's frontend fallback:
   * https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/argumentProviders/JetBrainsClientArgumentProvider.kt#L68-L82
   * They replace the builder's host defaults (e.g. idea.initially.ask.config=true), so they are applied after them.
   */
  private def fallbackClientDefaults(product: ProductInfo): Seq[String] =
    Seq(s"-Dintellij.platform.full.ide.product.code=${product.productCode}", "-Dide.no.platform.update=true",
      "-Didea.initially.ask.config=never", "-Dnosplash=true", "-Dintellij.platform.load.app.info.from.resources=true")

  /** Product identity must win over shared host VM options; other SDK defaults remain customizable. */
  private def identityVmOptions(provider: ProductInfoExtraDataProvider): Seq[String] = {
    val options = ParsedJvmArgument.literals(provider.vmOptionsAll)
    Seq("idea.platform.prefix", "intellij.platform.root.module", "intellij.platform.product.mode",
      "intellij.platform.runtime.repository.path").flatMap { key =>
      IntellijRuntimeProperties.value(options, key).map(value => s"-D$key=$value")
    }
  }

  /** The bundled JBR's build, as the client reports it (e.g. `25.0.5.1b726.27`). */
  private def jbrBuild(sdk: File): String = {
    val releaseFile = JbrInstaller.getJbrHome(sdk.toPath).resolve("release")
    val release = new Properties()
    Using.resource(Files.newInputStream(releaseFile))(release.load)
    val version = Seq("JAVA_RUNTIME_VERSION", "JAVA_VERSION").flatMap(key => Option(release.getProperty(key))).headOption
      .getOrElse(throw new IllegalArgumentException(s"No JAVA_RUNTIME_VERSION or JAVA_VERSION in $releaseFile"))
    version.stripPrefix("\"").stripSuffix("\"").replaceFirst("\\+[0-9]+-b", "b")
  }

  private def connectionParameters(product: ProductInfo, jbrBuild: String): String = {
    // Fragment values are form-decoded: a raw '+' (e.g. a JBR version without "-b") would read as a space.
    def encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name).replace("+", "%20")
    s"p=${encode(product.productCode)}&cb=${encode(product.buildNumber)}&jb=${encode(jbrBuild)}"
  }

  /** A missing or unexpected connection module path means no supported handler, not unreadable metadata. */
  private def supportsDirectConnection(sdk: File, modules: Seq[ModuleDescriptor]): Boolean =
    modules.find(_.name == ConnectionModule).flatMap(_.path).exists { path =>
      val file = sdk / path
      if (file.isDirectory) (file / ConnectionHandler).isFile
      else file.isFile && Using.resource(new JarFile(file))(_.getJarEntry(ConnectionHandler) != null)
    }

  /**
   * Omits the host's multi-routing file system from the frontend, as Gradle's JetBrainsClientArgumentProvider does.
   * The SDK declares it in both the VM options file and the additional arguments, including the thinClient command's.
   * The provider class and its boot classpath JAR must be removed together: the JVM fails to start with only one.
   * https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/argumentProviders/JetBrainsClientArgumentProvider.kt#L37-L66
   */
  private final class FrontendVmOptionsProvider(delegate: ProductInfoExtraDataProvider) extends ProductInfoExtraDataProvider {
    override lazy val vmOptionsAll: Seq[String] = delegate.vmOptionsAll.filterNot { option =>
      option.startsWith("-Xbootclasspath/a:") || IntellijRuntimeProperties.isOption(option, "java.nio.file.spi.DefaultFileSystemProvider")
    }
    override def bootClasspathJars: Seq[File] = delegate.bootClasspathJars
    override def productModulesJars: Seq[File] = delegate.productModulesJars
    override def testFrameworkJars: Seq[File] = delegate.testFrameworkJars
    override private[sbtidea] def launchData: Option[Launch] = delegate.launchData
  }
}

/**
 * Calculates certain information based on `productInfo` with variables substituted with actual paths on a given machine.
 * For example if a path in `productInfo` contains `$$APP_PACKAGE`, it will be replaced with `intellijBaseDir`.
 *
 * @see [[org.jetbrains.sbtidea.productInfo.ProductInfo]]
 */
final class ProductInfoExtraDataProviderImpl(
  intellijBaseDir: File,
  productInfo: ProductInfo,
  launch: Launch
) extends ProductInfoExtraDataProvider {

  override private[sbtidea] def launchData: Option[Launch] = Some(launch)

  lazy val vmOptionsAll: Seq[String] = {
    val vmOptionsFile = intellijBaseDir / launch.vmOptionsFilePath
    val fromFile = readSdkVmOptionsFile(vmOptionsFile)
    val additional = launch.additionalJvmArguments
    val options = fromFile ++ additional
    val optionsSubstituted = options.map(substituteVariables)
    optionsSubstituted
  }

  /**
   * Reads one literal argument per SDK file line, trimming whitespace and ignoring blank/comment lines.
   * Internal spaces and quotes are preserved: `-Dmessage="hello world"` is one argument containing quotes.
   * See the [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md#input-sources-and-decoding input-source reference]]
   * for file formats and the separate launcher serialization step.
   *
   * @param file bundled VM-options file selected by the SDK's product-info launch record
   * @return literal arguments in file order, before installation-variable substitution
   */
  private def readSdkVmOptionsFile(file: File): Seq[String] =
    IO.readLines(file, StandardCharsets.UTF_8)
      .map(_.trim).filter(line => line.nonEmpty && !line.startsWith("#"))

  /**
   * VM option can have a variable inside, for example {{{
   *   -Xbootclasspath/a:$APP_PACKAGE/lib/nio-fs.jar
   * }}}
   */
  private def substituteVariables(line: String): String =
    line
      .replace("%IDE_HOME%", intellijBaseDir.getPath) // Windows
      .replace("$IDE_HOME", intellijBaseDir.getPath) // Linux
      // NOTE: it should actually be IDE_HOME as well here on macOS as well.
      // $IDE_HOME ~ $APP_PACKAGE/Contents. But due to some historical reasons there is this mess with the variables.
      .replace("$APP_PACKAGE", intellijBaseDir.getPath) // macOS

  lazy val bootClasspathJars: Seq[File] =
    (launch.bootClassPathJarNames :+ "nio-fs.jar") // TODO(SCL-23540): use launch.additionalJvmArguments instead of hardcoded value
      .distinct
      .map(jarName => intellijBaseDir / "lib" / jarName)

  lazy val productModulesJars: Seq[File] = {
    val relativePaths = productInfo.productModulesLayout.flatMap(_.classPath.toSeq.flatten)
    relativePaths.map(intellijBaseDir / _)
  }

  lazy val testFrameworkJars: Seq[File] =
    Seq(intellijBaseDir / "lib" / "testFramework.jar")
}

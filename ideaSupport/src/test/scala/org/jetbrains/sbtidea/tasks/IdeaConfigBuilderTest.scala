package org.jetbrains.sbtidea.tasks

import org.jetbrains.sbtidea.IntellijTestRuntimeDirectories.RuntimeDirectories
import org.jetbrains.sbtidea.download.jbr.JbrInstaller
import org.jetbrains.sbtidea.productInfo.{CustomCommandLaunchData, ProductInfoExtraDataProvider, ProductInfoParser, SplitModeTestSdk}
import org.jetbrains.sbtidea.runIdea.{CustomIntellijVMOptions, IntellijVMOptionsBuilder}
import org.jetbrains.sbtidea.{IdeaConfigBuildingOptions, IntelliJPlatform, TmpDirUtils}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import sbt.{IO, fileToRichFile}

import java.io.File
import java.util.Properties
import scala.xml.{Node, XML}

class IdeaConfigBuilderTest extends AnyFunSuite with Matchers with TmpDirUtils {
  private val splitOptions = IdeaConfigBuildingOptions(
    generateDefaultRunConfig = false, generateJUnitTemplate = false, generateRunConfigForSplitMode = true)

  // Generated configurations

  test("split generation replaces the previous Application with a Compound and two standalone Applications") {
    val fixture = generate(splitOptions)
    val compound = fixture.configuration("split mode")
    (compound \ "@type").text shouldBe "CompoundRunConfigurationType"
    (compound \ "toRun").map(node => (node \ "@name").text) shouldBe Seq("plugin & tools (backend)", "plugin & tools (frontend)")
    (compound \ "toRun").map(node => (node \ "@type").text).distinct shouldBe Seq("Application")
    (compound \ "method" \ "option") shouldBe empty
    Seq("backend", "frontend").foreach { suffix =>
      val config = fixture.configuration(suffix)
      (config \ "@type").text shouldBe "Application"
      (config \ "method" \ "option" \ "artifact" \ "@name").text shouldBe "plugin & tools"
      fixture.option(config, "ALTERNATIVE_JRE_PATH") should include("SDK with spaces & symbols")
      fixture.option(config, "VM_PARAMETERS") should not include "-agentlib:jdwp"
      fixture.option(config, "VM_PARAMETERS") should not include "rdct.embedded.client.debug.port"
      fixture.env(suffix, "CWM_NO_TIMEOUTS") shouldBe Some("1")
    }
  }

  test("explicit timeout environment settings override the debugging default on both processes") {
    val fixture = generate(splitOptions.copy(ideaRunEnv = Map("CWM_NO_TIMEOUTS" -> "0")))
    fixture.env("backend", "CWM_NO_TIMEOUTS") shouldBe Some("0")
    fixture.env("frontend", "CWM_NO_TIMEOUTS") shouldBe Some("0")
  }

  test("disabled split generation does not inspect frontend metadata or require a bundled JBR") {
    val fixture = generate(splitOptions.copy(generateRunConfigForSplitMode = false, generateDefaultRunConfig = true), sdkAvailable = false)
    fixture.configs.listFiles().map(_.getName).toSeq shouldBe Seq("plugin & tools.xml")
  }

  test("invalid connection ports do not produce partial split configurations") {
    val fixture = generate(splitOptions.copy(splitModePort = 0))
    fixture.configs.exists() shouldBe false
  }

  test("failed split generation leaves previously generated split configurations intact") {
    val previous = Seq("backend", "frontend", "split mode")
    val fixture = generate(splitOptions, sdkAvailable = false, previousConfigurations = previous)
    previous.foreach(suffix => IO.read(fixture.configs / s"plugin & tools ($suffix).xml") shouldBe "previous")
  }

  // Backend

  test("backend listens on loopback with the configured port before any consumer application arguments") {
    val fixture = generate(splitOptions.copy(splitModePort = 6123, programParams = "\"project with spaces & symbols\""))
    val backend = fixture.configuration("backend")
    fixture.option(backend, "MAIN_CLASS_NAME") shouldBe "com.intellij.idea.Main"
    fixture.option(backend, "PROGRAM_PARAMETERS") shouldBe
      "serverMode -l 127.0.0.1 -p 6123 --no-join-token \"project with spaces & symbols\""
    fixture.option(backend, "VM_PARAMETERS") should include("-Didea.required.plugins.id=custom.required,com.jetbrains.remoteDevelopment")
    fixture.option(backend, "VM_PARAMETERS") should not include "JetBrainsClient"
    fixture.option(fixture.configuration("frontend"), "PROGRAM_PARAMETERS") shouldBe
      "thinClient tcp-direct://127.0.0.1:6123#p=IU&cb=271.4071&jb=17.0.1&remoteId=Split%20Mode"
  }

  test("backend exits on restart requests instead of relaunching without its configuration") {
    val fixture = generate(splitOptions)
    fixture.env("backend", "IDEA_RESTART_VIA_EXIT_CODE") shouldBe Some("88")
    fixture.env("frontend", "IDEA_RESTART_VIA_EXIT_CODE") shouldBe None
  }

  test("an explicit restart environment setting overrides the backend default") {
    val fixture = generate(splitOptions.copy(ideaRunEnv = Map("IDEA_RESTART_VIA_EXIT_CODE" -> "77")))
    fixture.env("backend", "IDEA_RESTART_VIA_EXIT_CODE") shouldBe Some("77")
  }

  // Frontend launch

  test("frontend uses SDK runtime loading and its own directories, properties and logs") {
    val fixture = generate(splitOptions)
    val frontend = fixture.configuration("frontend")
    val vmOptions = fixture.option(frontend, "VM_PARAMETERS")
    fixture.option(frontend, "MAIN_CLASS_NAME") shouldBe "com.intellij.platform.runtime.loader.IntellijLoader"
    vmOptions should include("-Didea.platform.prefix=JetBrainsClient")
    vmOptions should include("-Dintellij.platform.root.module=intellij.idea.frontend.split")
    vmOptions should include("-Dintellij.platform.product.mode=frontend")
    vmOptions should include("platform-loader.jar")
    vmOptions should not include "product-backend.jar"
    fixture.vmProperty("frontend", "idea.system.path") shouldBe fixture.client.system.toString
    fixture.vmProperty("frontend", "idea.config.path") shouldBe fixture.client.config.toString
    fixture.vmProperty("frontend", "idea.log.path") shouldBe fixture.client.log.toString
    fixture.vmProperty("frontend", "idea.properties.file") shouldBe (fixture.configs / "idea_client.properties").toString
    vmOptions should include("-Dshared.marker=retained")
    vmOptions should not include fixture.backend.system.toString
    vmOptions should not include fixture.backend.config.toString
    (frontend \ "log_file" \ "@path").text shouldBe fixture.client.log.resolve("idea.log").toString
    fixture.env("frontend", "ENV") shouldBe Some("value & more")
  }

  test("frontend configuration honors the SDK-declared entry point, bootstrap classpath and VM defaults") {
    val fixture = generate(splitOptions, canonicalMetadata = true)
    val frontend = fixture.configuration("frontend")
    fixture.option(frontend, "MAIN_CLASS_NAME") shouldBe "sdk.ClientMain"
    val options = fixture.option(frontend, "VM_PARAMETERS")
    options should include("metadata-loader.jar")
    options should not include "platform-loader.jar"
    options should include("-Dclient.metadata=from.sdk")
    options should include("-Dintellij.platform.root.module=sdk.frontend")
    fixture.option(fixture.configuration("backend"), "VM_PARAMETERS") should not include "-Dclient.metadata=from.sdk"
  }

  test("fallback frontend defaults replace builder host defaults on the frontend only") {
    val fixture = generate(splitOptions)
    fixture.vmProperty("frontend", "idea.initially.ask.config") shouldBe "never"
    fixture.vmProperty("frontend", "intellij.platform.full.ide.product.code") shouldBe "IU"
    fixture.vmProperty("backend", "idea.initially.ask.config") shouldBe "true"
    fixture.option(fixture.configuration("backend"), "VM_PARAMETERS") should not include "full.ide.product.code"
  }

  test("consumer VM options override fallback frontend defaults") {
    val fixture = generate(splitOptions, extraVmOptions = Seq("-Didea.initially.ask.config=true"))
    fixture.vmProperty("frontend", "idea.initially.ask.config") shouldBe "true"
  }

  // Frontend plugins

  test("frontend loads the development plugin from plugin.path") {
    val fixture = generate(splitOptions)
    fixture.vmProperty("frontend", "plugin.path") shouldBe fixture.artifact.toString
    fixture.clientProperties.getProperty("plugin.path") shouldBe fixture.artifact.toString
  }

  test("frontend installs plugins in its own config even when shared VM options select backend plugins") {
    val fixture = generate(splitOptions, extraVmOptions = Seq("-Didea.plugins.path=backend-only"))
    fixture.vmProperty("frontend", "idea.plugins.path") shouldBe fixture.client.config.resolve("plugins").toString
    fixture.vmProperty("backend", "idea.plugins.path") shouldBe "backend-only"
    fixture.clientProperties.getProperty("idea.plugins.path") shouldBe fixture.client.config.resolve("plugins").toString
  }

  test("frontend plugin directory follows the legacy client config when managed paths are absent") {
    val fixture = generate(splitOptions, managedClientDirectories = false)
    fixture.vmProperty("frontend", "idea.plugins.path") shouldBe (fixture.root / "home" / "config_client" / "plugins").toString
  }

  test("frontend loads declared external plugin dependencies without discovering unrelated backend plugins") {
    val fixture = generate(splitOptions, includePluginDependencies = true)
    fixture.vmProperty("backend", "idea.plugins.path") shouldBe (fixture.sdk / "custom-plugins").toString
    val expected = Seq(fixture.artifact, fixture.declaredPlugin, fixture.transitivePlugin).mkString(File.pathSeparator)
    fixture.vmProperty("frontend", "plugin.path") shouldBe expected
    fixture.clientProperties.getProperty("plugin.path") shouldBe expected
    fixture.vmProperty("backend", "plugin.path") shouldBe fixture.artifact.toString
  }

  test("frontend retains an explicit plugin path alongside declared dependencies") {
    val fixture = generate(splitOptions, includePluginDependencies = true,
      extraVmOptions = Seq("-Dplugin.path=custom plugin path"))
    fixture.vmProperty("frontend", "plugin.path") shouldBe
      Seq("custom plugin path", fixture.declaredPlugin.toString, fixture.transitivePlugin.toString).mkString(File.pathSeparator)
  }

  // Embedded launch fallback

  test("older SDKs keep their embedded split launch when standalone connections are unavailable") {
    val fixture = generate(splitOptions, namespaced = false)
    assertEmbeddedSplitLaunch(fixture)
    val config = fixture.configuration("split mode")
    fixture.option(config, "MAIN_CLASS_NAME") shouldBe "com.intellij.idea.Main"
    fixture.option(config, "VM_PARAMETERS") should include("-Drdct.embedded.client.debug.port=7777")
    fixture.env("split mode", "JETBRAINS_CLIENT_JDK") should not be empty
    fixture.clientProperties.getProperty("idea.plugins.path") shouldBe fixture.client.config.resolve("plugins").toString
    fixture.vmProperty("split mode", "idea.plugins.path") shouldBe (fixture.sdk / "custom-plugins").toString
  }

  test("unreadable frontend metadata falls back to the embedded split launch") {
    val fixture = generate(splitOptions.copy(generateDefaultRunConfig = true), metadataAvailable = false)
    fixture.configs.listFiles().map(_.getName).sorted.toSeq shouldBe
      Seq("idea_client.properties", "plugin & tools (split mode).xml", "plugin & tools.xml")
    assertEmbeddedSplitLaunch(fixture)
  }

  test("platforms without a known frontend product fall back to the embedded split launch") {
    // The SDK fixture has only IDEA's frontend product, as an MPS SDK would have none.
    assertEmbeddedSplitLaunch(generate(splitOptions, platform = IntelliJPlatform.PyCharm))
  }

  test("SDKs whose connection module JAR is missing fall back to the embedded split launch") {
    assertEmbeddedSplitLaunch(generate(splitOptions, adjustSdk = sdk => IO.delete(sdk / "lib" / "connection.jar")))
  }

  test("falling back to the embedded launch removes standalone configurations generated for an earlier SDK") {
    val fixture = generate(splitOptions, namespaced = false, previousConfigurations = Seq("backend", "frontend"))
    fixture.configs.listFiles().map(_.getName).sorted.toSeq shouldBe Seq("idea_client.properties", "plugin & tools (split mode).xml")
  }

  private def assertEmbeddedSplitLaunch(fixture: Fixture): Unit = {
    val config = fixture.configuration("split mode")
    (config \ "@type").text shouldBe "Application"
    fixture.option(config, "PROGRAM_PARAMETERS").trim shouldBe "splitMode"
    fixture.env("split mode", "JETBRAINS_CLIENT_PROPERTIES") shouldBe Some((fixture.configs / "idea_client.properties").toString)
    (fixture.configs / "plugin & tools (backend).xml").exists() shouldBe false
    (fixture.configs / "plugin & tools (frontend).xml").exists() shouldBe false
  }

  private final class Fixture(val root: File, val backend: RuntimeDirectories, val client: RuntimeDirectories) {
    val sdk: File = root / "SDK with spaces & symbols"
    val configs: File = root / ".idea" / "runConfigurations"
    val artifact: File = root / "plugin artifact"
    val declaredPlugin: File = sdk / "custom-plugins" / "declared plugin"
    val transitivePlugin: File = sdk / "custom-plugins" / "transitive plugin"
    val bundledPlugin: File = sdk / "plugins" / "bundled plugin"
    val unrelatedPlugin: File = sdk / "custom-plugins" / "unrelated plugin"
    def configuration(suffix: String): Node = (XML.loadFile(configs / s"plugin & tools ($suffix).xml") \ "configuration").head
    def option(config: Node, name: String): String =
      (config \ "option").find(node => (node \ "@name").text == name).get.attribute("value").get.text
    def env(suffix: String, name: String): Option[String] =
      (configuration(suffix) \ "envs" \ "env").find(node => (node \ "@name").text == name).map(node => (node \ "@value").text)
    /** The last value of a system property, as the JVM sees it. */
    def vmProperty(suffix: String, key: String): String =
      vmArguments(suffix).reverseIterator.collectFirst { case argument if argument.startsWith(s"-D$key=") =>
        argument.stripPrefix(s"-D$key=")
      }.get
    /** Splits VM parameters as IntelliJ's `ParametersListUtil` does: grouping quotes and `\"` escapes. */
    def vmArguments(suffix: String): Seq[String] = {
      val text = option(configuration(suffix), "VM_PARAMETERS")
      val arguments = Vector.newBuilder[String]
      val current = new StringBuilder
      var (inQuotes, started, index) = (false, false, 0)
      while (index < text.length) {
        text(index) match {
          case '\\' if text.startsWith("\"", index + 1) => current += '"'; started = true; index += 1
          case '"' => inQuotes = !inQuotes; started = true
          case c if c.isWhitespace && !inQuotes =>
            if (started) arguments += current.result()
            current.clear(); started = false
          case c => current += c; started = true
        }
        index += 1
      }
      if (started) arguments += current.result()
      arguments.result()
    }
    def clientProperties: Properties = {
      val properties = new Properties()
      properties.load(new java.io.StringReader(IO.read(configs / "idea_client.properties")))
      properties
    }
  }

  private def generate(
    options: IdeaConfigBuildingOptions,
    sdkAvailable: Boolean = true,
    metadataAvailable: Boolean = true,
    namespaced: Boolean = true,
    canonicalMetadata: Boolean = false,
    includePluginDependencies: Boolean = false,
    extraVmOptions: Seq[String] = Nil,
    managedClientDirectories: Boolean = true,
    previousConfigurations: Seq[String] = Nil,
    adjustSdk: File => Unit = _ => (),
    platform: IntelliJPlatform = IntelliJPlatform.Idea,
  ): Fixture = {
    val root = newTmpDir.toFile / "paths with spaces & symbols"
    val sdk = root / "SDK with spaces & symbols"
    if (sdkAvailable) {
      if (metadataAvailable) SplitModeTestSdk.create(sdk, namespaced)
      IO.write(JbrInstaller.getJbrHome(sdk.toPath).resolve("release").toFile, "JAVA_VERSION=\"17.0.1\"\n")
      if (canonicalMetadata) {
        IO.touch(sdk / "lib" / "metadata-loader.jar")
        IO.write(sdk / "bin" / "client.vmoptions", "-Dclient.metadata=from.sdk\n")
        val info = ProductInfoParser.parse(sdk / "product-info.json")
        val command = CustomCommandLaunchData(Seq("thinClient"), mainClass = Some("sdk.ClientMain"),
          bootClassPathJarNames = Some(Seq("metadata-loader.jar")), vmOptionsFilePath = Some("bin/client.vmoptions"),
          additionalJvmArguments = Some(Seq("-Didea.platform.prefix=JetBrainsClient",
            "-Dintellij.platform.root.module=sdk.frontend", "-Dintellij.platform.product.mode=frontend")))
        IO.write(sdk / "product-info.json", ProductInfoParser.toJsonString(info.copy(
          launch = info.launch.map(_.copy(customCommands = Seq(command))))))
      }
      adjustSdk(sdk)
    }
    def directories(prefix: String): RuntimeDirectories = RuntimeDirectories(
      (root / s"$prefix system").toPath, (root / s"$prefix config").toPath, (root / s"$prefix logs").toPath)
    val fixture = new Fixture(root, directories("backend"), directories("frontend"))
    previousConfigurations.foreach(suffix => IO.write(fixture.configs / s"plugin & tools ($suffix).xml", "previous"))
    val dependencies = if (includePluginDependencies) {
      Seq(fixture.declaredPlugin, fixture.transitivePlugin, fixture.bundledPlugin, fixture.unrelatedPlugin)
        .foreach(IO.createDirectory)
      Seq(fixture.declaredPlugin, fixture.transitivePlugin, fixture.bundledPlugin, fixture.declaredPlugin)
    } else Nil
    val provider = new ProductInfoExtraDataProvider {
      override def vmOptionsAll: Seq[String] = Seq("-Didea.paths.selector=ProductionProfile")
      override def bootClasspathJars: Seq[File] = Seq(sdk / "lib" / "product-backend.jar")
      override def productModulesJars: Seq[File] = fail("Unused")
      override def testFrameworkJars: Seq[File] = fail("Unused")
    }
    val vmBuilder = IntellijVMOptionsBuilder(platform, provider,
      fixture.artifact.toPath, (root / "home").toPath, sdk.toPath,
      devRuntimeDirectories = Some(fixture.backend))
    val vmOptions = CustomIntellijVMOptions(debugInfo = None,
      extraOptions = Seq("-Dshared.marker=retained", "-Didea.required.plugins.id=custom.required") ++ extraVmOptions)
    new IdeaConfigBuilder("plugin & tools", root / "home", sdk, root / ".idea", Nil, Nil, Nil,
      vmOptions, vmOptions, vmBuilder, provider, options.copy(ideaRunEnv = Map("ENV" -> "value & more") ++ options.ideaRunEnv),
      clientRuntimeDirectories = if (managedClientDirectories) Some(fixture.client) else None,
      clientPluginRoots = dependencies).build()
    fixture
  }
}

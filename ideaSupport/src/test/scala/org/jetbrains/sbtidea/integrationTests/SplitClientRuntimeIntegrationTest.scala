package org.jetbrains.sbtidea.integrationTests

import org.jetbrains.sbtidea.{CheckoutRuntimeDirectories, IntelliJPlatform}
import org.jetbrains.sbtidea.Keys.String2Plugin
import org.jetbrains.sbtidea.download.api.IdeInstallationProcessContext
import org.jetbrains.sbtidea.download.plugin.LocalPluginRegistry
import org.jetbrains.sbtidea.productInfo.{ProductInfoParser, ProductInfoExtraDataProvider}
import org.jetbrains.sbtidea.testUtils.SbtProjectFilesUtils.{IoMode, runProcess, runSbtProcess}
import org.scalatest.matchers.should.Matchers
import sbt.{File, IO, fileToRichFile}

import java.io.File.pathSeparator
import java.nio.file.{Files, Paths}
import java.util.Properties
import java.util.regex.{Matcher, Pattern}
import scala.xml.{Node, XML}

class SplitClientRuntimeIntegrationTest extends SbtIdeaPluginIntegrationTestBase with Matchers {
  test("split frontend loads isolated, shared and overridden paths from generated configuration") {
    // Reuse the normal SDK fixture, but keep every runtime created by this probe temporary.
    val prepared = runUpdateIntellijCommandInTemporaryProject("simple-with-plugin")
    val project = prepared.projectDir
    // Plain dependency projects have no intellijPluginJars task and must not break split generation.
    val build = project / "build.sbt"
    IO.write(build, IO.read(build).replace(".enablePlugins(SbtIdeaPlugin)", ".enablePlugins(SbtIdeaPlugin).dependsOn(plain)") +
      "\nlazy val plain = project.in(file(\"plain\"))\n")
    val sdk = prepared.intellijSdkRoot
    val home = newTmpDir.toFile / "plugin home with spaces"
    val info = ProductInfoParser.parse(sdk / "product-info.json")
    val plugins = new LocalPluginRegistry(new IdeInstallationProcessContext(sdk.toPath, newTmpDir))
    val scalaPlugin = plugins.getInstalledPluginRoot("org.intellij.scala".toPlugin).toFile
    val standalone = ProductInfoExtraDataProvider.frontendLaunch(sdk, IntelliJPlatform.Idea).toOption.get.supportsDirectConnection
    val isolated = CheckoutRuntimeDirectories(home.toPath, project).devClient(s"${info.productCode}-${info.buildNumber}")
    val explicitSystem = home / "explicit client system"
    val explicitConfig = home / "explicit client config"
    val cases = Seq(
      ("isolated", false, None, None, isolated.system.toFile, isolated.config.toFile),
      ("shared", true, None, None, home / "runtime" / "system-client-shared", home / "runtime" / "config-client-shared"),
      ("shared with explicit system", true, Some(explicitSystem), None, explicitSystem, home / "runtime" / "config-client-shared"),
      ("explicit config", false, None, Some(explicitConfig), isolated.system.toFile, explicitConfig),
    )

    cases.foreach { case (label, shared, overrideSystem, overrideConfig, expectedSystem, expectedConfig) =>
      withClue(s"$label: ") {
        IO.write(project / "extra.sbt", s"""
          |import org.jetbrains.sbtidea.Keys._
          |Global / onLoad := identity
          |name := "root"
          |ThisBuild / scalaVersion := "2.12.21"
          |ThisBuild / intellijPluginDirectory := file(${quote(home)})
          |ThisBuild / intellijBaseDirectory := file(${quote(sdk)})
          |customIntellijVMOptions := customIntellijVMOptions.value.withExtraOption("-Dfrontend.builder.marker=retained")
          |ThisBuild / intellijDevUseSharedDirectories := $shared
          |ideaConfigOptions := IdeaConfigBuildingOptions(generateDefaultRunConfig = false,
          |  generateJUnitTemplate = false, generateRunConfigForSplitMode = true)
          |${overrideSystem.map(path => s"ThisBuild / intellijDevClientSystemDir := file(${quote(path)})").getOrElse("")}
          |${overrideConfig.map(path => s"ThisBuild / intellijDevClientConfigDir := file(${quote(path)})").getOrElse("")}
          |""".stripMargin)
        runSbtProcess(Seq("createIDEARunConfiguration"), project)

        val configs = project / ".idea" / "runConfigurations"
        val xml = XML.loadFile(configs / (if (standalone) "root (frontend).xml" else "root (split mode).xml"))
        val clientProperties = configs / "idea_client.properties"
        val jre = option(xml, "ALTERNATIVE_JRE_PATH")
        val java = (new File(jre) / "bin" / "java").getAbsolutePath
        val classes = Paths.get(classOf[SplitClientPathProbe].getProtectionDomain.getCodeSource.getLocation.toURI).toFile

        if (standalone) assertFrontendBootstraps(xml, java, classes, project, info.buildNumber)
        else {
          val environment = (xml \\ "env").map(node => (node \ "@name").text -> (node \ "@value").text).toMap
          new File(environment("JETBRAINS_CLIENT_PROPERTIES")).getCanonicalFile shouldBe clientProperties.getCanonicalFile
          environment("JETBRAINS_CLIENT_JDK") shouldBe jre
          (configs / "root (frontend).xml").exists() shouldBe false
        }

        // Check the generated client properties against the real PathManager in a separate JVM.
        // A complete graphical frontend/backend connection is separate.
        val output = project / "client-observed.properties"
        val classpath = Seq(classes, sdk / "lib" / "*").map(_.getAbsolutePath).mkString(pathSeparator)
        runProcess(Seq(java, "-Djava.awt.headless=true", s"-Didea.home.path=${sdk.getAbsolutePath}",
          s"-Duser.home=${newTmpDir}", s"-Didea.properties.file=${clientProperties.getAbsolutePath}",
          "-cp", classpath, classOf[SplitClientPathProbe].getName, output.getAbsolutePath), project)
        val observed = readProperties(output)
        val generated = readProperties(clientProperties)
        Seq("idea.system.path", "idea.config.path", "idea.log.path", "idea.plugins.path", "idea.project.path",
          "plugin.path").foreach { key =>
          observed.getProperty(key) shouldBe generated.getProperty(key)
        }
        Seq("idea.system.path" -> expectedSystem, "idea.config.path" -> expectedConfig,
          "idea.log.path" -> (expectedSystem / "log"), "idea.plugins.path" -> (expectedConfig / "plugins"),
          "idea.project.path" -> (expectedConfig / "projects"),
          "resolved.system" -> expectedSystem, "resolved.config" -> expectedConfig,
          "resolved.log" -> (expectedSystem / "log"), "resolved.plugins" -> (expectedConfig / "plugins")).foreach {
          case (key, path) => new File(observed.getProperty(key)).getCanonicalFile shouldBe path.getCanonicalFile
        }
        val explicitPlugins = observed.getProperty("plugin.path").split(Pattern.quote(pathSeparator))
          .map(path => new File(path).getCanonicalFile).toSeq
        explicitPlugins should contain(scalaPlugin.getCanonicalFile)
        explicitPlugins should not contain (sdk / "custom-plugins").getCanonicalFile

        // Frontend selection must remain separate from the backend, including shared mode.
        val backendVmOptions = option(if (standalone) XML.loadFile(configs / "root (backend).xml") else xml, "VM_PARAMETERS")
        backendVmOptions should not include expectedSystem.getAbsolutePath
        backendVmOptions should include("-Dfrontend.builder.marker=retained")
      }
    }
  }

  /** Lets the real JVM parse the generated frontend launch options and bootstrap the SDK's runtime loader. */
  private def assertFrontendBootstraps(xml: Node, java: String, classes: File, project: File, buildNumber: String): Unit = {
    val vmOptions = option(xml, "VM_PARAMETERS")
    // --version exits before a graphical client is started, and before product loading.
    runJava(java, project / "frontend.args", vmOptions, option(xml, "MAIN_CLASS_NAME"), "--version") should include(buildNumber)
    // Exercise product loading separately with the SDK's real strategy.
    // In particular, newer SDKs need the compact runtime repository's frontend plugin headers.
    // The classpath is quoted only when it contains whitespace.
    val probeOptions = vmOptions.replaceFirst("-cp (\"?)",
      Matcher.quoteReplacement("-cp ") + "$1" +
        Matcher.quoteReplacement(classes.getAbsolutePath + pathSeparator))
    runJava(java, project / "frontend-bootstrap.args", probeOptions, classOf[SplitFrontendBootstrapProbe].getName) should
      include("Loaded frontend product")
  }

  /** Runs `java` with an argument file, as IDEA does for long command lines, and returns its output. */
  private def runJava(java: String, argumentFile: File, vmOptions: String, arguments: String*): String = {
    IO.write(argumentFile, (vmOptions.replace("\\", "\\\\") +: arguments).mkString("", "\n", "\n"))
    runProcess(Seq(java, "@" + argumentFile.getAbsolutePath), argumentFile.getParentFile,
      ioMode = IoMode.PrintAndCollectOutput).outputLines.get.mkString("\n")
  }

  private def option(xml: Node, name: String): String =
    ((xml \\ "option").find(node => (node \ "@name").text == name).get \ "@value").text

  private def readProperties(file: File): Properties = {
    val properties = new Properties
    val in = Files.newInputStream(file.toPath)
    try properties.load(in) finally in.close()
    properties
  }

  private def quote(file: File): String =
    "\"" + file.getAbsolutePath.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

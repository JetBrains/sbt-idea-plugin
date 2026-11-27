package org.jetbrains.sbtidea.integrationTests

import org.jetbrains.sbtidea.{CheckoutRuntimeDirectories, IntelliJPlatform, JbrPlatform}
import org.jetbrains.sbtidea.productInfo.{OS, ProductInfoExtraDataProviderImpl, ProductInfoParser}
import org.jetbrains.sbtidea.runIdea.{CustomIntellijVMOptions, IntellijAwareRunner, IntellijVMOptionsBuilder}
import org.jetbrains.sbtidea.testUtils.SbtProjectFilesUtils.runProcess
import org.scalatest.matchers.should.Matchers
import sbt.{File, fileToRichFile}

import java.nio.file.Files
import java.util.Properties

class WelcomeProjectIntegrationTest extends SbtIdeaPluginIntegrationTestBase with Matchers {
  override protected val commonIntellijBuild: String = "263.8311.30"
  private lazy val sdk = runUpdateIntellijCommand("welcome-project")
  private lazy val productInfo = ProductInfoParser.parse(sdk / "product-info.json")
  private lazy val provider = new ProductInfoExtraDataProviderImpl(sdk, productInfo, productInfo.launchFor(JbrPlatform.auto))
  private lazy val jbr = IntellijAwareRunner.getBundledJRE(sdk.toPath).getOrElse(fail(s"Missing SDK JBR in $sdk")).root
  private def executable(name: String): String = jbr.resolve("bin").resolve(
    if (OS.current == OS.Windows) s"$name.exe" else name).toString

  private lazy val probeClasses: File = {
    val root = newTmpDir.toFile
    val source = root / "WelcomeProjectProbe.java"
    val input = getClass.getResourceAsStream("/integrationTests/WelcomeProjectProbe.java")
    try Files.copy(input, source.toPath) finally input.close()
    runProcess(Seq(executable("javac"), "-cp", (sdk / "lib" / "*").getPath,
      "-d", root.getPath, source.getPath), root)
    root
  }

  test("the SDK reproduces home-directory creation without the welcome project default") {
    assertWelcomeProject(mode = "sdk-default")
  }

  test("a fresh development welcome project stays inside its isolated config") {
    assertWelcomeProject(mode = "isolated")
  }

  test("a shared development config also shares its welcome project directory") {
    assertWelcomeProject(mode = "shared")
  }

  test("an explicit development config determines the real welcome project directory") {
    assertWelcomeProject(mode = "config-override")
  }

  test("an explicit project path overrides the default used by the real SDK") {
    assertWelcomeProject(mode = "project-override")
  }

  test("unit-test flags alone do not prevent the SDK from creating the welcome project in the home directory") {
    assertWelcomeProject(mode = "sdk-default", forTests = true)
  }

  test("a test welcome project stays inside its isolated test config") {
    assertWelcomeProject(mode = "isolated", forTests = true)
  }

  test("an explicit test config determines the real welcome project directory") {
    assertWelcomeProject(mode = "config-override", forTests = true)
  }

  test("an explicit test project path overrides the default used by the real SDK") {
    assertWelcomeProject(mode = "project-override", forTests = true)
  }

  private def assertWelcomeProject(mode: String, forTests: Boolean = false): Unit = {
    val root = newTmpDir.toFile
    val home = root / "temporary user home"
    val pluginHome = home / ".ScalaPluginIU"
    val resolver = CheckoutRuntimeDirectories(pluginHome.toPath, root)
    val buildId = s"${productInfo.productCode}-${productInfo.buildNumber}"
    val isolated = if (forTests) resolver.tests(buildId) else resolver.dev(buildId)
    val directories = mode match {
      case "shared" => resolver.sharedDev
      case "config-override" => isolated.copy(config = (pluginHome / "explicit config with spaces").toPath)
      case _ => isolated
    }
    val explicitProjects = pluginHome / "explicit projects with spaces"
    val custom = Seq("-Djava.awt.headless=true", s"-Didea.home.path=$sdk", s"-Duser.home=$home") ++
      (if (forTests) Seq("-Didea.is.unit.test=true") else Nil) ++
      (if (mode == "project-override") Seq(s"-Didea.project.path=$explicitProjects") else Nil)
    val builder = new IntellijVMOptionsBuilder(IntelliJPlatform.Idea, provider, (root / "plugin").toPath,
      pluginHome.toPath, sdk.toPath,
      testRuntimeDirectories = if (forTests) Some(directories) else None,
      devRuntimeDirectories = if (forTests) None else Some(directories))
    val generated = builder.build(CustomIntellijVMOptions(debugInfo = None, extraOptions = custom),
      forTests = forTests, quoteValues = false)
    assert(!pluginHome.exists(), "Generating options must not create runtime or project directories")
    val options = if (mode == "sdk-default") generated.filterNot(_.startsWith("-Didea.project.path=")) else generated
    val output = root / "observed.properties"
    val classpath = Seq(probeClasses, sdk / "lib" / "*").map(_.getAbsolutePath).mkString(java.io.File.pathSeparator)
    // Both the platform's cached project base and its directory-creation side effects must be fresh.
    runProcess(Seq(executable("java")) ++ options ++ Seq("-cp", classpath,
      "WelcomeProjectProbe", output.getPath), root, envVars = Map(
      "APPDATA" -> (home / "AppData" / "Roaming").getPath,
      "LOCALAPPDATA" -> (home / "AppData" / "Local").getPath,
      "XDG_CONFIG_HOME" -> (home / ".config").getPath))
    val observed = new Properties
    val input = Files.newInputStream(output.toPath)
    try observed.load(input) finally input.close()
    val expectedBase = mode match {
      case "sdk-default" => home / "IdeaProjects"
      case "project-override" => explicitProjects
      case _ => directories.config.resolve("projects").toFile
    }
    new File(observed.getProperty("project")).getCanonicalFile shouldBe (expectedBase / "IdeaHome").getCanonicalFile
    observed.getProperty("created") shouldBe "true"
    observed.getProperty("home.projects.created") shouldBe (mode == "sdk-default").toString
  }
}

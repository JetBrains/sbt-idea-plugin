package org.jetbrains.sbtidea.integrationTests

import org.jetbrains.sbtidea.{CheckoutRuntimeDirectories, IdeaConfigBuildingOptions, IntelliJPlatform, JbrPlatform, JvmArgumentTestData}
import org.jetbrains.sbtidea.jvmargs.{JvmArgumentSerialization, ParsedJvmArgument}
import org.jetbrains.sbtidea.productInfo.{ProductInfoExtraDataProvider, OS, ProductInfoExtraDataProviderImpl, ProductInfoParser}
import org.jetbrains.sbtidea.runIdea.{CustomIntellijVMOptions, IntellijAwareRunner, IntellijVMOptionsBuilder}
import org.jetbrains.sbtidea.tasks.IdeaConfigBuilder
import org.jetbrains.sbtidea.testUtils.SbtProjectFilesUtils.{runProcess, runSbtProcess}
import org.scalatest.matchers.should.Matchers
import sbt.{File, IO, fileToRichFile}

import java.nio.file.Files
import java.util.Properties
import scala.xml.XML

class WelcomeProjectIntegrationTest extends SbtIdeaPluginIntegrationTestBase with Matchers {
  override protected val commonIntellijBuild: String = "263.8311.30"
  private lazy val prepared = runUpdateIntellijCommandInTemporaryProject("welcome-project")
  private lazy val sdk = prepared.intellijSdkRoot
  private lazy val productInfo = ProductInfoParser.parse(sdk / "product-info.json")
  private lazy val provider = new ProductInfoExtraDataProviderImpl(sdk, productInfo, productInfo.launchFor(JbrPlatform.auto))
  private lazy val jbr = IntellijAwareRunner.getBundledJRE(sdk.toPath).getOrElse(fail(s"Missing SDK JBR in $sdk")).root
  private def executable(name: String): String = jbr.resolve("bin").resolve(
    if (OS.current == OS.Windows) s"$name.exe" else name).toString
  private lazy val supportsUtf8ArgumentFiles =
    JvmArgumentTestData.supportsUtf8ArgumentFiles(executable("java"), prepared.projectDir)
  private lazy val unicodeSuffix = if (supportsUtf8ArgumentFiles) " Ω" else ""

  private lazy val probeClasses: File = {
    val root = newTmpDir.toFile / s"classes & 'quotes'$unicodeSuffix"
    IO.createDirectory(root)
    val sources = Seq("WelcomeProjectProbe.java", "WelcomeProjectLaunchProbe.java").map { name =>
      val source = root / name
      val input = getClass.getResourceAsStream(s"/integrationTests/$name")
      try Files.copy(input, source.toPath) finally input.close()
      source
    }
    runProcess(Seq(executable("javac"), "-cp", (sdk / "lib" / "*").getPath,
      "-d", root.getPath) ++ sources.map(_.getPath), root)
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

  test("a quoted legacy config works in direct sbt development options") {
    assertQuotedLegacyConfig(forTests = false, generatedConfiguration = false)
  }

  test("a quoted legacy config works in direct sbt test options") {
    assertQuotedLegacyConfig(forTests = true, generatedConfiguration = false)
  }

  test("a quoted legacy config works after IDEA parses the generated Application XML") {
    assertQuotedLegacyConfig(forTests = false, generatedConfiguration = true)
  }

  test("a quoted legacy config works through the generated JUnit XML and Java argument file") {
    assertQuotedLegacyConfig(forTests = true, generatedConfiguration = true)
  }

  test("additional Application configurations preserve literal arguments after SDK parsing") {
    assertQuotedLegacyConfig(forTests = false, generatedConfiguration = true, configurationKind = "additional")
  }

  test("split backend configurations preserve literal arguments and keep client properties unquoted") {
    assertQuotedLegacyConfig(forTests = false, generatedConfiguration = true, configurationKind = "split")
  }

  test("IDEA's pinned parser exactly reverses complete-argument serialization") {
    val root = newTmpDir.toFile
    val corpus = Seq("", " ", "\tline\nnext\r", "single'quotes'", "|pipe|", "&quot; \u03a9") ++
      (0 to 4).flatMap { count =>
        val slashes = "\\" * count
        Seq("plain" + slashes, "with spaces" + slashes, "before" + slashes + "\"after",
          slashes + "\"", "\"with space" + slashes + "\"")
      }
    val input = root / "parameters.txt"
    val output = root / "parsed.properties"
    IO.write(input,
      JvmArgumentSerialization.intellijRunConfigurationArguments(ParsedJvmArgument.literals(corpus)))
    val classpath = Seq(probeClasses, sdk / "lib" / "*").map(_.getPath).mkString(java.io.File.pathSeparator)
    runProcess(Seq(executable("java"), "-cp", classpath, "WelcomeProjectLaunchProbe", "--parse-only",
      input.getPath, output.getPath), root)
    JvmArgumentTestData.indexed(JvmArgumentTestData.read(output.toPath), "argument") shouldBe corpus
  }

  private def assertQuotedLegacyConfig(forTests: Boolean, generatedConfiguration: Boolean,
                                       configurationKind: String = "application"): Unit = {
    val root = newTmpDir.toFile
    val home = root / s"temporary user home & 'quotes'$unicodeSuffix"
    val pluginHome = home / ".ScalaPluginIU"
    val config = pluginHome / "explicit config with spaces & ampersands"
    val builder = new IntellijVMOptionsBuilder(IntelliJPlatform.Idea, provider, (root / "plugin").toPath,
      pluginHome.toPath, sdk.toPath)
    val literalArguments = JvmArgumentTestData.arguments.filter(argument =>
      supportsUtf8ArgumentFiles || argument.forall(_ <= '\u007f')) ++
      (if (generatedConfiguration) Seq(JvmArgumentTestData.controlArgument) else Nil)
    val additionalArguments = if (configurationKind == "additional") Seq("-Dprobe.repeat=additional") else Nil
    val expectedArguments = literalArguments ++ additionalArguments
    val custom = Seq("-Djava.awt.headless=true", "-Didea.config.path=\"" + config + "\"") ++
      (if (forTests) Seq("-Didea.is.unit.test=true") else Nil) ++ literalArguments
    val vmOptions = CustomIntellijVMOptions(debugInfo = None, extraOptions = custom)
    val classpathEntries = Seq(probeClasses, sdk / "lib" / "*").map(_.getAbsolutePath)
    val classpath = classpathEntries.mkString(java.io.File.pathSeparator)
    val output = root / "observed.properties"
    val runtimeOptions = Seq(s"-Didea.home.path=$sdk", s"-Duser.home=$home")
    val environment = Map(
      "APPDATA" -> (home / "AppData" / "Roaming").getPath,
      "LOCALAPPDATA" -> (home / "AppData" / "Local").getPath,
      "XDG_CONFIG_HOME" -> (home / ".config").getPath)
    if (generatedConfiguration) {
      val dotIdea = root / s"IDEA & 'quotes'$unicodeSuffix"
      val probeProvider = new ProductInfoExtraDataProvider {
        override def vmOptionsAll: Seq[String] = provider.vmOptionsAll
        override def bootClasspathJars: Seq[File] = classpathEntries.map(new File(_))
        override def productModulesJars: Seq[File] = provider.productModulesJars
        override def testFrameworkJars: Seq[File] = provider.testFrameworkJars
      }
      val environmentValue = "space & < > \" ' \tline\nnext"
      new IdeaConfigBuilder("quoted-config-probe", pluginHome, sdk, dotIdea, Nil, Nil, classpathEntries,
        vmOptions, vmOptions, builder, probeProvider, IdeaConfigBuildingOptions(
          generateDefaultRunConfig = !forTests,
          additionalRunConfigs = if (configurationKind == "additional") Seq(
            IdeaConfigBuildingOptions.AdditionalRunConfigData(" (extra)", additionalArguments)) else Nil,
          generateRunConfigForSplitMode = configurationKind == "split", generateJUnitTemplate = forTests,
          ideaRunEnv = Map("PROBE" -> environmentValue), ideaTestEnv = Map("PROBE" -> environmentValue))).build()
      val name = if (forTests) "_template__of_JUnit.xml" else configurationKind match {
        case "additional" => "quoted-config-probe (extra).xml"
        // SDKs with standalone split support generate a Compound; their backend is a separate Application.
        case "split" => Seq("quoted-config-probe (backend).xml", "quoted-config-probe (split mode).xml")
          .find(file => (dotIdea / "runConfigurations" / file).isFile).get
        case _ => "quoted-config-probe.xml"
      }
      val xml = XML.loadFile(dotIdea / "runConfigurations" / name)
      (xml \\ "env").find(node => (node \ "@name").text == "PROBE")
        .map(node => (node \ "@value").text) shouldBe Some(environmentValue)
      val jreOption = (xml \\ "option").find(node => (node \ "@name").text == "ALTERNATIVE_JRE_PATH").get
      (jreOption \ "@value").text shouldBe jbr.toString
      if (configurationKind == "split") {
        val client = new Properties
        // PathManager reads custom properties as UTF-8, rather than Properties.load(InputStream)'s Latin-1.
        val reader = Files.newBufferedReader((dotIdea / "runConfigurations" / "idea_client.properties").toPath)
        try client.load(reader) finally reader.close()
        client.getProperty("idea.config.path") shouldBe (pluginHome / "config_client").getPath
        client.getProperty("idea.project.path") shouldBe (pluginHome / "config_client" / "projects").getPath
      }
      val parameters = (xml \\ "option").find(node => (node \ "@name").text == "VM_PARAMETERS").get
      val optionsFile = root / "vm-options.txt"
      IO.write(optionsFile, (parameters \ "@value").text)
      assert(!pluginHome.exists(), "Generating configurations must not create runtime or project directories")
      val command = Seq(executable("java")) ++ runtimeOptions ++ Seq("-cp", classpath, "WelcomeProjectLaunchProbe",
        executable("java"), optionsFile.getPath, sdk.getPath, home.getPath, output.getPath)
      runProcess(command, root, envVars = environment)
      val parsed = JvmArgumentTestData.indexed(JvmArgumentTestData.read(new File(output.getPath + ".arguments").toPath), "argument")
      if (forTests) {
        parsed shouldBe Seq("-cp", "", "@" + (dotIdea / "runConfigurations" / "junit_template_argfile.txt").getAbsolutePath)
      } else {
        parsed shouldBe Seq(IntellijVMOptionsBuilder.PathClassLoaderOption, "-cp", classpath) ++
          builder.build(vmOptions, forTests = false, quoteValues = false) ++ additionalArguments ++
          (if (configurationKind != "split") Nil
          else if (name.contains("(backend)")) Seq("-Didea.required.plugins.id=com.jetbrains.remoteDevelopment")
          else Seq("-Drdct.embedded.client.debug.port=7777"))
      }
    } else {
      val options = builder.build(vmOptions, forTests = forTests, quoteValues = false)
      assert(!pluginHome.exists(), "Generating options must not create runtime or project directories")
      val forkProperties = new Properties
      Seq("javaHome" -> jbr.toString, "workingDirectory" -> root.getPath,
        "classpath" -> classpath, "output" -> output.getPath).foreach { case (key, value) =>
        forkProperties.setProperty(key, value)
      }
      val jvmOptions = options ++ runtimeOptions
      forkProperties.setProperty("option.count", jvmOptions.size.toString)
      jvmOptions.zipWithIndex.foreach { case (option, index) => forkProperties.setProperty(s"option.$index", option) }
      environment.foreach { case (key, value) => forkProperties.setProperty(s"env.$key", value) }
      val forkFile = root / "fork.properties"
      val stream = Files.newOutputStream(forkFile.toPath)
      try forkProperties.store(stream, "Raw JVM arguments for the consumer sbt fork") finally stream.close()
      // Use a fresh consumer sbt, rather than the older sbt library on this test's own classpath.
      runSbtProcess(Seq("probeQuotedVmOptions"), prepared.projectDir,
        vmOptions = Seq(s"-DwelcomeProjectForkProperties=$forkFile"))
    }
    val observed = new Properties
    val input = Files.newInputStream(output.toPath)
    try observed.load(input) finally input.close()
    JvmArgumentTestData.assertObserved(observed, expectedArguments)
    new File(observed.getProperty("resolved.config")).getCanonicalFile shouldBe config.getCanonicalFile
    new File(observed.getProperty("project")).getCanonicalFile shouldBe (config / "projects" / "IdeaHome").getCanonicalFile
    observed.getProperty("idea.properties.file") shouldBe (config / "idea.properties").getPath
    observed.getProperty("created") shouldBe "true"
    observed.getProperty("home.projects.created") shouldBe "false"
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

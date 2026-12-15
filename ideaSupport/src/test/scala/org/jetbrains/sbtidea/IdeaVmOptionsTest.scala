package org.jetbrains.sbtidea

import org.jetbrains.sbtidea.IntelliJPlatform.Idea
import org.jetbrains.sbtidea.productInfo.ProductInfoExtraDataProvider
import org.jetbrains.sbtidea.runIdea.CustomIntellijVMOptions.DebugInfo
import org.jetbrains.sbtidea.runIdea.{CustomIntellijVMOptions, IntellijVMOptionsBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.File
import java.nio.file.{Path, Paths}

class IdeaVmOptionsTest extends AnyFunSuite with Matchers with TmpDirUtils {

  private val extraVmOptions = Seq("-Dkey1=value", "-Dkey2=\"value\"")

  private val mockIntellijBaseDir: Path = Paths.get("test non-existent intellijDirectory")

  private val vmOptions = CustomIntellijVMOptions(
    xmx = Some(1024),
    xms = Some(128),
    debugInfo = Some(DebugInfo.Default),
    extraOptions = extraVmOptions
  )

  //noinspection NotImplementedCode
  private val mockProductInfoExtraDataProvider = new ProductInfoExtraDataProvider {
    override def vmOptionsAll: Seq[String] = Seq(
      """-Xms128m""",
      """-Xmx2048m""",
      """-Dkey1=value""",
      """-Dkey2="value"""",
      """-Dkey3=""""",
      "-Didea.paths.selector=IntelliJIdea2024.3",
    )

    override def bootClasspathJars: Seq[File] = ??? // shouldn't be used in the test

    override def productModulesJars: Seq[File] = ??? // shouldn't be used in the test

    override def testFrameworkJars: Seq[File] = ??? // shouldn't be used in the test
  }

  private val vmOptionsBuilder = new IntellijVMOptionsBuilder(
    platform = Idea,
    productInfoExtraDataProvider = mockProductInfoExtraDataProvider,
    pluginPath = Paths.get("foo bar"),
    ideaHome = Paths.get("bar baz"),
    intellijDirectory = mockIntellijBaseDir,
  )

  private val Q = "&quot;"

  private val mustBeQuoted = Seq(
    "plugin.path",
    "idea.config.path",
    "idea.plugins.path",
    "idea.system.path",
    "idea.properties.file",
  )

  test("paths are quoted in xml version") {
    val asSeq = vmOptionsBuilder.build(vmOptions, forTests = false, quoteValues = true)
    val quotedKeys = asSeq.filter(s => mustBeQuoted.exists(s.contains(_)))
    quotedKeys.size shouldBe mustBeQuoted.size
    quotedKeys.foreach { option =>
      option should endWith regex s"$Q-D.+$Q$$"
    }
  }

  test("paths are NOT quoted in SBT version") {
    val asSeq = vmOptionsBuilder.build(vmOptions, forTests = false, quoteValues = false)
    val quotedKeys = asSeq.filter(s => mustBeQuoted.exists(s.contains(_)))
    quotedKeys.size shouldBe mustBeQuoted.size
    quotedKeys.foreach { option =>
      option shouldNot endWith regex s"$Q-D.+$Q$$"
    }
  }

  test("development options normalize selected system/config/log paths") {
    assertRuntimeDirectories(purpose = "dev")
  }

  test("indexing options normalize selected system/config/log paths") {
    assertRuntimeDirectories(purpose = "build-index")
  }

  test("test options use resolved directories and retain unrelated options") {
    val dirs = IntellijTestRuntimeDirectories.RuntimeDirectories(
      Paths.get("custom system"), Paths.get("custom config"), Paths.get("custom system/log"))
    val pluginsPath = dirs.config.resolve("plugins")
    val builder = vmOptionsBuilder.copy(testRuntimeDirectories = Some(dirs))
    val withStalePaths = vmOptions.withExtraOptions(Seq(
      "-Didea.system.path=stale", "-Didea.config.path=stale", "-Didea.log.path=stale", "-Dother.option=kept"))
    val actual = builder.build(withStalePaths, forTests = true, quoteValues = false)
    actual should contain(s"-Didea.plugins.path=$pluginsPath")
    actual.filter(IntellijTestRuntimeDirectories.isIntellijDirectoryOption) shouldBe dirs.jvmOptions
    actual should contain("-Dother.option=kept")
    actual should contain("-Dkey1=value")
    actual.filterNot(isRuntimeOption) shouldBe
      vmOptionsBuilder.build(withStalePaths, forTests = true, quoteValues = false)
        .filterNot(isRuntimeOption)
    assertPropertiesDefaults(actual, dirs.config)
    builder.buildQuotedNoEscapeXml(withStalePaths, forTests = true) should contain("\"-Didea.system.path=custom system\"")
    builder.buildQuotedNoEscapeXml(withStalePaths, forTests = true) should contain(s""""-Didea.plugins.path=$pluginsPath"""")
    builder.build(withStalePaths, forTests = true, quoteValues = true) should contain("&quot;-Didea.config.path=custom config&quot;")
    builder.build(withStalePaths, forTests = true, quoteValues = true) should contain(s"&quot;-Didea.plugins.path=$pluginsPath&quot;")
    builder.buildQuotedNoEscapeXml(withStalePaths, forTests = true) should contain(
      s""""-Didea.properties.file=${dirs.config.resolve("idea.properties")}"""")
    builder.build(withStalePaths, forTests = true, quoteValues = true) should contain(
      s"&quot;-Didea.properties.file=${dirs.config.resolve("idea.properties")}&quot;")
    builder.build(vmOptions, forTests = false, quoteValues = false) shouldBe
      vmOptionsBuilder.build(vmOptions, forTests = false, quoteValues = false)
  }

  test("test plugin discovery follows the test config while development keeps SDK plugins") {
    vmOptionsBuilder.build(vmOptions, forTests = true, quoteValues = false) should contain(
      s"-Didea.plugins.path=${Paths.get("bar baz", "test-config", "plugins")}")
    vmOptionsBuilder.withCustomSystemAndConfigDir("custom").build(vmOptions, forTests = true, quoteValues = false) should contain(
      s"-Didea.plugins.path=${Paths.get("bar baz", "custom-config", "plugins")}")
    vmOptionsBuilder.build(vmOptions, forTests = false, quoteValues = false) should contain(
      s"-Didea.plugins.path=${mockIntellijBaseDir.resolve("custom-plugins")}")
  }

  test("legacy directory defaults and custom prefixes select their own properties files") {
    assertPropertiesDefaults(vmOptionsBuilder.build(vmOptions, forTests = false, quoteValues = false),
      Paths.get("bar baz", "config"))
    assertPropertiesDefaults(vmOptionsBuilder.build(vmOptions, forTests = true, quoteValues = false),
      Paths.get("bar baz", "test-config"))
    assertPropertiesDefaults(vmOptionsBuilder.withCustomSystemAndConfigDir("custom")
      .build(vmOptions, forTests = false, quoteValues = false), Paths.get("bar baz", "custom-config"))
  }

  test("the selector follows the normalized config path rather than the SDK or runtime purpose") {
    val config = Paths.get("shared config").toAbsolutePath.normalize()
    val directories = IntellijTestRuntimeDirectories.RuntimeDirectories(Paths.get("system"), config, Paths.get("log"))
    val builder = vmOptionsBuilder.withRuntimeDirectories(directories)
    val initial = builder.build(vmOptions, forTests = false, quoteValues = false)
    assertPropertiesDefaults(initial, config)
    val sameConfig = builder.copy(intellijDirectory = Paths.get("other SDK"), testRuntimeDirectories = Some(directories))
      .build(vmOptions, forTests = true, quoteValues = false)
    property(sameConfig, "idea.paths.selector") shouldBe property(initial, "idea.paths.selector")
    val alias = directories.copy(config = config.resolve("unused").resolve(".."))
    property(builder.withRuntimeDirectories(alias).build(vmOptions, forTests = false, quoteValues = false),
      "idea.paths.selector") shouldBe property(initial, "idea.paths.selector")
    val otherConfig = builder.withRuntimeDirectories(directories.copy(config = config.resolveSibling("other config")))
      .build(vmOptions, forTests = false, quoteValues = false)
    property(otherConfig, "idea.paths.selector") should not be property(initial, "idea.paths.selector")
  }

  test("explicit properties files and selectors override generated defaults") {
    val options = vmOptions.withExtraOptions(Seq(
      "-Didea.properties.file=/custom properties/idea.properties", "-Didea.paths.selector=MyExplicitProfile"))
    val actual = vmOptionsBuilder.build(options, forTests = false, quoteValues = false)
    property(actual, "idea.properties.file") shouldBe "/custom properties/idea.properties"
    property(actual, "idea.paths.selector") shouldBe "MyExplicitProfile"
    actual should not contain "-Didea.paths.selector=IntelliJIdea2024.3"
  }

  test("legacy custom config VM options also determine properties defaults") {
    val config = Paths.get("custom VM config")
    val actual = vmOptionsBuilder.build(vmOptions.withExtraOption(s"-Didea.config.path=$config"),
      forTests = false, quoteValues = false)
    assertPropertiesDefaults(actual, config)
  }

  test("quoted legacy development config overrides work in sbt and XML options") {
    assertQuotedLegacyConfig(forTests = false)
  }

  test("quoted legacy test config overrides work in sbt and JUnit options") {
    assertQuotedLegacyConfig(forTests = true)
  }

  test("sbt options preserve quoted SDK and custom values without XML escaping") {
    val options = vmOptions.withExtraOption("-Dcustom.value=\"quotes & ampersands\"")
    val actual = vmOptionsBuilder.build(options, forTests = false, quoteValues = false)
    actual should contain("-Dkey2=\"value\"")
    actual should contain("-Dcustom.value=\"quotes & ampersands\"")
    actual.exists(_.contains("&quot;")) shouldBe false
  }

  test("development welcome projects follow the selected config without creating directories") {
    assertWelcomeProjectOptions(forTests = false)
  }

  test("test welcome projects follow the selected test config without creating directories") {
    assertWelcomeProjectOptions(forTests = true)
  }

  test("shared development welcome projects follow the shared config") {
    val shared = CheckoutRuntimeDirectories(Paths.get("plugin home"), new File("/checkout")).sharedDev
    assertWelcomeProjects(vmOptionsBuilder.withRuntimeDirectories(shared), shared.config)
  }

  test("an explicit development config determines the welcome project directory") {
    val selected = IntellijTestRuntimeDirectories.RuntimeDirectories(
      Paths.get("system"), Paths.get("explicit config"), Paths.get("log"))
    assertWelcomeProjects(vmOptionsBuilder.withRuntimeDirectories(selected), selected.config)
  }

  test("legacy config overrides and prefixes determine the welcome project directory") {
    val config = Paths.get("legacy custom config")
    property(vmOptionsBuilder.build(vmOptions.withExtraOption(s"-Didea.config.path=$config"),
      forTests = false, quoteValues = false), "idea.project.path") shouldBe config.resolve("projects").toString
    assertWelcomeProjects(vmOptionsBuilder.withCustomSystemAndConfigDir("custom"), Paths.get("bar baz", "custom-config"))
  }

  test("an explicit welcome project path overrides the generated default") {
    val options = vmOptions.withExtraOption("-Didea.project.path=/explicit projects")
    property(vmOptionsBuilder.build(options, forTests = false, quoteValues = false),
      "idea.project.path") shouldBe "/explicit projects"
  }

  test("legacy test config overrides and prefixes determine the welcome project directory") {
    assertWelcomeProjects(vmOptionsBuilder, Paths.get("bar baz", "test-config"), forTests = true)
    assertWelcomeProjects(vmOptionsBuilder.withCustomSystemAndConfigDir("custom"),
      Paths.get("bar baz", "custom-config"), forTests = true)
    val config = Paths.get("legacy custom test config")
    property(vmOptionsBuilder.build(vmOptions.withExtraOption(s"-Didea.config.path=$config"),
      forTests = true, quoteValues = false), "idea.project.path") shouldBe config.resolve("projects").toString
  }

  test("an explicit test project path overrides the generated default") {
    val options = vmOptions.withExtraOption("-Didea.project.path=/explicit test projects")
    property(vmOptionsBuilder.build(options, forTests = true, quoteValues = false),
      "idea.project.path") shouldBe "/explicit test projects"
  }

  test("other IDE products do not default the IDEA welcome project path") {
    assertNoWelcomeProjects(IntelliJPlatform.PyCharm)
    assertNoWelcomeProjects(IntelliJPlatform.CLion)
    assertNoWelcomeProjects(IntelliJPlatform.MPS)
    assertNoWelcomeProjects(IntelliJPlatform.JetBrainsLight)
  }

  test("legacy IDEA edition aliases also default the welcome project path") {
    assertLegacyWelcomeProjects()
  }

  @scala.annotation.nowarn("cat=deprecation")
  private def assertLegacyWelcomeProjects(): Unit = {
    assertWelcomeProjects(vmOptionsBuilder.copy(platform = IntelliJPlatform.IdeaCommunity), Paths.get("bar baz", "config"))
    assertWelcomeProjects(vmOptionsBuilder.copy(platform = IntelliJPlatform.IdeaUltimate), Paths.get("bar baz", "config"))
    assertNoWelcomeProjects(IntelliJPlatform.PyCharmCommunity)
    assertNoWelcomeProjects(IntelliJPlatform.PyCharmProfessional)
  }

  private def assertWelcomeProjectOptions(forTests: Boolean): Unit = {
    val home = newTmpDir.resolve("plugin home with spaces")
    val directories = CheckoutRuntimeDirectories(home, new File("/checkout"))
    val tests = directories.tests("IU-263.8311.30")
    val dev = directories.dev("IU-263.8311.30")
    val selected = if (forTests) tests else dev
    val builder = vmOptionsBuilder.copy(testRuntimeDirectories = Some(tests), devRuntimeDirectories = Some(dev))
    val options = vmOptions.withExtraOption("-Didea.config.path=ignored raw config")
    val actual = builder.build(options, forTests = forTests, quoteValues = false)
    property(actual, "idea.project.path") shouldBe selected.config.resolve("projects").toString
    builder.build(options, forTests = forTests, quoteValues = true) should contain(
      s"&quot;-Didea.project.path=${selected.config.resolve("projects")}&quot;")
    builder.buildQuotedNoEscapeXml(options, forTests = forTests) should contain(
      s""""-Didea.project.path=${selected.config.resolve("projects")}"""")
    java.nio.file.Files.exists(home) shouldBe false
  }

  private def assertQuotedLegacyConfig(forTests: Boolean): Unit = {
    val config = Paths.get("quoted config with spaces & ampersands")
    val configOption = "-Didea.config.path=\"" + config + "\""
    val options = vmOptions.withExtraOption(configOption)
    val sbtOptions = vmOptionsBuilder.build(options, forTests = forTests, quoteValues = false)
    assertPropertiesDefaults(sbtOptions, config)
    property(sbtOptions, "idea.project.path") shouldBe config.resolve("projects").toString
    sbtOptions should contain(configOption)

    val xmlOptions = vmOptionsBuilder.build(options, forTests = forTests, quoteValues = true)
    val xml = scala.xml.XML.loadString("<option value=\"" + xmlOptions.mkString(" ") + "\" />")
    (xml \ "@value").text should include("\"-Didea.config.path=\\\"" + config + "\\\"\"")
    (xml \ "@value").text should include("\"-Didea.project.path=" + config.resolve("projects") + "\"")

    val junitOptions = vmOptionsBuilder.buildQuotedNoEscapeXml(options, forTests = forTests)
    junitOptions should contain("\"-Didea.project.path=" + config.resolve("projects") + "\"")
    junitOptions should contain("\"-Didea.config.path=\\\"" + config + "\\\"\"")
  }

  private def assertWelcomeProjects(builder: IntellijVMOptionsBuilder, config: Path, forTests: Boolean = false): Unit =
    property(builder.build(vmOptions, forTests = forTests, quoteValues = false),
      "idea.project.path") shouldBe config.resolve("projects").toString

  private def assertNoWelcomeProjects(platform: IntelliJPlatform): Unit = {
    vmOptionsBuilder.copy(platform = platform).build(vmOptions, forTests = false, quoteValues = false)
      .exists(_.startsWith("-Didea.project.path=")) shouldBe false
    vmOptionsBuilder.copy(platform = platform).build(vmOptions, forTests = true, quoteValues = false)
      .exists(_.startsWith("-Didea.project.path=")) shouldBe false
  }

  private def property(options: Seq[String], key: String): String = {
    val prefix = s"-D$key="
    options.reverseIterator.find(_.startsWith(prefix)).getOrElse(fail(s"Missing $key in $options")).stripPrefix(prefix)
  }

  private def assertPropertiesDefaults(options: Seq[String], config: Path): Unit = {
    property(options, "idea.paths.selector") should fullyMatch regex "SbtIdeaPlugin-[0-9a-f]{16}"
    property(options, "idea.properties.file") shouldBe config.resolve("idea.properties").toString
    options should not contain "-Didea.paths.selector=IntelliJIdea2024.3"
  }

  private def isRuntimeOption(option: String): Boolean =
    IntellijTestRuntimeDirectories.isIntellijDirectoryOption(option) ||
      Seq("idea.plugins.path", "idea.paths.selector", "idea.properties.file", "idea.project.path")
        .exists(key => option.startsWith(s"-D$key="))

  private def assertRuntimeDirectories(purpose: String): Unit = {
    val dirs = CheckoutRuntimeDirectories(Paths.get("plugin home"), new File("/checkout"))
    val selected = if (purpose == "dev") dirs.dev("IU-263.12345.67") else dirs.buildIndex("IU-263.12345.67")
    val builder = vmOptionsBuilder.withRuntimeDirectories(selected)
    val conflicting = vmOptions.withExtraOptions(Seq(
      "-Didea.system.path=stale", "-Didea.config.path=stale", "-Didea.log.path=stale", "-Dretained=yes"))
    val actual = builder.build(conflicting, forTests = false, quoteValues = false)
    actual.filter(IntellijTestRuntimeDirectories.isIntellijDirectoryOption) shouldBe selected.jvmOptions
    actual should contain("-Dretained=yes")
    actual should contain("-Dplugin.path=foo bar")
    actual should contain(s"-Didea.plugins.path=${mockIntellijBaseDir.resolve("custom-plugins")}")
    assertPropertiesDefaults(actual, selected.config)
    property(actual, "idea.project.path") shouldBe selected.config.resolve("projects").toString
    builder.buildQuotedNoEscapeXml(conflicting, forTests = false) should contain(
      s""""-Didea.config.path=${selected.config}"""")
    builder.buildQuotedNoEscapeXml(conflicting, forTests = false) should contain(
      s""""-Didea.properties.file=${selected.config.resolve("idea.properties")}"""")
  }
}

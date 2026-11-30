package org.jetbrains.sbtidea

import org.jetbrains.sbtidea.download.jbr.JbrInstaller
import org.jetbrains.sbtidea.productInfo.ProductInfoExtraDataProvider
import org.jetbrains.sbtidea.runIdea.{CustomIntellijVMOptions, IntellijVMOptionsBuilder}
import org.jetbrains.sbtidea.tasks.IdeaConfigBuilder
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import sbt.{IO, fileToRichFile}

import java.io.File
import java.nio.file.Files
import scala.xml.XML

class IdeaConfigBuilderTest extends AnyFunSuite with Matchers with TmpDirUtils {
  test("generated XML preserves JBR, environment, program and working-directory attribute values") {
    val root = newTmpDir.resolve("paths & 'quotes' Ω").toFile
    val sdk = root / "SDK & JBR"
    val jbr = Files.createDirectories(JbrInstaller.getJbrHome(sdk.toPath))
    IO.write(jbr.resolve("release").toFile, "JAVA_VERSION=\"17.0.13\"\n")
    val provider = new ProductInfoExtraDataProvider {
      override def vmOptionsAll: Seq[String] = Nil
      override def bootClasspathJars: Seq[File] = Seq(root / "classes & library.jar")
      override def productModulesJars: Seq[File] = Nil
      override def testFrameworkJars: Seq[File] = Nil
    }
    val home = root / "plugin home"
    val builder = IntellijVMOptionsBuilder(IntelliJPlatform.Idea, provider, (root / "plugin").toPath,
      home.toPath, sdk.toPath)
    val dotIdea = root / ".idea"
    val value = "quotes \" ' &quot; & < >\tline\nreturn\rΩ"
    val environment = Map("KEY & < > \" '\t\n" -> value)
    new IdeaConfigBuilder("project & Ω", home, sdk, dotIdea, Nil, Nil, Seq((root / "test classes").getPath),
      CustomIntellijVMOptions(debugInfo = None), CustomIntellijVMOptions(debugInfo = None), builder, provider,
      IdeaConfigBuildingOptions(programParams = value, workingDir = value,
        testSearchScope = value, ideaRunEnv = environment, ideaTestEnv = environment,
        generateRunConfigForSplitMode = true)).build()
    val configs = dotIdea / "runConfigurations"
    Seq("project & Ω.xml", "project & Ω (split mode).xml", "_template__of_JUnit.xml").foreach { name =>
      val xml = XML.loadFile(configs / name)
      val options = (xml \\ "option").map(node => (node \ "@name").text -> (node \ "@value").text).toMap
      options("ALTERNATIVE_JRE_PATH") shouldBe jbr.toString
      (xml \\ "env").map(node => (node \ "@name").text -> (node \ "@value").text).toMap should contain allElementsOf environment
      if (name.startsWith("_template")) {
        options("WORKING_DIRECTORY") shouldBe value
        (xml \\ "value").map(node => (node \ "@defaultName").text) should contain(value)
      } else {
        options("PROGRAM_PARAMETERS") shouldBe (if (name.contains("split mode")) value + " splitMode" else value)
      }
      if (name.contains("split mode")) {
        val env = (xml \\ "env").map(node => (node \ "@name").text -> (node \ "@value").text).toMap
        env("JETBRAINS_CLIENT_JDK") shouldBe jbr.toString
        env("JETBRAINS_CLIENT_PROPERTIES") shouldBe (configs / "idea_client.properties").getPath
      }
    }
    assert(!home.exists(), "Configuration generation created runtime directories")
  }
}

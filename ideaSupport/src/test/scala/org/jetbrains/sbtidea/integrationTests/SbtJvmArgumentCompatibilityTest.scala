package org.jetbrains.sbtidea.integrationTests

import org.jetbrains.sbtidea.{JvmArgumentProbe, JvmArgumentTestData}
import org.jetbrains.sbtidea.testUtils.SbtProjectFilesUtils.{runSbtProcess, updateSbtVersion}
import org.scalatest.matchers.should.Matchers
import sbt.fileToRichFile

import java.nio.file.{Files, Paths}
import java.util.Properties

class SbtJvmArgumentCompatibilityTest extends SbtIdeaPluginIntegrationTestBase with Matchers {
  test("sbt 1.12.4 automatic argument files lose literal double quotes") {
    assertAutomaticArgumentFile("1.12.4", preservesQuotes = false)
  }

  test("sbt 1.12.5 automatic argument files preserve literal double quotes") {
    assertAutomaticArgumentFile("1.12.5", preservesQuotes = true)
  }

  test("sbt 1.13.1 automatic argument files preserve literal double quotes") {
    assertAutomaticArgumentFile("1.13.1", preservesQuotes = true)
  }

  private def assertAutomaticArgumentFile(version: String, preservesQuotes: Boolean): Unit = {
    val project = copyTestProjectToTemporaryDirectory(testProjectsDir / "jvm-arguments")
    updateSbtVersion(project, version)
    val output = project / "observed.properties"
    // sbt's Fork switches to an automatic argument file above 5000 characters on Java 9+.
    val arguments = Seq("-Dprobe.message=left \"quoted\" right", "-Dprobe.spaces=ordinary spaces",
      "-Dprobe.repeat=old", "-Dprobe.repeat=new", "-Dprobe.padding=" + ("x" * 6000))
    val input = new Properties
    input.setProperty("javaHome", System.getProperty("java.home"))
    input.setProperty("classpath", Paths.get(classOf[JvmArgumentProbe].getProtectionDomain.getCodeSource.getLocation.toURI).toString)
    input.setProperty("output", output.getPath)
    input.setProperty("option.count", arguments.size.toString)
    arguments.zipWithIndex.foreach { case (argument, index) => input.setProperty(s"option.$index", argument) }
    val inputFile = project / "probe.properties"
    val stream = Files.newOutputStream(inputFile.toPath)
    try input.store(stream, "Literal options for the consumer Fork.java") finally stream.close()
    // A new sbt process is essential: the writer belongs to the consumer's sbt version.
    runSbtProcess(Seq("probeJvmArguments"), project, vmOptions = Seq(s"-DjvmArgumentProbeInput=$inputFile", "-Dsbt.argsfile=true"))
    val observed = JvmArgumentTestData.read(output.toPath)
    // Windows JDK 17 does not expose process arguments; observed JVM values remain mandatory below.
    if (observed.containsKey("process.count")) {
      JvmArgumentTestData.indexed(observed, "process").exists(_.startsWith("@")) shouldBe true
    }
    val expected = if (preservesQuotes) arguments else arguments.updated(0, "-Dprobe.message=left quoted right")
    JvmArgumentTestData.assertObserved(observed, expected)
  }
}

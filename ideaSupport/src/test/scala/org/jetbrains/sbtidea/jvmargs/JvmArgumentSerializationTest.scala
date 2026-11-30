package org.jetbrains.sbtidea.jvmargs

import org.jetbrains.sbtidea.{JvmArgumentProbe, JvmArgumentTestData, TmpDirUtils}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import java.util.Properties

class JvmArgumentSerializationTest extends AnyFunSuite with Matchers with TmpDirUtils {
  test("IntelliJ run-configuration syntax groups complete arguments and escapes literal quotes") {
    intellijRunConfigurationArgument("-Dmessage=hello world") shouldBe "\"-Dmessage=hello world\""
    intellijRunConfigurationArgument("-Dmessage=\"hello world\"") shouldBe "\"-Dmessage=\\\"hello world\\\"\""
    intellijRunConfigurationArgument("") shouldBe "\"\""
  }

  test("IntelliJ run-configuration syntax keeps trailing backslashes outside grouping quotes") {
    intellijRunConfigurationArgument("C:\\path with spaces\\") shouldBe "\"C:\\path with spaces\"\\"
    intellijRunConfigurationArgument("C:\\path with spaces\\\\") shouldBe "\"C:\\path with spaces\"\\\\"
    intellijRunConfigurationArgument("C:\\plain\\") shouldBe "C:\\plain\\"
  }

  test("serialized text cannot be consumed as the other argument format") {
    val argument = JvmArgumentSerialization.intellijRunConfigurationArgument(ParsedJvmArgument.literal("value"))
    intercept[IllegalArgumentException] {
      argument.textFor(JvmArgumentSerializationFormat.JavaArgumentFile)
    }
  }

  test("XML attribute encoding preserves literal entities and control whitespace") {
    val value = "\"' &quot; & < > \tline\nreturn\r \uD83D\uDE42"
    val xml = scala.xml.XML.loadString("<option value=\"" + JvmArgumentSerialization.xmlAttribute(value) + "\" />")
    (xml \ "@value").text shouldBe value
  }

  test("XML attributes reject unsupported characters instead of changing values") {
    Seq("\u0000", "\f", "\uD800").foreach { value =>
      val error = intercept[IllegalArgumentException] {
        JvmArgumentSerialization.xmlAttribute(value)
      }
      error.getMessage should include("unsupported character")
    }
  }

  test("the Java launcher preserves argument-file values, ordering, empty operands and control whitespace") {
    val root = Files.createDirectories(newTmpDir.resolve("arguments & spaces"))
    val output = root.resolve("observed.properties")
    val javaExecutable = Paths.get(System.getProperty("java.home"), "bin", if (java.io.File.separatorChar == '\\') "java.exe" else "java")
    val supportsUnicode = JvmArgumentTestData.supportsUtf8ArgumentFiles(javaExecutable.toString, root.toFile)
    val values = Vector("hello world", "\"literal quotes\"", "'single quotes'", "C:\\with spaces\\",
      "", "a=b=c", "\tline\nnext\rreturn\f", "&quot; stays literal") ++
      (if (supportsUnicode) Seq("Unicode \u03a9 \uD83D\uDE42 & < >") else Nil)
    val properties = values.zipWithIndex.map { case (value, index) => s"-Dprobe.value.$index=$value" } ++
      Seq("-Dprobe.key with spaces=value", "-Dprobe.repeat=old", "-Dprobe.repeat=new")
    val applicationArguments = Seq("", "space and \"quotes\"", "trailing\\", "\ttab\nline")
    val classes = Paths.get(classOf[JvmArgumentProbe].getProtectionDomain.getCodeSource.getLocation.toURI)
    val arguments = properties ++ Seq("-cp", classes.toString, classOf[JvmArgumentProbe].getName, output.toString) ++
      applicationArguments
    val argfile = root.resolve("arguments.txt")
    Files.write(argfile,
      JvmArgumentSerialization.javaArgumentFileArguments(ParsedJvmArgument.literals(arguments)).getBytes(UTF_8))
    val process = new ProcessBuilder(javaExecutable.toString, "@" + argfile).inheritIO().start()
    process.waitFor() shouldBe 0

    val observed = new Properties
    val input = Files.newInputStream(output)
    try observed.load(input) finally input.close()
    values.zipWithIndex.foreach { case (value, index) => observed.getProperty(s"probe.value.$index") shouldBe value }
    observed.getProperty("probe.key with spaces") shouldBe "value"
    observed.getProperty("probe.repeat") shouldBe "new"
    val actualOptions = (0 until observed.getProperty("jvm.count").toInt).map(index => observed.getProperty(s"jvm.$index"))
    actualOptions.filter(_.startsWith("-Dprobe.")) shouldBe properties
    val actualArguments = (0 until observed.getProperty("args.count").toInt).map(index => observed.getProperty(s"args.$index"))
    actualArguments shouldBe applicationArguments
  }

  private def intellijRunConfigurationArgument(value: String): String =
    JvmArgumentSerialization.intellijRunConfigurationArgument(ParsedJvmArgument.literal(value))
      .textFor(JvmArgumentSerializationFormat.IntellijRunConfiguration)
}

package org.jetbrains.sbtidea

import org.jetbrains.sbtidea.testUtils.SbtProjectFilesUtils.{IoMode, runProcess}
import org.scalatest.Assertions.assert

import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.Properties

/** Shared expectations contain literal data; each launcher must preserve it without test-side parsing. */
object JvmArgumentTestData {
  val properties: Vector[(String, String)] = Vector(
    "probe.key with spaces" -> "hello world",
    "probe.double\"quote" -> "\"literal double quotes\"",
    "probe.single'quote" -> "'literal single quotes'",
    "probe.slashes" -> "C:\\path with spaces\\",
    "probe.slashQuote" -> "backslash\\\"quote\\\\\"end",
    "probe.empty" -> "",
    "probe.equals" -> "a=b=c",
    "probe.unicode.\u03a9" -> "\u03a9 \uD83D\uDE42",
    "probe.xml<&>\"'" -> "&quot; &amp; < > \" '",
    "probe.repeat" -> "old",
    "probe.repeat" -> "new"
  )
  val arguments: Vector[String] = properties.map { case (key, value) => s"-D$key=$value" }
  val controlArgument = "-Dprobe.controls=\ttab\nline\rreturn"

  /**
   * Checks the target launcher's native charset before adding Unicode cases to UTF-8 argument-file probes.
   *
   * The original portability risk was identified by source inspection for Windows with a legacy ANSI code page
   * such as CP1252: UTF-8 bytes for `Ω` would become `Î©`. No Windows execution was performed.
   * The inspected versions were JDK 17.0.13+11 and JBR 25.0.4.1+1-b635.79 bundled with IDEA 263.8311.30.
   * Both use the native charset reported by `sun.jnu.encoding` for argument-file property values; on Windows,
   * it comes from `GetACP()`. Even the inspected JBR 25 can therefore use a legacy charset while `file.encoding`
   * is UTF-8, so query the actual target JVM instead of relying on the test JVM's default charset.
   *
   * Source references:
   *  - [[https://github.com/openjdk/jdk17u/blob/jdk-17.0.13%2B11/src/java.base/share/native/libjli/args.c#L324 JDK 17 argument-file byte reader]]
   *  - [[https://github.com/openjdk/jdk17u/blob/jdk-17.0.13%2B11/src/java.base/windows/native/libjava/java_props_md.c#L67 JDK 17 Windows native charset]]
   *  - [[https://github.com/JetBrains/JetBrainsRuntime/blob/787be56cf0774a46defa818051f686b7bb18b0d5/src/java.base/windows/native/libjava/java_props_md.c#L63 Pinned JBR 25 Windows native charset]]
   */
  def supportsUtf8ArgumentFiles(javaExecutable: String, workingDirectory: File): Boolean = {
    val output = runProcess(Seq(javaExecutable, "-XshowSettings:properties", "-version"), workingDirectory,
      ioMode = IoMode.PrintAndCollectOutput).outputLines.get
    val prefix = "sun.jnu.encoding = "
    val encoding = output.iterator.map(_.trim).find(_.startsWith(prefix)).map(_.stripPrefix(prefix))
      .getOrElse(throw new AssertionError(s"Missing native charset in $javaExecutable settings"))
    Charset.forName(encoding) == UTF_8
  }

  def read(path: Path): Properties = {
    val result = new Properties
    val input = Files.newInputStream(path)
    try result.load(input) finally input.close()
    result
  }

  def indexed(properties: Properties, prefix: String): Vector[String] =
    Vector.tabulate(properties.getProperty(s"$prefix.count").toInt)(i => properties.getProperty(s"$prefix.$i"))

  def assertObserved(observed: Properties, expectedArguments: Seq[String] = arguments): Unit = {
    val expectedProperties = expectedArguments.map(_.stripPrefix("-D").split("=", 2)).map(pair => pair(0) -> pair(1)).toMap
    expectedProperties.foreach { case (key, value) =>
      assert(observed.getProperty(key) == value, s"JVM changed literal property $key")
    }
    assert(indexed(observed, "jvm").filter(_.startsWith("-Dprobe.")) == expectedArguments,
      "JVM argument order or literal contents changed")
  }
}

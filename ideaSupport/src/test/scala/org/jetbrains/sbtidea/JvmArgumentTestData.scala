package org.jetbrains.sbtidea

import org.scalatest.Assertions.assert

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

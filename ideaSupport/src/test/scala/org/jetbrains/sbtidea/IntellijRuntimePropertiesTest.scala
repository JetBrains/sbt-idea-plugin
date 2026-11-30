package org.jetbrains.sbtidea

import org.jetbrains.sbtidea.jvmargs.ParsedJvmArgument
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class IntellijRuntimePropertiesTest extends AnyFunSuite with Matchers {
  test("literal lookup preserves quotes and spaces for arbitrary property names") {
    val arguments = ParsedJvmArgument.literals(Seq("-Dmessage=\"hello world\""))
    IntellijRuntimeProperties.value(arguments, "message") shouldBe Some("\"hello world\"")
  }

  test("unquoting is explicit and removes one balanced pair without interpreting the value") {
    val arguments = ParsedJvmArgument.literals(Seq("-Dmessage=\"C:\\work with spaces\\\""))
    IntellijRuntimeProperties.unquotedValue(arguments, "message") shouldBe Some("C:\\work with spaces\\")
    IntellijRuntimeProperties.unquotedValue(ParsedJvmArgument.literals(Seq("-Dmessage=\"open")), "message") shouldBe
      Some("\"open")
  }

  test("literal and unquoted lookups keep last assignment and bare-property semantics") {
    val arguments = ParsedJvmArgument.literals(Seq("-Dmessage=old", "-Dmessage=\"\""))
    IntellijRuntimeProperties.value(arguments, "message") shouldBe Some("\"\"")
    IntellijRuntimeProperties.unquotedValue(arguments, "message") shouldBe Some("")
    IntellijRuntimeProperties.value(arguments :+ ParsedJvmArgument.literal("-Dmessage"), "message") shouldBe Some("")
    IntellijRuntimeProperties.value(arguments, "missing") shouldBe None
  }
}

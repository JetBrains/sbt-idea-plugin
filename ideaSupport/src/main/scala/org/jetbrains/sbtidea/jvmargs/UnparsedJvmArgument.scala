package org.jetbrains.sbtidea.jvmargs

/**
 * Contains one JVM argument already serialized for an explicit [[JvmArgumentSerializationFormat]].
 * Unlike [[ParsedJvmArgument]], its grouping quotes and escapes still await interpretation by the
 * receiving launcher. "Unparsed" describes that launcher's perspective. The format is explicit.
 *
 * Examples show serialized text and the resulting literal contents, without Scala string escaping:
 *
 *  - Run configuration: `"-Dmessage=hello world"` becomes `-Dmessage=hello world`.
 *  - Run configuration: `"-Dmessage=\"hello world\""` becomes `-Dmessage="hello world"`.
 *  - Java argument file: `"-Dlocation=C:\\work\\"` becomes `-Dlocation=C:\work\`.
 *
 * See the [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md JVM argument reference]]
 * for the representation lifecycle and the complete format comparison.
 *
 * @param text serialized text for one argument, before any outer XML encoding
 * @param serializationFormat output grammar that must interpret the serialized text
 */
private[sbtidea] final case class UnparsedJvmArgument private (
  text: String,
  serializationFormat: JvmArgumentSerializationFormat
) {
  /**
   * Returns the already serialized text after checking the receiving consumer's expected grammar.
   * This is checked unwrapping: once the value becomes a plain String, its format tag is lost.
   * The check catches passing IntelliJ run-configuration parameter text to a Java argument-file
   * consumer, or the reverse, even when an argument happens to look valid in both formats.
   *
   * [[JvmArgumentSerialization]] has already encoded the argument; the receiving launcher will parse
   * it later. This method only checks the format and unwraps the text, avoiding a second encoding.
   *
   * For stored run-configuration text `"-Dmessage=hello world"`:
   *
   *  - [[JvmArgumentSerializationFormat.IntellijRunConfiguration]] returns the same serialized text,
   *    including grouping quotes.
   *  - [[JvmArgumentSerializationFormat.JavaArgumentFile]] throws `IllegalArgumentException`.
   *
   * @param expectedFormat serialization format required by the receiving consumer
   * @return the existing serialized text unchanged
   */
  def textFor(expectedFormat: JvmArgumentSerializationFormat): String = {
    require(serializationFormat == expectedFormat,
      s"Expected $expectedFormat argument text, got $serializationFormat")
    text
  }
}

private[sbtidea] object UnparsedJvmArgument {
  def intellijRunConfiguration(text: String): UnparsedJvmArgument =
    new UnparsedJvmArgument(text, JvmArgumentSerializationFormat.IntellijRunConfiguration)

  def javaArgumentFile(text: String): UnparsedJvmArgument =
    new UnparsedJvmArgument(text, JvmArgumentSerializationFormat.JavaArgumentFile)
}

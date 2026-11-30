package org.jetbrains.sbtidea.jvmargs

/**
 * Contains the exact contents of one JVM argument, with its argument boundaries already known.
 * Unlike [[UnparsedJvmArgument]], it has no launcher-specific grouping or escaping to interpret:
 * spaces, quotes and backslashes are literal data. "Parsed" does not mean quotes have been removed
 * or that the value must have come from a parser; literal inputs can be wrapped directly.
 * File inputs are decoded by their source readers before wrapping; this type retains no source format.
 *
 * Examples show literal contents, without Scala string escaping:
 *
 *  - `-Dmessage=hello world`: one argument whose property value contains a space.
 *  - `-Dmessage="hello world"`: one argument whose property value includes the double quotes.
 *  - `-Dlocation=C:\work\`: one argument whose property value ends in a literal backslash.
 *
 * See the [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md JVM argument reference]]
 * for the representation lifecycle, input conventions and launcher formats.
 *
 * @param value exact contents of one argument, including any literal quotes and whitespace
 */
private[sbtidea] final case class ParsedJvmArgument private (value: String)

private[sbtidea] object ParsedJvmArgument {
  def literal(value: String): ParsedJvmArgument = new ParsedJvmArgument(value)

  def literals(values: Seq[String]): Seq[ParsedJvmArgument] = values.map(literal)

  def values(arguments: Seq[ParsedJvmArgument]): Seq[String] = arguments.map(_.value)
}

package org.jetbrains.sbtidea.jvmargs

/**
 * One actual JVM argument. Argument boundaries are already known; spaces and quotes are literal data.
 * "Parsed" does not mean that the value contains no quote characters.
 */
private[sbtidea] final case class ParsedJvmArgument private (value: String)

private[sbtidea] object ParsedJvmArgument {
  def literal(value: String): ParsedJvmArgument = new ParsedJvmArgument(value)

  def literals(values: Seq[String]): Seq[ParsedJvmArgument] = values.map(literal)

  def values(arguments: Seq[ParsedJvmArgument]): Seq[String] = arguments.map(_.value)
}

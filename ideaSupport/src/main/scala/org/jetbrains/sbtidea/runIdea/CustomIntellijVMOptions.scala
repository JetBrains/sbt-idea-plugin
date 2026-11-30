package org.jetbrains.sbtidea.runIdea

import org.jetbrains.sbtidea.runIdea.CustomIntellijVMOptions.DebugInfo

/**
 * The class represents VM options that will be merged (appended or override) with default IDE options.
 * The default IDE options from the `idea.vmoptions` file from the IntelliJ SDK installation root
 * (for example, from `~/.ScalaPluginIC/sdk/252.26199.7/bin/mac/idea.vmoptions`).
 *
 * The construction of the final VM options list (passed to the dev IDE process or in tests) is done in:
 * [[org.jetbrains.sbtidea.runIdea.IntellijVMOptionsBuilder]]
 *
 * See the [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md JVM argument reference]]
 * for input conventions, launcher formats and migration examples.
 *
 * @param xmx          if set, it will override the default value of -Xmx
 * @param xms          if set, it will override the default value of -Xms
 * @param debugInfo    if set, a debug agent will be attached to the IDE process with given parameters
 * @param extraOptions literal JVM arguments appended after the standard options. Each entry is one
 *                     argument: spaces and quotes are data, not command-line grouping syntax.
 *                     For example, `"-Dmessage=hello world"` needs no grouping quotes;
 *                     `"-Dmessage=\"hello world\""` includes literal quotes in the property value.
 *                     These are Scala string literals; backslash escaping belongs to Scala.
 *                     Entries are appended in order, preserving the JVM's override precedence.
 */
case class CustomIntellijVMOptions(
  xmx: Option[Int] = None,
  xms: Option[Int] = None,
  debugInfo: Option[DebugInfo] = Some(DebugInfo.Default),
  extraOptions: Seq[String] = Nil
) {
  /**
   * Appends one literal JVM argument, preserving spaces and quotes.
   *
   * @param option one argument, for example `"-Dmessage=hello world"`; do not add grouping quotes
   * @return a copy with the argument appended
   */
  def withExtraOption(option: String): CustomIntellijVMOptions = withExtraOptions(Seq(option))

  /**
   * Appends literal JVM arguments in order. Each string is one argument; quote characters remain data.
   *
   * @param options arguments to append, using Scala escaping only for characters in the string literals
   * @return a copy with the arguments appended
   */
  def withExtraOptions(options: Seq[String]): CustomIntellijVMOptions = copy(extraOptions = extraOptions ++ options)
}

object CustomIntellijVMOptions {
  case class DebugInfo(port: Int, suspend: Boolean)
  object DebugInfo {
    val Default = DebugInfo(port = 5005, suspend = false)
  }
}

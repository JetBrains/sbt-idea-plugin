package org.jetbrains.sbtidea

import org.jetbrains.sbtidea.jvmargs.ParsedJvmArgument

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.security.MessageDigest

/** Defaults follow the selected config directory, including shared development configs. No paths are created. */
private[sbtidea] object IntellijRuntimeProperties {
  val Selector = "idea.paths.selector"
  val PropertiesFile = "idea.properties.file"

  def defaults(config: Path): Vector[(String, String)] = {
    val identity = config.toAbsolutePath.normalize().toString
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(UTF_8))
    val hash = digest.take(8).map(byte => f"${byte & 0xff}%02x").mkString
    Vector(Selector -> s"SbtIdeaPlugin-$hash", PropertiesFile -> config.resolve("idea.properties").toString)
  }

  /**
   * IDEA's on-disk `IdeaHome` project hosts its non-modal welcome screen. It is separate from the
   * default project used as a settings template for newly created projects. Its directory otherwise
   * falls back to `~/IdeaProjects`, independently of the selected runtime config.
   */
  def welcomeProjectDefaults(platform: IntelliJPlatform, config: Path): Vector[(String, String)] = platform.name match {
    // Product names include the deprecated edition aliases without relying on deprecated symbols.
    case "ideaIU" | "ideaIC" =>
      Vector("idea.project.path" -> config.resolve("projects").toString)
    case _ =>
      Vector.empty
  }

  def isOption(option: String, key: String): Boolean =
    option == s"-D$key" || option.startsWith(s"-D$key=")

  /** Raw JVM options use last-value-wins semantics, including a bare -Dkey (an empty value). */
  def value(options: Seq[ParsedJvmArgument], key: String): Option[String] =
    options.reverseIterator.map(_.value).find(isOption(_, key)).map(_.stripPrefix(s"-D$key").stripPrefix("="))

  /**
   * Reads a property and explicitly strips one surrounding pair of double quotes.
   * For example, the literal argument `-Didea.config.path="/tmp/IDE config"` yields
   * `Some("/tmp/IDE config")` for the key `idea.config.path`.
   * Use this only when the property's consumer performs the same unquoting, as IntelliJ does for
   * directory properties. General property lookup must preserve literal quotes.
   *
   * @param options literal JVM arguments in launch order; the last matching definition wins
   * @param key system-property name without the `-D` prefix or `=` separator
   * @return the effective value with one surrounding quote pair removed, or `None` when absent
   */
  def unquotedValue(options: Seq[ParsedJvmArgument], key: String): Option[String] =
    value(options, key).map(stripSurroundingDoubleQuotes)

  /**
   * Removes one surrounding pair of double quotes without interpreting escapes or inner quotes.
   * Examples show literal input and output, without Scala string escaping:
   *
   *  - `"hello world"` becomes `hello world`
   *  - `hello world` remains `hello world`
   *  - `"hello world` remains `"hello world`
   *
   * @param value literal property value to unquote
   * @return the value without one surrounding quote pair, or the unchanged value if no pair exists
   */
  private def stripSurroundingDoubleQuotes(value: String): String = {
    val hasSurroundingDoubleQuotes = value.length > 1 && value.head == '"' && value.last == '"'
    if (hasSurroundingDoubleQuotes)
      value.substring(1, value.length - 1)
    else
      value
  }
}

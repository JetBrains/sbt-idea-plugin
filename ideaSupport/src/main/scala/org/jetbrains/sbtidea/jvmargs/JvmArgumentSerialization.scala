package org.jetbrains.sbtidea.jvmargs

/**
 * Target-specific serialization of literal JVM arguments.
 * XML is a separate outer layer, applied only after IntelliJ run-configuration parameter text has been assembled.
 */
private[sbtidea] object JvmArgumentSerialization {
  /**
   * Encodes one argument for IDEA's ParametersListUtil parser. Trailing backslashes are moved
   * outside grouping quotes so they cannot escape the closing quote.
   */
  def intellijRunConfigurationArgument(argument: ParsedJvmArgument): UnparsedJvmArgument = {
    val escaped = argument.value.replace("\"", "\\\"")
    val needsGrouping = escaped.isEmpty || escaped.exists(_.isWhitespace) || escaped.contains('|')
    val text = if (needsGrouping) {
      val trailingBackslashes = escaped.reverseIterator.takeWhile(_ == '\\').length
      "\"" + escaped.dropRight(trailingBackslashes) + "\"" + ("\\" * trailingBackslashes)
    } else {
      escaped
    }
    UnparsedJvmArgument.intellijRunConfiguration(text)
  }

  def intellijRunConfigurationArguments(arguments: Seq[ParsedJvmArgument]): String =
    arguments.map(intellijRunConfigurationArgument).map(_.textFor(JvmArgumentSerializationFormat.IntellijRunConfiguration)).mkString(" ")

  /** Encodes one argument using the Java launcher's argument-file grammar, not IDEA's grammar. */
  def javaArgumentFileArgument(argument: ParsedJvmArgument): UnparsedJvmArgument = {
    val escaped = argument.value.flatMap {
      case '\\' => "\\\\"
      case '"' => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case '\f' => "\\f"
      case character => character.toString
    }
    UnparsedJvmArgument.javaArgumentFile("\"" + escaped + "\"")
  }

  def javaArgumentFileArguments(arguments: Seq[ParsedJvmArgument]): String =
    arguments.map(javaArgumentFileArgument).map(_.textFor(JvmArgumentSerializationFormat.JavaArgumentFile))
      .mkString("", System.lineSeparator(), System.lineSeparator())

  /** XML 1.0 attribute encoding, preserving whitespace that an XML parser would otherwise normalize. */
  def xmlAttribute(value: String): String = {
    val result = new java.lang.StringBuilder
    var index = 0
    while (index < value.length) {
      val codePoint = value.codePointAt(index)
      val allowed = codePoint == 9 || codePoint == 10 || codePoint == 13 ||
        codePoint >= 0x20 && codePoint <= 0xD7FF ||
        codePoint >= 0xE000 && codePoint <= 0xFFFD ||
        codePoint >= 0x10000 && codePoint <= 0x10FFFF
      require(allowed, f"Cannot encode XML attribute: unsupported character U+$codePoint%04X")
      codePoint match {
        case 9 => result.append("&#9;")
        case 10 => result.append("&#10;")
        case 13 => result.append("&#13;")
        case 34 => result.append("&quot;")
        case 38 => result.append("&amp;")
        case 39 => result.append("&apos;")
        case 60 => result.append("&lt;")
        case 62 => result.append("&gt;")
        case _ => result.appendCodePoint(codePoint)
      }
      index += Character.charCount(codePoint)
    }
    result.toString
  }
}

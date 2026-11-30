package org.jetbrains.sbtidea.jvmargs

/**
 * Identifies a serialization format written by this plugin for a receiving launcher to parse.
 * Tags the output stored in [[UnparsedJvmArgument]]; source files are decoded by separate readers.
 * The [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md#input-sources-and-decoding input-source reference]]
 * describes those input formats and their reader entry points.
 *
 * [[JvmArgumentSerializationFormat.IntellijRunConfiguration]] supplies VM parameters in run configurations.
 * [[JvmArgumentSerializationFormat.JavaArgumentFile]] supplies the JUnit argument-file contents.
 * JUnit uses both: IDEA parses the file reference, then Java parses the referenced file.
 *
 * Examples show literal contents and serializer output, without Scala string or XML escaping:
 *
 *  - `-Dflag=true`: IntelliJ emits `-Dflag=true`;
 *    Java emits `"-Dflag=true"`.
 *  - `-Dpath=C:\with space\`: IntelliJ emits `"-Dpath=C:\with space"\`;
 *    Java emits `"-Dpath=C:\\with space\\"`.
 *
 * The formats are not interchangeable. See the
 * [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md#output-serialization-formats JVM argument reference]]
 * for grammar differences, serializer conventions, consumers and the separate XML encoding layer.
 */
private[sbtidea] sealed trait JvmArgumentSerializationFormat

private[sbtidea] object JvmArgumentSerializationFormat {
  /**
   * VM options text in the `VM_PARAMETERS` option of XML files under `.idea/runConfigurations/`.
   * IDEA decodes the XML attribute, then parses the text with `ParametersListUtil`.
   */
  case object IntellijRunConfiguration extends JvmArgumentSerializationFormat

  /** Syntax parsed by the Java launcher when it expands an `@argfile` reference. */
  case object JavaArgumentFile extends JvmArgumentSerializationFormat
}

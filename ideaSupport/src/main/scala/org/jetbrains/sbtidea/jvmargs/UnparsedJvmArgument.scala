package org.jetbrains.sbtidea.jvmargs

/** One serialized argument, awaiting interpretation by the named format's parser. */
private[sbtidea] final case class UnparsedJvmArgument private (text: String, serializationFormat: JvmArgumentSerializationFormat) {
  def textFor(expectedFormat: JvmArgumentSerializationFormat): String = {
    require(serializationFormat == expectedFormat, s"Expected $expectedFormat argument text, got $serializationFormat")
    text
  }
}

private[sbtidea] object UnparsedJvmArgument {
  def intellijRunConfiguration(text: String): UnparsedJvmArgument =
    new UnparsedJvmArgument(text, JvmArgumentSerializationFormat.IntellijRunConfiguration)

  def javaArgumentFile(text: String): UnparsedJvmArgument =
    new UnparsedJvmArgument(text, JvmArgumentSerializationFormat.JavaArgumentFile)
}

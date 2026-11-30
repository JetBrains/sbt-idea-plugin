package org.jetbrains.sbtidea.jvmargs

private[sbtidea] sealed trait JvmArgumentSerializationFormat

private[sbtidea] object JvmArgumentSerializationFormat {
  case object IntellijRunConfiguration extends JvmArgumentSerializationFormat
  case object JavaArgumentFile extends JvmArgumentSerializationFormat
}

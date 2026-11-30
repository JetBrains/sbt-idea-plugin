val probeJvmArguments = taskKey[Unit]("Fork a JVM with literal arguments through this consumer's sbt")
probeJvmArguments := {
  val properties = new java.util.Properties
  val input = new java.io.FileInputStream(sys.props("jvmArgumentProbeInput"))
  try properties.load(input) finally input.close()
  val options = Vector.tabulate(properties.getProperty("option.count").toInt)(i => properties.getProperty(s"option.$i"))
  val forkOptions = ForkOptions()
    .withJavaHome(Some(file(properties.getProperty("javaHome"))))
    .withRunJVMOptions(options)
    .withCanUseArgumentsFile(true)
  val exitCode = Fork.java(forkOptions, Seq("-cp", properties.getProperty("classpath"),
    "org.jetbrains.sbtidea.JvmArgumentProbe", properties.getProperty("output")))
  require(exitCode == 0, s"JVM argument probe failed: $exitCode")
}

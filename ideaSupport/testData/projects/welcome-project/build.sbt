import org.jetbrains.sbtidea.Keys.*
import org.jetbrains.sbtidea.IntelliJPlatform

// The non-modal welcome screen in this SDK creates IdeaProjects/IdeaHome on a fresh startup.
ThisBuild / intellijBuild := "263.8311.30"
ThisBuild / intellijPlatform := IntelliJPlatform.Idea

lazy val root = project.in(file("."))
  .enablePlugins(SbtIdeaPlugin)

val probeQuotedVmOptions = taskKey[Unit]("Launch the welcome-project probe with raw JVM options through sbt")
probeQuotedVmOptions := {
  val properties = new java.util.Properties
  val input = new java.io.FileInputStream(sys.props("welcomeProjectForkProperties"))
  try properties.load(input) finally input.close()
  val options = (0 until properties.getProperty("option.count").toInt)
    .map(index => properties.getProperty(s"option.$index")).toVector
  val environment = Seq("APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME")
    .map(key => key -> properties.getProperty(s"env.$key")).toMap
  val forkOptions = ForkOptions()
    .withJavaHome(Some(file(properties.getProperty("javaHome"))))
    .withWorkingDirectory(Some(file(properties.getProperty("workingDirectory"))))
    .withEnvVars(environment)
    .withRunJVMOptions(options)
  val exitCode = Fork.java(forkOptions, Seq("-cp", properties.getProperty("classpath"),
    "WelcomeProjectProbe", properties.getProperty("output")))
  require(exitCode == 0, s"Welcome-project probe failed: $exitCode")
}

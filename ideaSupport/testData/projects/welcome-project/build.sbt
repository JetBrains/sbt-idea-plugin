import org.jetbrains.sbtidea.Keys.*
import org.jetbrains.sbtidea.IntelliJPlatform

// The non-modal welcome screen in this SDK creates IdeaProjects/IdeaHome on a fresh startup.
ThisBuild / intellijBuild := "263.8311.30"
ThisBuild / intellijPlatform := IntelliJPlatform.Idea

lazy val root = project.in(file("."))
  .enablePlugins(SbtIdeaPlugin)

package org.jetbrains.sbtidea

import org.jetbrains.sbtidea.IdeaConfigBuildingOptions.AdditionalRunConfigData

import scala.annotation.nowarn

@nowarn("cat=deprecation")
case class IdeaConfigBuildingOptions(
  generateDefaultRunConfig: Boolean = true,
  additionalRunConfigs: Seq[AdditionalRunConfigData] = Seq.empty,
  // Generates backend/frontend Applications and a Compound configuration for local split-mode debugging.
  generateRunConfigForSplitMode: Boolean = false,
  generateJUnitTemplate: Boolean = true,
  programParams: String = "",
  ideaRunEnv: Map[String, String] = Map.empty,
  ideaTestEnv: Map[String, String] = Map.empty,
  testModuleName: String = "",
  workingDir: String = "$PROJECT_DIR$/",
  testSearchScope: String = "moduleWithDependencies",
  // Client/host communication port; IDEA selects debugger ports independently.
  splitModePort: Int = 5990
)

object IdeaConfigBuildingOptions {
  /**
   * Describes information required to create addition run configuration.
   * These configurations should be almost the same as the default run configuration with some additional parameters
   *
   * See the [[https://github.com/JetBrains/sbt-idea-plugin/blob/master/docs/jvm-arguments.md JVM argument reference]]
   * for literal input conventions and launcher serialization details.
   *
   * @param configurationNameSuffix the suffix that will be added to the default run configuration name.<br>
   *                                Examples: {{{
   *                                  default configuration name: "scalaCommunity"
   *                                  suffix: " (FUS)"
   *                                  additional configuration name: "scalaCommunity (FUS)"
   *                                }}}
   * @param extraVmOptions          literal JVM arguments appended after the default options. Each string is one
   *                                argument; spaces and quotes are preserved. For example,
   *                                `"-Dmessage=hello world"` needs no grouping quotes. Use Scala string
   *                                escaping for literal quotes and backslashes, not command-line escaping.
   */
  case class AdditionalRunConfigData(
    configurationNameSuffix: String,
    extraVmOptions: Seq[String]
  )
}

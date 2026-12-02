package org.jetbrains.sbtidea.productInfo

import sbt.{IO, fileToRichFile}
import org.jetbrains.sbtidea.JbrPlatform
import org.jetbrains.sbtidea.download.jbr.JbrInstaller

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.util.zip.{ZipEntry, ZipOutputStream}

/** Minimal runtime descriptors; consumer-process tests can generate configurations without downloading an SDK. */
object SplitModeTestSdk {
  def create(sdk: File, namespaced: Boolean = false): File = {
    val root = if (namespaced) "intellij.idea.frontend.split" else "intellij.idea.frontend"
    val namespace = if (namespaced) " namespace=\"$legacy_jps_module\"" else ""
    val suffix = if (namespaced) "_$legacy_jps_module" else ""
    val descriptors = Seq(
      s"$root$suffix.xml" -> s"""<module name="$root"$namespace><resources>
        |<resource-root path="../lib/frontend.jar"/></resources></module>""".stripMargin,
    ) ++ (if (namespaced) Seq("intellij.platform.frontend.split.connection.xml" ->
      """<module name="intellij.platform.frontend.split.connection"><resources>
        |<resource-root path="../lib/connection.jar"/></resources></module>""".stripMargin) else Nil)
    val repository = sdk / "modules" / "module-descriptors.jar"
    IO.createDirectory(repository.getParentFile)
    val zip = new ZipOutputStream(new java.io.FileOutputStream(repository))
    try descriptors.foreach { case (name, xml) =>
      zip.putNextEntry(new ZipEntry(name))
      zip.write(xml.getBytes(UTF_8))
      zip.closeEntry()
    } finally zip.close()
    Seq("platform-loader.jar", "frontend.jar").foreach(name => IO.touch(sdk / "lib" / name))
    if (namespaced) {
      val connection = new ZipOutputStream(new java.io.FileOutputStream(sdk / "lib" / "connection.jar"))
      try {
        connection.putNextEntry(new ZipEntry("com/intellij/platform/frontend/split/connection/handler/TcpDirectConnectionHandler.class"))
        connection.closeEntry()
      } finally connection.close()
    }
    val launch = Launch(OS.current, if (JbrPlatform.auto.arch == "aarch64") "aarch64" else "amd64",
      "bin/idea", None, "bin/probe.vmoptions", None, Seq("product-backend.jar"), Nil)
    IO.write(sdk / "product-info.json", ProductInfoParser.toJsonString(
      ProductInfo("Mock IDEA", "2027.1", None, "271.4071", "IU", Nil, Seq(launch), Nil)))
    IO.write(sdk / "bin" / "probe.vmoptions", "")
    IO.write(JbrInstaller.getJbrHome(sdk.toPath).resolve("release").toFile,
      "JAVA_VERSION=\"25.0.5.1\"\nJAVA_RUNTIME_VERSION=\"25.0.5.1+1-b726.27\"\n")
    repository
  }
}

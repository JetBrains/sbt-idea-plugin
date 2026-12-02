package org.jetbrains.sbtidea.productInfo

import org.jetbrains.sbtidea.{IntelliJPlatform, TmpDirUtils}
import org.jetbrains.sbtidea.download.jbr.JbrInstaller
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import sbt.{IO, fileToRichFile}

import java.io.File

class ProductInfoFrontendLaunchTest extends AnyFunSuite with Matchers with TmpDirUtils {
  test("legacy SDKs need only platform-loader.jar to bootstrap their frontend") {
    assertFallback(namespaced = false, expectedRoot = "intellij.idea.frontend")
  }

  test("namespaced SDKs reuse existing descriptor parsing without traversing loader dependencies") {
    assertFallback(namespaced = true, expectedRoot = "intellij.idea.frontend.split")
  }

  test("missing SDK metadata produces an actionable generation error") {
    launchError(newTmpDir.toFile) should include("product-info.json")
  }

  test("compact runtime repositories retain plugin headers required by newer frontend products") {
    val sdk = newSdk()
    val compact = sdk / "modules" / "module-descriptors.dat"
    IO.touch(compact)
    metadata(sdk).identityVmOptions.mkString(" ") should include(s"-Dintellij.platform.runtime.repository.path=$compact")
  }

  test("an SDK without canonical metadata or the requested product's frontend is rejected") {
    val sdk = newSdk(namespaced = false)
    ProductInfoExtraDataProvider.frontendLaunch(sdk, IntelliJPlatform.PyCharm).left.get should
      include("No embedded frontend product module")
  }

  test("a missing bootstrap JAR is reported instead of generating an unusable configuration") {
    val sdk = newSdk(namespaced = false)
    IO.delete(sdk / "lib" / "platform-loader.jar")
    launchError(sdk) should include("platform-loader.jar")
  }

  test("canonical thinClient metadata supplies entry point, bootstrap JARs, VM options and product identity") {
    val sdk = newTmpDir.toFile / "SDK with spaces"
    SplitModeTestSdk.create(sdk, namespaced = true)
    IO.write(sdk / "bin" / "client.vmoptions", "-Xmx384m\n-Dfile.marker=frontend\n")
    IO.write(sdk / "bin" / "probe.vmoptions", "-Xmx1024m\n-Dhost.marker=backend\n")
    IO.touch(sdk / "lib" / "metadata-loader.jar")
    val command = CustomCommandLaunchData(Seq("thinClient", "thinClient-headless"),
      mainClass = Some("sdk.ClientMain"), bootClassPathJarNames = Some(Seq("metadata-loader.jar")),
      vmOptionsFilePath = Some("bin/client.vmoptions"), additionalJvmArguments = Some(Seq(
        "-Didea.platform.prefix=MetadataClient", "-Dintellij.platform.root.module=sdk.frontend",
        "-Didea.paths.customizer=com.intellij.platform.ide.impl.startup.multiProcess.FrontendProcessPathCustomizer",
        "-Dintellij.platform.runtime.repository.path=$IDE_HOME/modules/module-descriptors.jar")))
    withCommand(sdk, command)

    // This SDK has no PyCharm root: the canonical command must take precedence over product-name mappings.
    val data = ProductInfoExtraDataProvider.frontendLaunch(sdk, IntelliJPlatform.PyCharm).toOption.get
    data.mainClass shouldBe "sdk.ClientMain"
    data.classpath shouldBe Seq(sdk / "lib" / "metadata-loader.jar")
    data.identityVmOptions should contain("-Dintellij.platform.root.module=sdk.frontend")
    data.identityVmOptions should contain("-Didea.platform.prefix=MetadataClient")
    data.identityVmOptions.mkString(" ") should include(sdk.getAbsolutePath)
    data.vmOptionsProvider.vmOptionsAll should contain allOf ("-Xmx384m", "-Dfile.marker=frontend")
    data.vmOptionsProvider.vmOptionsAll should not contain "-Dhost.marker=backend"
    data.vmOptionsProvider.vmOptionsAll.exists(_.startsWith("-Didea.paths.customizer=")) shouldBe false
  }

  test("canonical commands may omit optional fields without losing the minimal bootstrap fallback") {
    val sdk = newSdk()
    withCommand(sdk, CustomCommandLaunchData(Seq("thinClient"), mainClass = Some("sdk.ClientMain")))
    metadata(sdk).classpath shouldBe Seq(sdk / "lib" / "platform-loader.jar")
    metadata(sdk).mainClass shouldBe "sdk.ClientMain"
  }

  test("SDKs without canonical metadata receive Gradle's frontend client defaults") {
    val sdk = newSdk()
    metadata(sdk).defaultVmOptions shouldBe Seq("-Dintellij.platform.full.ide.product.code=IU",
      "-Dide.no.platform.update=true", "-Didea.initially.ask.config=never", "-Dnosplash=true",
      "-Dintellij.platform.load.app.info.from.resources=true")
  }

  test("canonical thinClient metadata leaves frontend client defaults to the SDK") {
    val sdk = newSdk()
    withCommand(sdk, CustomCommandLaunchData(Seq("thinClient"), mainClass = Some("sdk.ClientMain")))
    metadata(sdk).defaultVmOptions shouldBe empty
  }

  test("SDKs without canonical metadata prefer the JetBrains Client VM options file over the host's") {
    val sdk = newSdk()
    IO.write(sdk / "bin" / "probe.vmoptions", "-Dhost.marker=backend\n")
    IO.write(sdk / "bin" / "jetbrains_client.vmoptions", "-Dfile.marker=client\n")
    val options = metadata(sdk).vmOptionsProvider.vmOptionsAll
    options should contain("-Dfile.marker=client")
    options should not contain "-Dhost.marker=backend"
  }

  test("SDKs without any client VM options file keep the host's file") {
    val sdk = newSdk()
    IO.write(sdk / "bin" / "probe.vmoptions", "-Dhost.marker=backend\n")
    metadata(sdk).vmOptionsProvider.vmOptionsAll should contain("-Dhost.marker=backend")
  }

  test("frontend omits the host's multi-routing file system declared in SDK VM options and arguments") {
    val sdk = newSdk()
    IO.write(sdk / "bin" / "client.vmoptions", "-Xmx384m\n" +
      "-Djava.nio.file.spi.DefaultFileSystemProvider=com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider\n")
    withCommand(sdk, CustomCommandLaunchData(Seq("thinClient"), vmOptionsFilePath = Some("bin/client.vmoptions"),
      additionalJvmArguments = Some(Seq("-Xbootclasspath/a:$IDE_HOME/lib/nio-fs.jar",
        "-Djava.system.class.loader=com.intellij.util.lang.PathClassLoader"))))
    val options = metadata(sdk).vmOptionsProvider.vmOptionsAll
    options should contain allOf ("-Xmx384m", "-Djava.system.class.loader=com.intellij.util.lang.PathClassLoader")
    options.filter(option => option.startsWith("-Xbootclasspath/a:") ||
      option.startsWith("-Djava.nio.file.spi.DefaultFileSystemProvider")) shouldBe empty
  }

  test("a missing connection module JAR means no direct connection rather than unreadable metadata") {
    val sdk = newSdk()
    IO.delete(sdk / "lib" / "connection.jar")
    metadata(sdk).supportsDirectConnection shouldBe false
  }

  test("a JBR release file without a version is reported instead of producing an incomplete link") {
    val sdk = newSdk()
    writeJbrRelease(sdk, "IMPLEMENTOR=\"JetBrains s.r.o.\"\n")
    launchError(sdk) should include("No JAVA_RUNTIME_VERSION or JAVA_VERSION")
  }

  test("connection link values are encoded so a JBR version without a build suffix keeps its plus sign") {
    val sdk = newSdk()
    writeJbrRelease(sdk, "JAVA_RUNTIME_VERSION=\"17.0.1+12\"\n")
    metadata(sdk).connectionUrl(6123) shouldBe
      "tcp-direct://127.0.0.1:6123#p=IU&cb=271.4071&jb=17.0.1%2B12&remoteId=Split%20Mode"
  }

  test("frontend metadata respects the existing SDK launch selection for an explicitly chosen architecture") {
    val sdk = newSdk()
    val product = ProductInfoParser.parse(sdk / "product-info.json")
    val selected = product.launch.head.copy(arch = "explicit-architecture", customCommands = Seq(
      CustomCommandLaunchData(Seq("thinClient"), mainClass = Some("sdk.SelectedArchitectureClient"))))
    val provider = new ProductInfoExtraDataProviderImpl(sdk, product, selected)
    val data = ProductInfoExtraDataProvider.frontendLaunch(sdk, IntelliJPlatform.Idea, provider.launchData).toOption.get
    data.mainClass shouldBe "sdk.SelectedArchitectureClient"
  }

  private def newSdk(namespaced: Boolean = true): File = {
    val sdk = newTmpDir.toFile
    SplitModeTestSdk.create(sdk, namespaced)
    sdk
  }

  private def launchError(sdk: File): String =
    ProductInfoExtraDataProvider.frontendLaunch(sdk, IntelliJPlatform.Idea).left.get

  private def metadata(sdk: File): ProductInfoExtraDataProvider.FrontendLaunchData =
    ProductInfoExtraDataProvider.frontendLaunch(sdk, IntelliJPlatform.Idea).toOption.get

  private def writeJbrRelease(sdk: File, content: String): Unit =
    IO.write(JbrInstaller.getJbrHome(sdk.toPath).resolve("release").toFile, content)

  private def withCommand(sdk: File, command: CustomCommandLaunchData): Unit = {
    val file = sdk / "product-info.json"
    val product = ProductInfoParser.parse(file)
    IO.write(file, ProductInfoParser.toJsonString(product.copy(
      launch = product.launch.map(_.copy(customCommands = Seq(command))))))
  }

  private def assertFallback(namespaced: Boolean, expectedRoot: String): Unit = {
    val sdk = (newTmpDir.toFile / "SDK with spaces").getAbsoluteFile
    SplitModeTestSdk.create(sdk, namespaced)
    val data = metadata(sdk)
    data.mainClass shouldBe "com.intellij.platform.runtime.loader.IntellijLoader"
    data.identityVmOptions should contain(s"-Dintellij.platform.root.module=$expectedRoot")
    data.supportsDirectConnection shouldBe namespaced
    data.connectionUrl(6123) shouldBe
      "tcp-direct://127.0.0.1:6123#p=IU&cb=271.4071&jb=25.0.5.1b726.27&remoteId=Split%20Mode"
    data.classpath shouldBe Seq(sdk / "lib" / "platform-loader.jar")
    // No annotations JAR or runtime.loader descriptor is present in this SDK fixture.
  }
}

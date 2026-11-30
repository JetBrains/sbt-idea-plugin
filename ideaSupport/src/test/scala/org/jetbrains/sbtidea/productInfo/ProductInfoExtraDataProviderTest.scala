package org.jetbrains.sbtidea.productInfo

import org.jetbrains.sbtidea.TmpDirUtils
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import sbt.IO

import java.io.File

class ProductInfoExtraDataProviderTest extends AnyFunSuite with Matchers with TmpDirUtils {
  test("SDK option lines and JSON entries preserve literal spaces, quotes and argument boundaries") {
    val source = new File(getClass.getResource("product-info-242.10180.25.json").toURI)
    val product = ProductInfoParser.parse(source)
    val root = newTmpDir.toFile
    val options = new File(root, "idea.vmoptions")
    IO.write(options, """
      | # native launcher comment
      | -Dprobe.message="hello world"
      |-Dprobe.path=$IDE_HOME/path with spaces
      |
      |""".stripMargin)
    val launch = product.launch.head.copy(vmOptionsFilePath = options.getName,
      additionalJvmArguments = Seq("-Dprobe.additional=one two", "-Dprobe.literal=\"quoted\""))
    val provider = new ProductInfoExtraDataProviderImpl(root, product, launch)
    provider.vmOptionsAll shouldBe Seq("-Dprobe.message=\"hello world\"",
      s"-Dprobe.path=$root/path with spaces", "-Dprobe.additional=one two", "-Dprobe.literal=\"quoted\"")
  }
}

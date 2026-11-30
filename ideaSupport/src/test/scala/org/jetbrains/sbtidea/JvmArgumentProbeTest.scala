package org.jetbrains.sbtidea

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.lang.management.ManagementFactory
import java.util.{Optional, Properties}
import scala.collection.JavaConverters.*

class JvmArgumentProbeTest extends AnyFunSuite with Matchers with TmpDirUtils {
  test("unavailable process arguments do not prevent JVM and application argument observations") {
    val observed = recordObservations(Optional.empty[Array[String]]())
    observed.containsKey("process.count") shouldBe false
  }

  test("available process arguments are recorded without changing their contents") {
    val arguments = Array("@arguments with spaces.txt", "literal \"quotes\"")
    val observed = recordObservations(Optional.of(arguments))
    JvmArgumentTestData.indexed(observed, "process") shouldBe arguments.toVector
  }

  private def recordObservations(processArguments: Optional[Array[String]]): Properties = {
    val output = newTmpDir.resolve("observed.properties")
    val arguments = Vector("space and \"quotes\"", "")
    JvmArgumentProbe.recordObservations((output.toString +: arguments).toArray, processArguments)
    val observed = JvmArgumentTestData.read(output)
    JvmArgumentTestData.indexed(observed, "jvm") shouldBe
      ManagementFactory.getRuntimeMXBean.getInputArguments.asScala.toVector
    JvmArgumentTestData.indexed(observed, "args") shouldBe arguments
    observed
  }
}

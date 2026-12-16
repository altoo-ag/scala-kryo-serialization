package io.altoo.serialization.kryo.scala

import com.esotericsoftware.kryo.kryo5.objenesis.strategy.StdInstantiatorStrategy
import com.esotericsoftware.kryo.kryo5.util.{DefaultClassResolver, DefaultInstantiatorStrategy, MapReferenceResolver}
import com.typesafe.config.ConfigFactory
import org.slf4j.LoggerFactory
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer

object ManifestDeserializationTest {
  case class Sample(name: String, value: Int)
  val sample = Sample("foo", 42)
}

class ManifestDeserializationTest extends AnyFlatSpec with Matchers {
  import ManifestDeserializationTest.*

  behavior of "manifest class resolution during deserialization"

  private def newBackend(): KryoSerializerBackend = {
    val kryo = new serializer.ScalaKryo(new DefaultClassResolver(), new MapReferenceResolver())
    kryo.setReferences(true)
    kryo.setRegistrationRequired(false)
    // support deserialization of classes without no-arg constructors - as configured by KryoSerializer
    val instStrategy = kryo.getInstantiatorStrategy.asInstanceOf[DefaultInstantiatorStrategy]
    instStrategy.setFallbackInstantiatorStrategy(new StdInstantiatorStrategy())
    kryo.setInstantiatorStrategy(instStrategy)
    new KryoSerializerBackend(kryo, 4096, -1, useManifest = true, useUnsafe = false)(LoggerFactory.getLogger(getClass), getClass.getClassLoader)
  }

  "KryoSerializerBackend" should "roundtrip with a valid manifest from an array" in {
    val backend = newBackend()
    val bytes = backend.toBinary(sample)
    backend.fromBinary(bytes, Some(classOf[Sample])) shouldBe sample
  }

  it should "roundtrip with a valid manifest from a buffer" in {
    val backend = newBackend()
    val bytes = backend.toBinary(sample)
    backend.fromBinary(ByteBuffer.wrap(bytes), Some(classOf[Sample].getName)) shouldBe sample
  }

  it should "fail with the manifest class name and cause when the class cannot be loaded" in {
    val backend = newBackend()
    val bytes = backend.toBinary(sample)
    val e = intercept[RuntimeException](backend.fromBinary(ByteBuffer.wrap(bytes), Some("no.such.Class")))
    e.getMessage should include("no.such.Class")
    e.getCause shouldBe a[ClassNotFoundException]
  }

  it should "fail distinctly when no manifest is provided" in {
    val backend = newBackend()
    val bytes = backend.toBinary(sample)
    val e = intercept[RuntimeException](backend.fromBinary(ByteBuffer.wrap(bytes), None))
    e.getMessage should include("unknown class")
    e.getCause shouldBe null
  }
}

private class ManifestTestSerializer(config: com.typesafe.config.Config, classLoader: ClassLoader) extends KryoSerializer(config, classLoader) {
  override protected def configKey: String = "scala-kryo-serialization"
  override protected[kryo] def useManifest: Boolean = true
  override protected[kryo] def prepareKryoInitializer(initializer: DefaultKryoInitializer): Unit = ()

  def serializeToBuffer(obj: Any, buf: ByteBuffer): scala.util.Try[Unit] = scala.util.Try(toBinaryInternal(obj, buf))
  def deserializeFromBuffer(buf: ByteBuffer, manifest: Option[String]): scala.util.Try[AnyRef] = scala.util.Try(fromBinaryInternal(buf, manifest))
}

class ManifestSerializerApiTest extends AnyFlatSpec with Matchers {
  import ManifestDeserializationTest.*

  behavior of "manifest class resolution through the serializer api with transformations enabled"

  private val serializer = {
    val config = ConfigFactory.parseString(
      """
        |scala-kryo-serialization {
        |  post-serialization-transformations = lz4
        |}
        |""".stripMargin,
    ).withFallback(ConfigFactory.defaultReference())
    new ManifestTestSerializer(config, getClass.getClassLoader)
  }

  it should "roundtrip with a valid manifest" in {
    val bb = ByteBuffer.allocate(8192)
    serializer.serializeToBuffer(sample, bb)
    bb.flip()
    serializer.deserializeFromBuffer(bb, Some(classOf[Sample].getName)).get shouldBe sample
  }

  it should "surface manifest class-load failures with class name and cause" in {
    val bb = ByteBuffer.allocate(8192)
    serializer.serializeToBuffer(sample, bb)
    bb.flip()
    val failure = serializer.deserializeFromBuffer(bb, Some("no.such.Class"))
    failure.isFailure shouldBe true
    failure.failed.get.getMessage should include("no.such.Class")
    failure.failed.get.getCause shouldBe a[ClassNotFoundException]
  }
}

package io.altoo.serialization.kryo.scala

import com.typesafe.config.ConfigFactory
import org.scalatest.Inside
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.annotation.nowarn
import java.nio.{ByteBuffer, ByteOrder}
import scala.collection.{immutable, mutable}
import scala.collection.immutable.{HashMap, TreeMap}

object TransformationSerializationTest {
  private val defaultConfig =
    """
      |scala-kryo-serialization {
      |  type = "nograph"
      |  id-strategy = "incremental"
      |  kryo-reference-map = false
      |  buffer-size = 65536
      |  post-serialization-transformations = off
      |  implicit-registration-logging = true
      |  encryption {
      |    aes {
      |      key-provider = "io.altoo.serialization.kryo.scala.DefaultKeyProvider"
      |      mode = "AES/GCM/NoPadding"
      |      iv-length = 12
      |      password = "j68KkRjq21ykRGAQ"
      |      salt = "pepper"
      |    }
      |  }
      |}
      |""".stripMargin
}

class ZipTransformationserializerTest extends TransformationSerializationTest("Zip", "scala-kryo-serialization.post-serialization-transformations = deflate")
class Lz4TransformationserializerTest extends TransformationSerializationTest("LZ4", "scala-kryo-serialization.post-serialization-transformations = lz4")
class AESTransformationserializerTest extends TransformationSerializationTest("AES", "scala-kryo-serialization.post-serialization-transformations = aes")
class ZipAESTransformationserializerTest extends TransformationSerializationTest("ZipAES", """scala-kryo-serialization.post-serialization-transformations = "deflate,aes"""")
class LZ4AESTransformationserializerTest extends TransformationSerializationTest("LZ4AES", """scala-kryo-serialization.post-serialization-transformations = "lz4,aes"""")
class OffTransformationserializerTest extends TransformationSerializationTest("Off", "")
class UnsafeTransformationserializerTest extends TransformationSerializationTest("Unsafe", "scala-kryo-serialization.use-unsafe = true")
class UnsafeLZ4TransformationserializerTest extends TransformationSerializationTest("UnsafeLZ4",
      """
    |scala-kryo-serialization.use-unsafe = true
    |scala-kryo-serialization.post-serialization-transformations = lz4
    """.stripMargin)

//fails for scala 3
@nowarn("cat=deprecation")
@nowarn("msg=@nowarn annotation does not suppress any warnings")
@nowarn("msg=object AnyRefMap in package mutable is deprecated (since 2.13.16): Use `scala.collection.mutable.HashMap` instead for better performance.")
abstract class TransformationSerializationTest(name: String, testConfig: String) extends AnyFlatSpec with Matchers with Inside {
  private val config = ConfigFactory.parseString(testConfig)
    .withFallback(ConfigFactory.parseString(TransformationSerializationTest.defaultConfig))
    .withFallback(ConfigFactory.defaultReference())

  private val serializer = new ScalaKryoSerializer(config, getClass.getClassLoader)

  behavior of s"$name transformation serializer"

  it should "serialize and deserialize immutable TreeMap[String,Any] successfully" in {
    val tm = TreeMap[String, Any](
      "foo" -> 123.3,
      "bar" -> "something as a text",
      "baz" -> null,
      "boom" -> true,
      "hash" -> HashMap[Int, Int](1 -> 200, 2 -> 300, 500 -> 3),
    )

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[TreeMap[String, Any]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb)
    bb.flip()

    val bufferDeserialized = serializer.deserialize[TreeMap[String, Any]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "serialize and deserialize immutable HashMap[String,Any] successfully" in {
    val tm = HashMap[String, Any](
      "foo" -> 123.3,
      "bar" -> "something as a text",
      "baz" -> null,
      "boom" -> true,
      "hash" -> HashMap[Int, Int](1 -> 200, 2 -> 300, 500 -> 3),
    )

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[HashMap[String, Any]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[HashMap[String, Any]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "serialize and deserialize mutable AnyRefMap[String,Any] successfully" in {
    val r = new scala.util.Random(0L)
    val tm = mutable.AnyRefMap[String, Any](
      "foo" -> r.nextDouble(),
      "bar" -> "foo,bar,baz",
      "baz" -> 124L,
      "hash" -> HashMap[Int, Int](r.nextInt() -> r.nextInt(), 5 -> 500, 10 -> r.nextInt()),
    )

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[mutable.AnyRefMap[String, Any]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[mutable.AnyRefMap[String, Any]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "serialize and deserialize mutable HashMap[String,Any] successfully" in {
    val tm = scala.collection.mutable.HashMap[String, Any](
      "foo" -> 123.3,
      "bar" -> "something as a text",
      "baz" -> null,
      "boom" -> true,
      "hash" -> HashMap[Int, Int](1 -> 200, 2 -> 300, 500 -> 3),
    )

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[mutable.HashMap[String, Any]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[mutable.HashMap[String, Any]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  // Sets
  it should "serialize and deserialize immutable HashSet[String] successfully" in {
    val tm = scala.collection.immutable.HashSet[String]("foo", "bar", "baz", "boom")

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[immutable.HashSet[String]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[immutable.HashSet[String]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "serialize and deserialize immutable TreeSet[String] successfully" in {
    val tm = scala.collection.immutable.TreeSet[String]("foo", "bar", "baz", "boom")

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[immutable.TreeSet[String]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[immutable.TreeSet[String]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "serialize and deserialize mutable HashSet[String] successfully" in {
    val tm = scala.collection.mutable.HashSet[String]("foo", "bar", "baz", "boom")

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[mutable.HashSet[String]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[mutable.HashSet[String]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "serialize and deserialize mutable TreeSet[String] successfully" in {
    val tm = scala.collection.mutable.TreeSet[String]("foo", "bar", "baz", "boom")

    val serialized = serializer.serialize(tm).get
    val deserialized = serializer.deserialize[mutable.TreeSet[String]](serialized)
    deserialized shouldBe util.Success(tm)

    val bb = ByteBuffer.allocate(serialized.length * 2)

    serializer.serialize(tm, bb) shouldBe a[util.Success[?]]
    bb.flip()

    val bufferDeserialized = serializer.deserialize[mutable.TreeSet[String]](bb)
    bufferDeserialized shouldBe util.Success(tm)
  }

  it should "not change the byte order of the caller's buffer" in {
    val tm = TreeMap[String, Any]("foo" -> 123.3, "bar" -> "text")

    // JDK default order must survive the roundtrip: transformers used to flip buffers to little-endian
    val bigEndian = ByteBuffer.allocate(65536)
    serializer.serialize(tm, bigEndian) shouldBe a[util.Success[?]]
    bigEndian.order() shouldBe ByteOrder.BIG_ENDIAN
    bigEndian.flip()
    serializer.deserialize[TreeMap[String, Any]](bigEndian) shouldBe util.Success(tm)
    bigEndian.order() shouldBe ByteOrder.BIG_ENDIAN

    // little-endian is the hostile case: headers must be decoded with their pinned order and
    // writing must leave the caller's buffer order untouched
    val littleEndian = ByteBuffer.allocate(65536).order(ByteOrder.LITTLE_ENDIAN)
    serializer.serialize(tm, littleEndian) shouldBe a[util.Success[?]]
    littleEndian.order() shouldBe ByteOrder.LITTLE_ENDIAN
    littleEndian.flip()
    serializer.deserialize[TreeMap[String, Any]](littleEndian) shouldBe util.Success(tm)
    littleEndian.order() shouldBe ByteOrder.LITTLE_ENDIAN
  }
}

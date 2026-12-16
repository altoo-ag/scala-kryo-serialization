package io.altoo.serialization.kryo.scala

import com.typesafe.config.ConfigFactory
import net.jpountz.lz4.LZ4Exception
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer

class CompressionSizeLimitTest extends AnyFlatSpec with Matchers {
  behavior of "compression transformer size limit"

  private val payload = "some reasonably long test payload for compression" * 8

  private def patchSize(bytes: Array[Byte], size: Int): Array[Byte] = {
    val patched = bytes.clone
    patched(0) = (size & 0xFF).toByte
    patched(1) = (size >> 8 & 0xFF).toByte
    patched(2) = (size >> 16 & 0xFF).toByte
    patched(3) = (size >> 24 & 0xFF).toByte
    patched
  }

  private def roundTrip(compressor: Transformer): Unit = {
    val compressed = compressor.toBinary(payload.getBytes("UTF-8"))
    new String(compressor.fromBinary(ByteBuffer.wrap(compressed)), "UTF-8") shouldBe payload
  }

  private def rejectHostileHeader(compressor: Transformer): Unit = {
    val compressed = compressor.toBinary(payload.getBytes("UTF-8"))
    an[IllegalArgumentException] should be thrownBy
    compressor.fromBinary(ByteBuffer.wrap(patchSize(compressed, Int.MaxValue)))
    an[IllegalArgumentException] should be thrownBy
    compressor.fromBinary(ByteBuffer.wrap(patchSize(compressed, -1)))
  }

  private def rejectHonestOversize(compressor: Transformer, limited: Transformer): Unit = {
    val compressed = compressor.toBinary(payload.getBytes("UTF-8"))
    an[IllegalArgumentException] should be thrownBy limited.fromBinary(ByteBuffer.wrap(compressed))
  }

  private def rejectOversizedDeclaration(compressor: Transformer): Unit = {
    val raw = payload.getBytes("UTF-8")
    val compressed = compressor.toBinary(raw)
    an[IllegalArgumentException] should be thrownBy
    compressor.fromBinary(ByteBuffer.wrap(patchSize(compressed, raw.length + 1)))
  }

  private def rejectUndersizedDeclaration(compressor: Transformer): Unit = {
    val raw = payload.getBytes("UTF-8")
    val compressed = compressor.toBinary(raw)
    an[IllegalArgumentException] should be thrownBy
    compressor.fromBinary(ByteBuffer.wrap(patchSize(compressed, raw.length - 1)))
  }

  "LZ4KryoCompressor" should "roundtrip payloads within the limit" in roundTrip(new LZ4KryoCompressor(1024))
  it should "reject hostile and negative declared sizes" in rejectHostileHeader(new LZ4KryoCompressor(1024))
  it should "reject honest payloads above the limit" in rejectHonestOversize(new LZ4KryoCompressor(Int.MaxValue), new LZ4KryoCompressor(128))
  it should "reject declared sizes exceeding the decompressed content" in rejectOversizedDeclaration(new LZ4KryoCompressor(-1))
  it should "reject declared sizes smaller than the decompressed content" in {
    val raw = payload.getBytes("UTF-8")
    val compressed = new LZ4KryoCompressor(-1).toBinary(raw)
    an[LZ4Exception] should be thrownBy
    new LZ4KryoCompressor(-1).fromBinary(ByteBuffer.wrap(patchSize(compressed, raw.length - 1)))
  }
  it should "allow any size when the limit is disabled" in roundTrip(new LZ4KryoCompressor(-1))

  "ZipKryoCompressor" should "roundtrip payloads within the limit" in roundTrip(new ZipKryoCompressor(1024))
  it should "reject hostile and negative declared sizes" in rejectHostileHeader(new ZipKryoCompressor(1024))
  it should "reject honest payloads above the limit" in rejectHonestOversize(new ZipKryoCompressor(Int.MaxValue), new ZipKryoCompressor(128))
  it should "reject declared sizes exceeding the decompressed content" in rejectOversizedDeclaration(new ZipKryoCompressor(-1))
  it should "reject declared sizes smaller than the decompressed content" in rejectUndersizedDeclaration(new ZipKryoCompressor(-1))
  it should "allow any size when the limit is disabled" in roundTrip(new ZipKryoCompressor(-1))

  "configured serializer" should "apply the limit on deserialization" in {
    val config = ConfigFactory.parseString(
      """
        |scala-kryo-serialization {
        |  post-serialization-transformations = lz4
        |  max-decompressed-size = 64
        |}
        |""".stripMargin,
    ).withFallback(ConfigFactory.defaultReference())
    val serializer = new ScalaKryoSerializer(config, getClass.getClassLoader)

    val serialized = serializer.serialize(List(1 to 64: _*)).get
    serializer.deserialize[List[Int]](serialized) shouldBe a[util.Failure[?]]
  }
}

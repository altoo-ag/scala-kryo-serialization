package io.altoo.serialization.kryo.scala

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.{ByteBuffer, ByteOrder}

class TransformerBufferOrderTest extends AnyFlatSpec with Matchers {
  behavior of "transformer buffer byte order"

  private val payload = ("some reasonably long test payload for compression" * 8).getBytes("UTF-8")

  private val transformations = List(
    new LZ4KryoCompressor(-1),
    new ZipKryoCompressor(-1),
    new KryoCryptographer("0123456789abcdef".getBytes("UTF-8"), "AES/GCM/NoPadding", 12),
  )

  it should "write into and read from a big-endian buffer without changing its order" in {
    transformations.foreach { transformer =>
      val expected = transformer.toBinary(payload)
      val buffer = ByteBuffer.allocate(expected.length + 16)

      transformer.toBinary(payload, buffer)
      buffer.order() shouldBe ByteOrder.BIG_ENDIAN
      buffer.position() shouldBe expected.length

      buffer.flip()
      transformer.fromBinary(buffer) shouldBe payload
    }
  }

  it should "write into a little-endian buffer without changing its order" in {
    transformations.foreach { transformer =>
      val expected = transformer.toBinary(payload)
      val buffer = ByteBuffer.allocate(expected.length + 16).order(ByteOrder.LITTLE_ENDIAN)

      transformer.toBinary(payload, buffer)
      buffer.order() shouldBe ByteOrder.LITTLE_ENDIAN
      buffer.position() shouldBe expected.length

      buffer.flip()
      transformer.fromBinary(buffer) shouldBe payload
    }
  }

  it should "decode array-path output from a little-endian buffer without changing its order" in {
    transformations.foreach { transformer =>
      val buffer = ByteBuffer.wrap(transformer.toBinary(payload)).order(ByteOrder.LITTLE_ENDIAN)

      transformer.fromBinary(buffer) shouldBe payload
      buffer.order() shouldBe ByteOrder.LITTLE_ENDIAN
    }
  }
}

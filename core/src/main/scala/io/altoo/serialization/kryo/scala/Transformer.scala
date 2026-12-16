package io.altoo.serialization.kryo.scala

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.{Deflater, Inflater}
import javax.crypto.Cipher
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}
import net.jpountz.lz4.{LZ4Exception, LZ4Factory}

import scala.collection.mutable

private[kryo] class KryoTransformer(transformations: List[Transformer]) {
  private[this] val toPipeLine = transformations.map(x => x.toBinary(_: Array[Byte])).reduceLeftOption(_.andThen(_)).getOrElse(identity(_: Array[Byte]))
  private[this] val fromPipeLine = transformations.map(x => x.fromBinary(_: Array[Byte])).reverse.reduceLeftOption(_.andThen(_)).getOrElse(identity(_: Array[Byte]))

  private[this] val toBufferPipeline: (Array[Byte], ByteBuffer) => Unit = transformations match {
    case Nil                => (_, _) => throw new UnsupportedOperationException("Should be optimized away")
    case transformer :: Nil => transformer.toBinary
    case transformations    =>
      val pipeline = transformations.init.map(x => x.toBinary(_: Array[Byte])).reduceLeft(_.andThen(_))
      val lastTransformation = transformations.last
      (in, out) => lastTransformation.toBinary(pipeline(in), out)
  }

  private[this] val fromBufferPipeline: ByteBuffer => Array[Byte] = transformations match {
    case Nil                => _ => throw new UnsupportedOperationException("Should be optimized away")
    case transformer :: Nil => transformer.fromBinary
    case transformations    =>
      val pipeline = transformations.init.reverse.map(x => x.fromBinary(_: Array[Byte])).reduceLeft(_.andThen(_))
      val lastTransformation = transformations.last
      in => pipeline(lastTransformation.fromBinary(in))
  }

  val isIdentity: Boolean = transformations.isEmpty

  def toBinary(inputBuff: Array[Byte]): Array[Byte] = {
    toPipeLine(inputBuff)
  }

  def toBinary(inputBuff: Array[Byte], outputBuff: ByteBuffer): Unit = {
    toBufferPipeline(inputBuff, outputBuff)
  }

  def fromBinary(inputBuff: Array[Byte]): Array[Byte] = {
    fromPipeLine(inputBuff)
  }

  def fromBinary(inputBuff: ByteBuffer): Array[Byte] = {
    fromBufferPipeline(inputBuff)
  }
}

trait Transformer {
  def toBinary(inputBuff: Array[Byte]): Array[Byte]

  def toBinary(inputBuff: Array[Byte], outputBuff: ByteBuffer): Unit = outputBuff.put(toBinary(inputBuff))

  def fromBinary(inputBuff: Array[Byte]): Array[Byte]

  def fromBinary(inputBuff: ByteBuffer): Array[Byte] = {
    val in = new Array[Byte](inputBuff.remaining())
    inputBuff.get(in)
    fromBinary(in)
  }

  // Headers are encoded with explicit byte arithmetic: ByteBuffer.order(...) reconfigures the buffer
  // itself, which must not be done to caller-owned buffers, and a fixed order pins the wire format
  // independent of whatever order a caller's buffer happens to carry.
  protected def putIntLE(buff: ByteBuffer, value: Int): Unit = {
    buff.put((value & 0xFF).toByte)
    buff.put((value >> 8 & 0xFF).toByte)
    buff.put((value >> 16 & 0xFF).toByte)
    buff.put((value >> 24 & 0xFF).toByte)
  }

  protected def getIntLE(buff: ByteBuffer): Int =
    (buff.get & 0xFF) | ((buff.get & 0xFF) << 8) | ((buff.get & 0xFF) << 16) | ((buff.get & 0xFF) << 24)

  protected def putIntBE(buff: ByteBuffer, value: Int): Unit = {
    buff.put((value >> 24 & 0xFF).toByte)
    buff.put((value >> 16 & 0xFF).toByte)
    buff.put((value >> 8 & 0xFF).toByte)
    buff.put((value & 0xFF).toByte)
  }

  protected def getIntBE(buff: ByteBuffer): Int =
    ((buff.get & 0xFF) << 24) | ((buff.get & 0xFF) << 16) | ((buff.get & 0xFF) << 8) | (buff.get & 0xFF)
}

class LZ4KryoCompressor(maxDecompressedSize: Int) extends Transformer {
  private lazy val lz4factory = LZ4Factory.fastestInstance

  private def validateSize(size: Int): Unit = {
    if (size < 0) throw new IllegalArgumentException(s"Declared decompressed size is negative: $size")
    if (maxDecompressedSize >= 0 && size > maxDecompressedSize)
      throw new IllegalArgumentException(s"Declared decompressed size $size exceeds the configured limit of $maxDecompressedSize")
  }

  override def toBinary(inputBuff: Array[Byte]): Array[Byte] = {
    val inputSize = inputBuff.length
    val lz4 = lz4factory.fastCompressor
    val maxOutputSize = lz4.maxCompressedLength(inputSize)
    val outputBuff = new Array[Byte](maxOutputSize + 4)
    val outputSize = lz4.compress(inputBuff, 0, inputSize, outputBuff, 4, maxOutputSize)

    // encode 32 bit length in the first bytes
    outputBuff(0) = (inputSize & 0xFF).toByte
    outputBuff(1) = (inputSize >> 8 & 0xFF).toByte
    outputBuff(2) = (inputSize >> 16 & 0xFF).toByte
    outputBuff(3) = (inputSize >> 24 & 0xFF).toByte
    val result = new Array[Byte](outputSize + 4)
    System.arraycopy(outputBuff, 0, result, 0, outputSize + 4)
    result
  }

  override def toBinary(inputBuff: Array[Byte], outputBuff: ByteBuffer): Unit = {
    val inputSize = inputBuff.length
    val lz4 = lz4factory.fastCompressor
    // encode 32 bit length in the first bytes
    putIntLE(outputBuff, inputSize)
    try {
      lz4.compress(ByteBuffer.wrap(inputBuff), outputBuff)
    } catch {
      case e: LZ4Exception =>
        throw new RuntimeException(s"Compression failed for input buffer size: ${inputBuff.length} and output buffer size: ${outputBuff.capacity()}", e)
    }
  }

  override def fromBinary(inputBuff: Array[Byte]): Array[Byte] = {
    fromBinary(ByteBuffer.wrap(inputBuff))
  }

  override def fromBinary(inputBuff: ByteBuffer): Array[Byte] = {
    // the first 4 bytes are the original size
    val size = getIntLE(inputBuff)
    validateSize(size)
    // the safe decompressor bounds the output by the declared size, the fast one trusts it and
    // would overflow the buffer for hostile payloads declaring less than they decompress to
    val lz4 = lz4factory.safeDecompressor()
    val outputBuff = new Array[Byte](size)
    val written = lz4.decompress(inputBuff, inputBuff.position(), inputBuff.remaining(), ByteBuffer.wrap(outputBuff), 0, size)
    if (written != size)
      throw new IllegalArgumentException(s"Decompressed $written bytes but declared decompressed size was $size")
    outputBuff
  }
}

class ZipKryoCompressor(maxDecompressedSize: Int) extends Transformer {

  private def validateSize(size: Int): Unit = {
    if (size < 0) throw new IllegalArgumentException(s"Declared decompressed size is negative: $size")
    if (maxDecompressedSize >= 0 && size > maxDecompressedSize)
      throw new IllegalArgumentException(s"Declared decompressed size $size exceeds the configured limit of $maxDecompressedSize")
  }

  override def toBinary(inputBuff: Array[Byte]): Array[Byte] = {
    val deflater = new Deflater(Deflater.BEST_SPEED)
    val inputSize = inputBuff.length
    val outputBuff = new mutable.ArrayBuilder.ofByte
    outputBuff += (inputSize & 0xFF).toByte
    outputBuff += (inputSize >> 8 & 0xFF).toByte
    outputBuff += (inputSize >> 16 & 0xFF).toByte
    outputBuff += (inputSize >> 24 & 0xFF).toByte

    deflater.setInput(inputBuff)
    deflater.finish()
    val buff = new Array[Byte](4096)

    while (!deflater.finished) {
      val n = deflater.deflate(buff)
      outputBuff ++= (if (n == buff.length) buff else buff.take(n))
    }
    deflater.end()
    outputBuff.result()
  }

  override def toBinary(inputBuff: Array[Byte], outputBuff: ByteBuffer): Unit = {
    val deflater = new Deflater(Deflater.BEST_SPEED)
    val inputSize = inputBuff.length
    putIntLE(outputBuff, inputSize)
    try {
      deflater.setInput(inputBuff)
      deflater.finish()
      // a full output buffer makes deflate return 0 without error - bailing out instead of silently truncating the stream
      while (!deflater.finished) {
        if (deflater.deflate(outputBuff) == 0 && !deflater.finished)
          throw new RuntimeException(s"Compression failed for input buffer size: ${inputBuff.length} and output buffer size: ${outputBuff.capacity()}")
      }
    } finally deflater.end()
  }

  override def fromBinary(inputBuff: Array[Byte]): Array[Byte] = {
    fromBinary(ByteBuffer.wrap(inputBuff))
  }

  override def fromBinary(inputBuff: ByteBuffer): Array[Byte] = {
    val inflater = new Inflater()
    val size = getIntLE(inputBuff)
    validateSize(size)
    val outputBuff = new Array[Byte](size)
    inflater.setInput(inputBuff)
    val written = inflater.inflate(ByteBuffer.wrap(outputBuff))
    val complete = inflater.finished
    inflater.end()
    if (written != size)
      throw new IllegalArgumentException(s"Decompressed $written bytes but declared decompressed size was $size")
    if (!complete)
      throw new IllegalArgumentException(s"Declared decompressed size $size is smaller than the compressed payload")
    outputBuff
  }
}

class KryoCryptographer(key: Array[Byte], mode: String, ivLength: Int) extends Transformer {
  private final val AuthTagLength = 128

  if (ivLength < 12 || ivLength >= 16) {
    throw new IllegalStateException("invalid iv length")
  }

  private[this] val keySpec = new SecretKeySpec(key, "AES")
  private lazy val random = new SecureRandom()

  override def toBinary(plaintext: Array[Byte]): Array[Byte] = {
    val cipher = Cipher.getInstance(mode)
    // fill randomized IV
    val iv = new Array[Byte](ivLength)
    random.nextBytes(iv)
    // set up encryption
    val parameterSpec = new GCMParameterSpec(AuthTagLength, iv)
    cipher.init(Cipher.ENCRYPT_MODE, keySpec, parameterSpec)
    val ciphertext = cipher.doFinal(plaintext)
    // concat IV length, IV and ciphertext
    val byteBuffer = ByteBuffer.allocate(4 + iv.length + ciphertext.length)
    byteBuffer.putInt(iv.length)
    byteBuffer.put(iv)
    byteBuffer.put(ciphertext)
    byteBuffer.array // output
  }

  override def toBinary(inputBuff: Array[Byte], outputBuff: ByteBuffer): Unit = {
    val cipher = Cipher.getInstance(mode)
    // fill randomized IV
    val iv = new Array[Byte](ivLength)
    random.nextBytes(iv)
    // set up encryption
    val parameterSpec = new GCMParameterSpec(AuthTagLength, iv)
    cipher.init(Cipher.ENCRYPT_MODE, keySpec, parameterSpec)
    // concat IV length, IV and ciphertext
    putIntBE(outputBuff, iv.length)
    outputBuff.put(iv)
    cipher.doFinal(ByteBuffer.wrap(inputBuff), outputBuff)
  }

  override def fromBinary(input: Array[Byte]): Array[Byte] = {
    fromBinary(ByteBuffer.wrap(input))
  }

  override def fromBinary(inputBuff: ByteBuffer): Array[Byte] = {
    val cipher = Cipher.getInstance(mode)
    // extract IV length, IV and ciphertext
    val ivLength = getIntBE(inputBuff)
    if (ivLength < 12 || ivLength >= 16) { // check input parameter to protect against attacks
      throw new IllegalStateException("invalid iv length")
    }
    val iv = new Array[Byte](ivLength)
    inputBuff.get(iv)
    // set up decryption
    val parameterSpec = new GCMParameterSpec(AuthTagLength, iv)
    cipher.init(Cipher.DECRYPT_MODE, keySpec, parameterSpec)
    val plaintext = new Array[Byte](cipher.getOutputSize(inputBuff.remaining()))
    val n = cipher.doFinal(inputBuff, ByteBuffer.wrap(plaintext))
    if (n == plaintext.length) plaintext else plaintext.take(n)
  }
}

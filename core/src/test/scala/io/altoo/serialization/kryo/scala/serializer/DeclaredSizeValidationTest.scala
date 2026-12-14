package io.altoo.serialization.kryo.scala.serializer

import com.esotericsoftware.kryo.kryo5.Kryo
import com.esotericsoftware.kryo.kryo5.KryoException
import com.esotericsoftware.kryo.kryo5.Serializer
import com.esotericsoftware.kryo.kryo5.io.{Input, Output}
import com.esotericsoftware.kryo.kryo5.objenesis.strategy.StdInstantiatorStrategy
import com.esotericsoftware.kryo.kryo5.util.{DefaultClassResolver, DefaultInstantiatorStrategy, MapReferenceResolver}
import io.altoo.serialization.kryo.scala.DefaultKryoInitializer
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/**
 * Verifies declared collection sizes read from the input are validated before being used for allocation,
 * mirroring the hardening kryo 5.7 applies to its own collection serializers.
 * Without it a tiny hostile payload declaring a huge collection size forces a large allocation before failing.
 */
class DeclaredSizeValidationTest extends AnyFlatSpec with Matchers {
  behavior of "declared size validation of custom scala collection serializers"

  private def newKryo(): Kryo = {
    val kryo = new ScalaKryo(new DefaultClassResolver(), new MapReferenceResolver())
    kryo.setReferences(true)
    kryo.setRegistrationRequired(false)
    // support deserialization of classes without no-arg constructors - as configured by KryoSerializer
    val instStrategy = kryo.getInstantiatorStrategy.asInstanceOf[DefaultInstantiatorStrategy]
    instStrategy.setFallbackInstantiatorStrategy(new StdInstantiatorStrategy())
    kryo.setInstantiatorStrategy(instStrategy)
    new DefaultKryoInitializer().init(kryo)
    kryo
  }

  private def serialize(kryo: Kryo, obj: AnyRef): Array[Byte] = {
    val output = new Output(4096)
    try {
      kryo.writeClassAndObject(output, obj)
      output.toBytes
    } finally output.close()
  }

  private def cases: Seq[(Class[?], AnyRef)] = Seq(
    (classOf[ScalaMutableMapSerializer], scala.collection.mutable.HashMap(1 -> 1, 2 -> 2, 3 -> 3, 4 -> 4, 5 -> 5)),
    (classOf[ScalaImmutableMapSerializer], scala.collection.immutable.HashMap(1 -> 1, 2 -> 2, 3 -> 3, 4 -> 4, 5 -> 5)),
    (classOf[ScalaSortedMapSerializer], scala.collection.immutable.TreeMap(1 -> 1, 2 -> 2, 3 -> 3, 4 -> 4, 5 -> 5)),
    (classOf[ScalaImmutableSetSerializer], scala.collection.immutable.HashSet(1, 2, 3, 4, 5)),
    (classOf[ScalaImmutableSortedSetSerializer], scala.collection.immutable.TreeSet(1, 2, 3, 4, 5)),
    (classOf[ScalaMutableSetSerializer], scala.collection.mutable.HashSet(1, 2, 3, 4, 5)),
    (classOf[ScalaMutableSortedSetSerializer], scala.collection.mutable.TreeSet(1, 2, 3, 4, 5)),
    (classOf[ScalaCollectionSerializer], List(1, 2, 3, 4, 5)),
  )

  cases.foreach { case (serializerClass, obj) =>
    it should s"clamp declared sizes read by ${serializerClass.getSimpleName}" in {
      val kryo = newKryo()
      val serializer = kryo.getRegistration(obj.getClass).getSerializer.asInstanceOf[Serializer[AnyRef]]
      serializer.getClass shouldBe serializerClass

      // honest data is unaffected by clamping
      kryo.readClassAndObject(new Input(serialize(kryo, obj))) shouldBe obj

      // a declared size above maxArraySize is rejected before any allocation
      // the payload is just the size varint - a single byte for 100 - and nothing else
      val input = new Input(Array[Byte](100.toByte))
      input.setMaxArraySize(10)
      intercept[KryoException](serializer.read(kryo, input, obj.getClass)).getMessage should include("maxArraySize")
    }
  }
}

package io.altoo.serialization.kryo.scala

import com.typesafe.config.ConfigFactory
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer

object BasicSerializationTest {

  private val config =
    s"""
       |scala-kryo-serialization {
       |  trace = true
       |  id-strategy = "incremental"
       |  implicit-registration-logging = true
       |  post-serialization-transformations = off
       |}
       |""".stripMargin
}

class BasicSerializationTest extends AnyFlatSpec with Matchers {
  private val config = ConfigFactory.parseString(BasicSerializationTest.config).withFallback(ConfigFactory.defaultReference())
  private val serializer = new ScalaKryoSerializer(config, getClass.getClassLoader)

  private val testList: List[Int] = List(1 to 40: _*)

  behavior of "KryoSerializer"

  it should "serialize and deserialize lists" in {
    // Check serialization/deserialization
    val serialized = serializer.serialize(testList).get

    val deserialized = serializer.deserialize[List[Int]](serialized)
    deserialized shouldBe util.Success(testList)

    // Check buffer serialization/deserialization
    val bb = ByteBuffer.allocate(testList.length * 8)

    serializer.serialize(testList, bb)
    bb.flip()
    val bufferDeserialized = serializer.deserialize[List[Int]](bb)
    bufferDeserialized shouldBe util.Success(testList)
  }

  it should "serialize and deserialize int" in {
    // Check serialization/deserialization
    val serialized = serializer.serialize(5).get

    val deserialized = serializer.deserialize[Int](serialized)
    deserialized shouldBe util.Success(5)
  }

  it should "serialize and deserialize unmodifiable and synchronized java collections" in {
    val map = new java.util.HashMap[String, Int]()
    map.put("a", 1)
    map.put("b", 2)
    val unmodifiableList = java.util.Collections.unmodifiableList(java.util.Arrays.asList("a", "b", "c"))
    val unmodifiableMap = java.util.Collections.unmodifiableMap(map)
    val synchronizedMap = java.util.Collections.synchronizedMap(new java.util.HashMap[String, Int](map))
    val unmodifiableNavigableSet = java.util.Collections.unmodifiableNavigableSet(new java.util.TreeSet[String](java.util.List.of("b", "a", "c")))

    serializer.deserialize[AnyRef](serializer.serialize(unmodifiableList).get).get shouldBe unmodifiableList
    serializer.deserialize[AnyRef](serializer.serialize(unmodifiableMap).get).get shouldBe unmodifiableMap
    serializer.deserialize[AnyRef](serializer.serialize(synchronizedMap).get).get shouldBe synchronizedMap
    serializer.deserialize[AnyRef](serializer.serialize(unmodifiableNavigableSet).get).get shouldBe unmodifiableNavigableSet
  }
}

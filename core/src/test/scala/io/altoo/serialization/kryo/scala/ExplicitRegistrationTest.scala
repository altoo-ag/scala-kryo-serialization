package io.altoo.serialization.kryo.scala

import com.esotericsoftware.kryo.kryo5.Kryo
import com.esotericsoftware.kryo.kryo5.io.{Input, Output}
import com.esotericsoftware.kryo.kryo5.objenesis.strategy.StdInstantiatorStrategy
import com.esotericsoftware.kryo.kryo5.serializers.{SynchronizedCollectionSerializers, UnmodifiableCollectionSerializers}
import com.esotericsoftware.kryo.kryo5.util.{DefaultClassResolver, DefaultInstantiatorStrategy, MapReferenceResolver}
import io.altoo.serialization.kryo.scala.serializer.ScalaKryo
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.util.Collections

class ExplicitRegistrationTest extends AnyFlatSpec with Matchers {
  behavior of "explicit registration of JDK collection wrappers"

  // mirrors the recipe documented in the README for id-strategy = "explicit"
  private class WrapperRegistrationInitializer extends DefaultKryoInitializer {
    override def postInit(kryo: ScalaKryo): Unit = {
      UnmodifiableCollectionSerializers.register(kryo)
      SynchronizedCollectionSerializers.register(kryo)
    }
  }

  private def newKryo(): Kryo = {
    val kryo = new ScalaKryo(new DefaultClassResolver(), new MapReferenceResolver())
    kryo.setReferences(true)
    val instStrategy = kryo.getInstantiatorStrategy.asInstanceOf[DefaultInstantiatorStrategy]
    instStrategy.setFallbackInstantiatorStrategy(new StdInstantiatorStrategy())
    kryo.setInstantiatorStrategy(instStrategy)
    val initializer = new WrapperRegistrationInitializer
    initializer.preInit(kryo)
    initializer.init(kryo)
    kryo.setRegistrationRequired(true)
    initializer.postInit(kryo)
    kryo
  }

  // the wrapper classes in the fixed registration order applied by kryo 5.7.1 register(kryo)
  private def wrapperClasses: Seq[(String, Class[?])] = Seq(
    "unmodifiableCollection" -> Collections.unmodifiableCollection(Collections.singletonList("")).getClass,
    "unmodifiableRandomAccessList" -> Collections.unmodifiableList(new java.util.ArrayList[AnyRef]()).getClass,
    "unmodifiableList" -> Collections.unmodifiableList(new java.util.LinkedList[AnyRef]()).getClass,
    "unmodifiableSet" -> Collections.unmodifiableSet(new java.util.HashSet[AnyRef]()).getClass,
    "unmodifiableSortedSet" -> Collections.unmodifiableSortedSet(new java.util.TreeSet[AnyRef]()).getClass,
    "unmodifiableMap" -> Collections.unmodifiableMap(new java.util.HashMap[AnyRef, AnyRef]()).getClass,
    "unmodifiableSortedMap" -> Collections.unmodifiableSortedMap(new java.util.TreeMap[AnyRef, AnyRef]()).getClass,
    "unmodifiableNavigableSet" -> Collections.unmodifiableNavigableSet(new java.util.TreeSet[AnyRef]()).getClass,
    "unmodifiableNavigableMap" -> Collections.unmodifiableNavigableMap(new java.util.TreeMap[AnyRef, AnyRef]()).getClass,
    "synchronizedCollection" -> Collections.synchronizedCollection(Collections.singletonList("")).getClass,
    "synchronizedRandomAccessList" -> Collections.synchronizedList(new java.util.ArrayList[AnyRef]()).getClass,
    "synchronizedList" -> Collections.synchronizedList(new java.util.LinkedList[AnyRef]()).getClass,
    "synchronizedSet" -> Collections.synchronizedSet(new java.util.HashSet[AnyRef]()).getClass,
    "synchronizedSortedSet" -> Collections.synchronizedSortedSet(new java.util.TreeSet[AnyRef]()).getClass,
    "synchronizedMap" -> Collections.synchronizedMap(new java.util.HashMap[AnyRef, AnyRef]()).getClass,
    "synchronizedSortedMap" -> Collections.synchronizedSortedMap(new java.util.TreeMap[AnyRef, AnyRef]()).getClass,
    "synchronizedNavigableSet" -> Collections.synchronizedNavigableSet(new java.util.TreeSet[AnyRef]()).getClass,
    "synchronizedNavigableMap" -> Collections.synchronizedNavigableMap(new java.util.TreeMap[AnyRef, AnyRef]()).getClass,
  )

  // pins the fixed registration order applied by kryo 5.7.1 register(kryo): all 18 wrappers get
  // contiguous ids in the documented order. The absolute start depends on the preceding
  // registrations of the used scala version (kryo defaults plus the scala registrations of
  // initScalaSerializer), so only the relative order is the cross-node wire format invariant -
  // any reorder, insertion or removal within the wrappers shifts ids and fails here.
  it should "register the wrapper classes in the fixed documented order" in {
    val kryo = newKryo()
    val firstId = kryo.getRegistration(wrapperClasses.head._2).getId
    wrapperClasses.zipWithIndex.foreach { case ((name, clazz), i) =>
      withClue(name) {
        kryo.getRegistration(clazz).getId shouldBe firstId + i
      }
    }
  }

  it should "roundtrip wrappers under registration-required mode" in {
    val kryo = newKryo()
    // backing collections have to be registered explicitly like any user class in explicit mode
    kryo.register(classOf[java.util.ArrayList[?]])
    kryo.register(classOf[java.util.HashMap[?, ?]])
    kryo.register(classOf[java.util.TreeSet[?]])

    val map = new java.util.HashMap[String, String]()
    map.put("a", "1")
    map.put("b", "2")
    val treeSet = new java.util.TreeSet[String](java.util.Arrays.asList("a", "b"))

    def roundtrip(obj: AnyRef): AnyRef = {
      val output = new Output(4096)
      kryo.writeClassAndObject(output, obj)
      val bytes = output.toBytes
      output.close()
      kryo.readClassAndObject(new Input(bytes))
    }

    def list(values: String*): java.util.ArrayList[String] = {
      val l = new java.util.ArrayList[String]()
      l.addAll(java.util.Arrays.asList(values*))
      l
    }

    roundtrip(Collections.unmodifiableList(list("a", "b"))) shouldBe list("a", "b")
    roundtrip(Collections.unmodifiableMap(map)) shouldBe map
    roundtrip(Collections.unmodifiableNavigableSet(treeSet)) shouldBe treeSet
    roundtrip(Collections.synchronizedMap(map)) shouldBe map
    roundtrip(Collections.synchronizedList(list("a", "b"))) shouldBe list("a", "b")
  }
}

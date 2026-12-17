/**
 * *****************************************************************************
 * Copyright 2012 Roman Levenstein
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * ****************************************************************************
 */

package io.altoo.serialization.kryo.scala

import com.esotericsoftware.kryo.kryo5.Kryo
import com.esotericsoftware.kryo.kryo5.minlog.Log as MiniLog
import com.esotericsoftware.kryo.kryo5.objenesis.strategy.StdInstantiatorStrategy
import com.esotericsoftware.kryo.kryo5.util.*
import com.typesafe.config.Config
import io.altoo.serialization.kryo.scala.serializer.*
import org.slf4j.LoggerFactory

import java.nio.ByteBuffer
import scala.jdk.CollectionConverters.*
import scala.util.*

private[kryo] abstract class KryoSerializer(config: Config, classLoader: ClassLoader) {
  protected def configKey: String

  private val log = LoggerFactory.getLogger(getClass)
  private val settings = new KryoSerializationSettings(config.getConfig(configKey))

  locally {
    log.debug("Got mappings: {}", settings.classNameMappings)
    log.debug("Got classnames for incremental strategy: {}", settings.classNames)
    log.debug("Got buffer-size: {}", settings.bufferSize)
    log.debug("Got max-buffer-size: {}", settings.maxBufferSize)
    log.debug("Got id strategy: {}", settings.idStrategy)
    log.debug("Got serializer type: {}", settings.serializerType)
    log.debug("Got implicit registration logging: {}", settings.implicitRegistrationLogging)
    log.debug("Got use unsafe: {}", settings.useUnsafe)
    log.debug("Got serializer configuration class: {}", settings.kryoInitializer)
    log.debug("Got encryption settings: {}", settings.encryptionSettings)
    log.debug("Got transformations: {}", settings.postSerTransformations)
    log.debug("Got max-decompressed-size: {}", settings.maxDecompressedSize)
    log.debug("Got resolveSubclasses: {}", settings.resolveSubclasses)
    log.debug("Got serializer-cache: {}", settings.serializerCache)
  }

  if (settings.kryoTrace)
    MiniLog.TRACE()

  private val kryoInitializerClass: Class[? <: DefaultKryoInitializer] =
    ReflectionHelper.getClassFor(settings.kryoInitializer, classLoader) match {
      case Success(clazz) if classOf[DefaultKryoInitializer].isAssignableFrom(clazz) => clazz.asSubclass(classOf[DefaultKryoInitializer])
      case Success(clazz)                                                            =>
        log.error("Configured class {} does not extend DefaultKryoInitializer", clazz)
        throw new IllegalStateException(s"Configured class $clazz does not extend DefaultKryoInitializer")
      case Failure(e) =>
        log.error("Class could not be loaded: {} ", settings.kryoInitializer)
        throw e
    }

  private val aesKeyProviderClass: Option[Class[? <: DefaultKeyProvider]] =
    settings.encryptionSettings.map(c =>
      ReflectionHelper.getClassFor(c.keyProvider, classLoader) match {
        case Success(clazz) if classOf[DefaultKeyProvider].isAssignableFrom(clazz) => clazz.asSubclass(classOf[DefaultKeyProvider])
        case Success(clazz)                                                        =>
          log.error("Configured class {} does not extend DefaultKeyProvider", clazz)
          throw new IllegalStateException(s"Configured class $clazz does not extend DefaultKeyProvider")
        case Failure(e) =>
          log.error("Class could not be loaded: {} ", c.keyProvider)
          throw e
      },
    )

  protected[kryo] def useManifest: Boolean
  protected[kryo] def prepareKryoInitializer(initializer: DefaultKryoInitializer): Unit

  private val transform: String => Option[Transformer] = {
    case "off"     => None
    case "lz4"     => Some(new LZ4KryoCompressor(settings.maxDecompressedSize))
    case "deflate" => Some(new ZipKryoCompressor(settings.maxDecompressedSize))
    case "aes"     => settings.encryptionSettings match {
        case Some(es) if es.aesMode.contains("GCM") =>
          Some(new KryoCryptographer(aesKeyProviderClass.get.getDeclaredConstructor().newInstance().aesKey(config.getConfig(configKey)), es.aesMode, es.aesIvLength))
        case Some(es) =>
          throw new IllegalStateException(s"Mode ${es.aesMode} is not supported for 'aes'")
        case None =>
          throw new IllegalStateException("Encryption transformation selected but encryption has not been configured")
      }
    case x => throw new IllegalStateException(s"Could not recognise the transformer: [$x]")
  }

  private val kryoTransformer = new KryoTransformer(settings.postSerTransformations.split(",").toList.flatMap(transform(_).toList))

  // serializer pool to delegate actual serialization
  // open for test access
  val serializerPool: AbstractSerializerCache = {
    val newInstance: () => KryoSerializerBackend =
      () => new KryoSerializerBackend(getKryo(settings.idStrategy, settings.serializerType), settings.bufferSize, settings.maxBufferSize, useManifest, settings.useUnsafe)(log, classLoader)
    settings.serializerCache match {
      case "queue"       => new QueueBasedSerializerCache(settings, classLoader, newInstance)
      case "threadlocal" => new ThreadLocalSerializerCache(settings, classLoader, newInstance)
      case "nocache"     => new NoCacheSerializerCache(settings, classLoader, newInstance)
      case o             => throw new IllegalStateException(s"$o is no supported serializer cache.")
    }
  }

  // Delegate to a serializer backend
  protected def toBinaryInternal(obj: Any): Array[Byte] = {
    val ser = serializerPool.fetch()
    try {
      kryoTransformer.toBinary(ser.toBinary(obj))
    } finally {
      serializerPool.release(ser)
    }
  }

  protected def toBinaryInternal(obj: Any, buf: ByteBuffer): Unit = {
    val ser = serializerPool.fetch()
    try {
      if (kryoTransformer.isIdentity) {
        ser.toBinary(obj, buf)
      } else {
        kryoTransformer.toBinary(ser.toBinary(obj), buf)
      }
    } finally {
      serializerPool.release(ser)
    }
  }

  protected def fromBinaryInternal(bytes: Array[Byte], clazz: Option[Class[?]]): AnyRef = {
    val ser = serializerPool.fetch()
    try {
      ser.fromBinary(kryoTransformer.fromBinary(bytes), clazz)
    } finally {
      serializerPool.release(ser)
    }
  }

  protected def fromBinaryInternal(buf: ByteBuffer, manifest: Option[String]): AnyRef = {
    val ser = serializerPool.fetch()
    try {
      if (kryoTransformer.isIdentity) {
        ser.fromBinary(buf, manifest)
      } else if (useManifest) {
        manifest match {
          case Some(m) =>
            ReflectionHelper.getClassFor(m, classLoader) match {
              case Success(clazz) => ser.fromBinary(kryoTransformer.fromBinary(buf), Some(clazz))
              case Failure(e)     => throw new RuntimeException(s"Manifest class $m could not be loaded", e)
            }
          case None => ser.fromBinary(kryoTransformer.fromBinary(buf), None)
        }
      } else {
        ser.fromBinary(kryoTransformer.fromBinary(buf), None)
      }
    } finally {
      serializerPool.release(ser)
    }
  }

  // Initialization
  private def getKryo(strategy: String, serializerType: String): Kryo = {
    val initializer = kryoInitializerClass.getDeclaredConstructor().newInstance()
    prepareKryoInitializer(initializer)
    val referenceResolver = initializer.createReferenceResolver(settings)
    val classResolver = initializer.createClassResolver(settings)
    val kryo = new ScalaKryo(classResolver, referenceResolver)
    kryo.setClassLoader(classLoader)
    // support deserialization of classes without no-arg constructors
    val instStrategy = kryo.getInstantiatorStrategy.asInstanceOf[DefaultInstantiatorStrategy]
    instStrategy.setFallbackInstantiatorStrategy(new StdInstantiatorStrategy())
    kryo.setInstantiatorStrategy(instStrategy)
    kryo.setOptimizedGenerics(false) // causes issue serializing classes extending generic base classes

    serializerType match {
      case "graph"   => kryo.setReferences(true)
      case "nograph" => kryo.setReferences(false)
      case o         => throw new IllegalStateException("Unknown serializer type: " + o)
    }

    initializer.preInit(kryo)
    initializer.init(kryo)

    // if explicit we require all classes to be registered explicitely
    kryo.setRegistrationRequired(strategy == "explicit")

    // register configured class mappings and classes
    if (strategy != "default") {
      for ((fqcn: String, idNum: String) <- settings.classNameMappings) {
        val id = idNum.toInt
        ReflectionHelper.getClassFor(fqcn, classLoader) match {
          case Success(clazz) => kryo.register(clazz, id)
          case Failure(e)     =>
            log.error("Class could not be loaded and/or registered: {} ", fqcn)
            throw e
        }
      }

      for (classname <- settings.classNames.asScala) {
        ReflectionHelper.getClassFor(classname, classLoader) match {
          case Success(clazz) => kryo.register(clazz)
          case Failure(e)     =>
            log.error("Class could not be loaded and/or registered: {} ", classname)
            throw e
        }
      }
    }

    initializer.postInit(kryo)

    classResolver match {
      // Now that we're done with registration, turn on the SubclassResolver:
      case resolver: SubclassResolver => resolver.enable()
      case _                          =>
    }

    kryo
  }
}

package io.github.stefanlobbenmeier.copisteria

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.*
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.Source
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.io.IOAccess
import org.graalvm.polyglot.proxy.ProxyArray
import org.graalvm.polyglot.proxy.ProxyExecutable

internal class RecognitionEngine(
    private val directory: Path,
    private val detector: Detector,
    workspace: Path,
) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val graphs = mutableMapOf<String, OrtSession>()
    private val context = Context.newBuilder("js")
        .allowHostAccess(HostAccess.newBuilder().allowBufferAccess(true).build())
        .allowIO(IOAccess.newBuilder().allowHostFileAccess(true).build())
        .option("engine.WarnInterpreterOnly", "false")
        .build()
    private val metadata: String
    private val recognize: Value

    init {
        try {
            val raw = Json.parseToJsonElement(Files.readString(directory.resolve("copista-meta.json"))).jsonObject
            metadata = JsonObject(raw + ("detector" to raw.getValue("detectors").jsonObject.getValue(detector.upstreamName))).toString()
            val resources = listOf("jvm.mjs", "detect.js", "durations.js", "features.js", "front.js",
                "ink.js", "links.js", "py.js", "read.js", "revise.js", "staves.js", "taxonomy.js", "vocab.js", "write.js", "xml.js")
            for (resource in resources) {
                checkNotNull(javaClass.getResourceAsStream("/copisteria/$resource")).use {
                    Files.copy(it, workspace.resolve(resource), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            }
            context.eval(Source.newBuilder("js", workspace.resolve("jvm.mjs").toFile()).build())
            val bindings = context.getBindings("js")
            bindings.putMember("staffProfile", ProxyExecutable { args ->
                StaffProfile.compute(readBytes(args[0]), args[1].asInt(), args[2].asInt(),
                    args[3].asInt(), args[4].asInt(), args[5].asDouble())
            })
            bindings.putMember("darkPixels", ProxyExecutable { args ->
                InkPixels.dark(readBytes(args[0]), args[1].asBoolean())
            })
            bindings.putMember("paperProfiles", ProxyExecutable { args ->
                InkPixels.paperProfiles(readBytes(args[0]), args[1].asInt(), args[2].asInt(),
                    args[3].asInt(), args[4].asInt(), args[5].asInt(), args[6].asInt())
            })
            bindings.putMember("paintFrame", ProxyExecutable { args ->
                InkPixels.paintFrame(readBytes(args[0]), args[1].asBoolean(), args[2].asInt(), args[3].asInt(),
                    args[4].asInt(), args[5].asInt(), args[6].asInt(), args[7].asInt())
            })
            recognize = bindings.getMember("recognize")
        } catch (error: Exception) {
            context.close()
            throw error
        }
    }

    fun run(image: BufferedImage, music: Boolean): Pair<String, Reading> {
        val width = image.width
        val height = image.height
        val pixels = allocate(width * height)
        val raster = image.raster
        val gray = image.type == BufferedImage.TYPE_BYTE_GRAY || image.type == BufferedImage.TYPE_USHORT_GRAY
        val row = IntArray(width)
        for (y in 0 until height) {
            if (gray) raster.getSamples(0, y, width, 1, 0, row) else image.getRGB(0, y, width, 1, row, 0, width)
            for (pixel in row) {
                val luminance = if (gray) pixel.coerceAtMost(255) else {
                    val red = (pixel shr 16) and 255
                    val green = (pixel shr 8) and 255
                    val blue = pixel and 255
                    (19595 * red + 38470 * green + 7471 * blue + 32768) shr 16
                }
                pixels.put(luminance.toByte())
            }
        }
        pixels.flip()
        var result: Value? = null
        var failure: Value? = null
        val promise = recognize.execute(
            pixels, width, height, metadata,
            ProxyExecutable { args -> infer(args[0].asString(), args[1]) },
            ProxyExecutable { args -> Lanczos.prepare(pixels, width, height, args[0].asInt()) },
            music,
        )
        promise.invokeMember("then", ProxyExecutable { result = it[0]; null }, ProxyExecutable { failure = it[0]; null })
        failure?.let { throw IllegalStateException("Recognition failed: ${it.getMember("stack") ?: it}") }
        val value = checkNotNull(result) { "Recognition did not complete" }
        return value.getMember("musicXml").asString() to wire.decodeFromString(value.getMember("reading").asString())
    }

    private fun infer(name: String, values: Value): ProxyArray {
        val session = graphs.getOrPut(name) {
            val filename = if (name == "evidence") "copista-evidence.onnx" else "copista-${detector.upstreamName}-$name.onnx"
            OrtSession.SessionOptions().use {
                it.setIntraOpNumThreads(2)
                environment.createSession(directory.resolve(filename).toString(), it)
            }
        }
        val feeds = mutableMapOf<String, OnnxTensor>()
        try {
            for ((key, node) in session.inputInfo) {
                val tensor = values.getMember(key)
                val dims = tensor.getMember("dims")
                val shape = LongArray(dims.arraySize.toInt()) { dims.getArrayElement(it.toLong()).asLong() }
                val buffer = tensor.getMember("buffer")
                val data = if (buffer.isHostObject) {
                    buffer.asHostObject<ByteBuffer>().duplicate().order(ByteOrder.nativeOrder())
                } else {
                    ByteBuffer.wrap(readBytes(buffer)).order(ByteOrder.nativeOrder())
                }
                val type = (node.info as TensorInfo).type
                feeds[key] = when (type) {
                    OnnxJavaType.FLOAT -> OnnxTensor.createTensor(environment, data.asFloatBuffer(), shape)
                    OnnxJavaType.INT16 -> OnnxTensor.createTensor(environment, data.asShortBuffer(), shape)
                    OnnxJavaType.INT32 -> OnnxTensor.createTensor(environment, data.asIntBuffer(), shape)
                    OnnxJavaType.INT64 -> OnnxTensor.createTensor(environment, data.asLongBuffer(), shape)
                    else -> OnnxTensor.createTensor(environment, data, shape, type)
                }
            }
            return session.run(feeds).use { result ->
                val flattened = ArrayList<Any>(result.size() * 3)
                for ((key, value) in result) {
                    val tensor = value as OnnxTensor
                    val source = tensor.floatBuffer
                    val data = allocate(source.remaining() * Float.SIZE_BYTES)
                    data.asFloatBuffer().put(source)
                    flattened.add(key)
                    flattened.add(data)
                    flattened.add(tensor.info.shape.joinToString(","))
                }
                ProxyArray.fromList(flattened)
            }
        } finally {
            feeds.values.forEach(OnnxTensor::close)
        }
    }

    override fun close() {
        try {
            graphs.values.forEach(OrtSession::close)
        } finally {
            context.close()
        }
    }

    private companion object {
        val wire = Json { ignoreUnknownKeys = true }
        fun readBytes(buffer: Value): ByteArray = ByteArray(Math.toIntExact(buffer.bufferSize)).also {
            buffer.readBuffer(0, it, 0, it.size)
        }
        fun allocate(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
    }
}

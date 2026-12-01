package io.github.stefanlobbenmeier.copisteria

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Runs Copisteria's ONNX models and the native Kotlin recognition pipeline. */
internal class RecognitionEngine(
    directory: Path,
    detector: Detector,
    @Suppress("UNUSED_PARAMETER") workspace: Path,
) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val graphs = mutableMapOf<String, OrtSession>()
    private val pipeline = RecognitionPipeline(
        Json.parseToJsonElement(Files.readString(directory.resolve("copista-meta.json"))).jsonObject,
        detector,
        { name, inputs -> infer(directory, detector, name, inputs) },
    )

    fun run(image: BufferedImage, correctStaffLayout: Boolean = false): RecognitionPipeline.Result =
        pipeline.recognize(grayPixels(image, 0, 0, image.width, image.height), image.width, image.height, correctStaffLayout)

    private fun infer(directory: Path, detector: Detector, name: String, inputs: Map<String, Tensor>): Map<String, Tensor> {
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
                val input = inputs.getValue(key)
                val data = input.data.duplicate().order(ByteOrder.nativeOrder())
                val type = (node.info as TensorInfo).type
                feeds[key] = when (type) {
                    OnnxJavaType.FLOAT -> OnnxTensor.createTensor(environment, data.asFloatBuffer(), input.shape)
                    OnnxJavaType.INT16 -> OnnxTensor.createTensor(environment, data.asShortBuffer(), input.shape)
                    OnnxJavaType.INT32 -> OnnxTensor.createTensor(environment, data.asIntBuffer(), input.shape)
                    OnnxJavaType.INT64 -> OnnxTensor.createTensor(environment, data.asLongBuffer(), input.shape)
                    else -> OnnxTensor.createTensor(environment, data, input.shape, type)
                }
            }
            return session.run(feeds).use { result ->
                result.associate { (key, value) ->
                    val tensor = value as OnnxTensor
                    val source = tensor.floatBuffer
                    val data = direct(source.remaining() * Float.SIZE_BYTES)
                    data.asFloatBuffer().put(source)
                    key to Tensor(data, tensor.info.shape)
                }
            }
        } finally {
            feeds.values.forEach(OnnxTensor::close)
        }
    }

    override fun close() = graphs.values.forEach(OrtSession::close)
}

internal data class Tensor(val data: ByteBuffer, val shape: LongArray) {
    fun floats(): FloatArray = data.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer().let { b ->
        FloatArray(b.remaining()).also(b::get)
    }
}

internal fun direct(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

internal fun grayPixels(image: BufferedImage, left: Int, top: Int, width: Int, height: Int): ByteArray {
    val pixels = ByteArray(width * height)
    val raster = image.raster
    val gray = image.type == BufferedImage.TYPE_BYTE_GRAY || image.type == BufferedImage.TYPE_USHORT_GRAY
    val row = IntArray(width)
    var at = 0
    for (y in 0 until height) {
        if (gray) raster.getSamples(left, top + y, width, 1, 0, row) else image.getRGB(left, top + y, width, 1, row, 0, width)
        for (pixel in row) {
            val luminance = if (gray) pixel.coerceAtMost(255) else {
                val red = (pixel shr 16) and 255
                val green = (pixel shr 8) and 255
                val blue = pixel and 255
                (19595 * red + 38470 * green + 7471 * blue + 32768) shr 16
            }
            pixels[at++] = luminance.toByte()
        }
    }
    return pixels
}

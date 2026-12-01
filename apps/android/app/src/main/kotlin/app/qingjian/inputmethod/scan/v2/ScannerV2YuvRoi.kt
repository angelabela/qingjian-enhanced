package app.qingjian.inputmethod.scan.v2

import java.nio.ByteBuffer

/**
 * Copies only a requested YUV_420_888 region into tightly packed NV21.
 * The returned dimensions are even, as required by 4:2:0 chroma sampling.
 */
object ScannerV2YuvRoi {
    data class Plane(
        val bytes: ByteArray,
        val rowStride: Int,
        val pixelStride: Int,
    )

    data class Nv21(val bytes: ByteArray, val width: Int, val height: Int)

    fun copyToNv21(
        y: Plane,
        u: Plane,
        v: Plane,
        imageWidth: Int,
        imageHeight: Int,
        requested: ScannerV2IntRect,
    ): Nv21? {
        if (imageWidth < 2 || imageHeight < 2) return null
        if (requested.right - requested.left < 2 || requested.bottom - requested.top < 2) return null
        if (y.rowStride <= 0 || u.rowStride <= 0 || v.rowStride <= 0 ||
            y.pixelStride <= 0 || u.pixelStride <= 0 || v.pixelStride <= 0
        ) return null

        val left = requested.left.coerceIn(0, imageWidth) and -2
        val top = requested.top.coerceIn(0, imageHeight) and -2
        val right = ((requested.right.coerceIn(0, imageWidth) + 1) and -2).coerceAtMost(imageWidth and -2)
        val bottom = ((requested.bottom.coerceIn(0, imageHeight) + 1) and -2).coerceAtMost(imageHeight and -2)
        val width = right - left
        val height = bottom - top
        if (width < 2 || height < 2) return null

        val ySize = width * height
        val output = ByteArray(ySize + ySize / 2)
        var out = 0
        for (row in 0 until height) {
            val sourceRow = (top + row) * y.rowStride
            for (column in 0 until width) {
                val index = sourceRow + (left + column) * y.pixelStride
                if (index !in y.bytes.indices) return null
                output[out++] = y.bytes[index]
            }
        }

        val chromaLeft = left / 2
        val chromaTop = top / 2
        for (row in 0 until height / 2) {
            val sourceU = (chromaTop + row) * u.rowStride
            val sourceV = (chromaTop + row) * v.rowStride
            for (column in 0 until width / 2) {
                val x = chromaLeft + column
                val ui = sourceU + x * u.pixelStride
                val vi = sourceV + x * v.pixelStride
                if (ui !in u.bytes.indices || vi !in v.bytes.indices) return null
                output[out++] = v.bytes[vi]
                output[out++] = u.bytes[ui]
            }
        }
        return Nv21(output, width, height)
    }

    fun plane(buffer: ByteBuffer, rowStride: Int, pixelStride: Int): Plane {
        val copy = buffer.duplicate()
        val bytes = ByteArray(copy.remaining())
        copy.get(bytes)
        return Plane(bytes, rowStride, pixelStride)
    }
}

/** Two consecutive matching ROI detections are required before a result is emitted. */
class ScannerV2BarcodeResultGate(
    private val requiredHits: Int = 2,
    private val windowMillis: Long = 1_200L,
) {
    init {
        require(requiredHits >= 1)
        require(windowMillis > 0)
    }

    private var lastValue: String? = null
    private var lastAt = Long.MIN_VALUE
    private var hits = 0
    private var emitted = false

    @Synchronized
    fun accept(value: String?, nowMillis: Long): String? {
        val normalized = value?.trim().orEmpty()
        if (normalized.isEmpty()) {
            reset()
            return null
        }
        if (normalized == lastValue && nowMillis >= lastAt && nowMillis - lastAt <= windowMillis) {
            hits += 1
        } else {
            lastValue = normalized
            hits = 1
        }
        lastAt = nowMillis
        if (hits >= requiredHits && !emitted) {
            emitted = true
            return normalized
        }
        return null
    }

    @Synchronized
    fun reset() {
        lastValue = null
        lastAt = Long.MIN_VALUE
        hits = 0
        emitted = false
    }
}

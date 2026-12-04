package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 把视频的一段时间（可旋转）导出成 GIF。必须在后台线程调用。
 *
 * 流程：均匀取样帧 → 按用户旋转角度旋转并缩小 → 统计颜色直方图 → 中位切分得到 256 色全局调色板
 *      → 每帧查表转成调色板下标 → GifEncoder 编码。
 *
 * 内存上限：总处理像素控制在约 1200 万以内；两遍解码，不缓存整段视频帧，最多 200 帧。
 * 返回 true = 写完；false = 被取消（调用方负责删除临时文件）。
 */
object GifExporter {
    private const val MAX_PIXELS = 12_000_000L
    // 20 秒 × 10 FPS = 200 帧；旧的 120 帧上限会把 20 秒素材压成约 12 秒。 
    private const val MAX_FRAMES = 200

    fun export(
        ctx: Context,
        uri: Uri,
        startMs: Long,
        endMs: Long,
        rotation: Int,
        fps: Int,
        maxSide: Int,
        outFile: File,
        onProgress: (Float, String) -> Unit,
        isCancelled: () -> Boolean,
    ): Boolean {
        require(fps in 1..50) { "帧率必须在 1..50 FPS 之间" }
        require(maxSide in 16..1024) { "输出尺寸超出安全范围" }
        require(rotation % 90 == 0) { "旋转角度必须是 90 度的整数倍" }

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            val sourceDurationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0L } ?: Long.MAX_VALUE
            val safeStartMs = startMs.coerceAtLeast(0L)
            require(safeStartMs < sourceDurationMs) { "选区起点超出视频时长" }
            val safeEndMs = minOf(endMs, sourceDurationMs, safeStartMs + 20_000L)
            require(safeEndMs > safeStartMs) { "视频截取区间无效" }
            val spanMs = safeEndMs - safeStartMs
            val frames = kotlin.math.ceil(spanMs.toDouble() * fps / 1000.0).toInt()
            require(frames in 1..MAX_FRAMES) {
                "当前设置需要 ${frames} 帧，超过 ${MAX_FRAMES} 帧上限，请缩短片段或降低帧率"
            }
            val stepMs = spanMs.toDouble() / frames

            if (isCancelled()) return false
            val first = mmr.getFrameAtTime(safeStartMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw IllegalStateException("读不到视频画面")
            val sourceW: Int
            val sourceH: Int
            try {
                sourceW = first.width
                sourceH = first.height
            } finally {
                first.recycle()
            }

            val swap = rotation % 180 != 0
            val displayW = if (swap) sourceH else sourceW
            val displayH = if (swap) sourceW else sourceH
            var scale = min(1f, maxSide.toFloat() / max(displayW, displayH))
            var outW = max(2, (displayW * scale).roundToInt())
            var outH = max(2, (displayH * scale).roundToInt())
            if (frames.toLong() * outW * outH > MAX_PIXELS) {
                scale *= sqrt(MAX_PIXELS.toDouble() / (frames.toLong() * outW * outH).toDouble()).toFloat()
                outW = max(2, (displayW * scale).roundToInt())
                outH = max(2, (displayH * scale).roundToInt())
            }
            while (frames.toLong() * outW * outH > MAX_PIXELS) {
                if (outW >= outH) outW-- else outH--
                outW = max(2, outW)
                outH = max(2, outH)
            }
            val preW = if (swap) outH else outW
            val preH = if (swap) outW else outH
            val histogram = IntArray(32768)

            // 第一遍只统计颜色，不缓存整段视频的所有帧，降低低内存设备上的峰值占用。
            var previous: IntArray? = null
            for (i in 0 until frames) {
                if (isCancelled()) return false
                val timeUs = (safeStartMs + (stepMs * i).toLong()) * 1000L
                val pixels = renderPixels(mmr, timeUs, preW, preH, outW, outH, rotation)
                    ?: previous ?: throw IllegalStateException("无法读取视频第 ${i + 1} 帧")
                previous = pixels
                var p = 0
                while (p < pixels.size) {
                    histogram[binOf(pixels[p])]++
                    p += 2
                }
                onProgress((i + 1f) / frames * 0.4f, "分析画面 ${i + 1}/$frames")
            }

            if (isCancelled()) return false
            onProgress(0.42f, "生成调色板")
            val (palette, lookup) = Quantizer.build(histogram)
            val delayCs = (spanMs.toDouble() / frames / 10.0).roundToInt().coerceIn(1, 65535)
            val outputParent = outFile.parentFile
            if (outputParent != null && !outputParent.isDirectory && !outputParent.mkdirs() && !outputParent.isDirectory) {
                throw IllegalStateException("无法创建 GIF 临时目录")
            }

            // 第二遍重新解码并立即编码单帧；像素缓冲区和索引缓冲区在帧间复用。
            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { stream ->
                val encoder = GifEncoder(stream, outW, outH, palette, delayCs)
                val indices = ByteArray(outW * outH)
                previous = null
                for (i in 0 until frames) {
                    if (isCancelled()) return false
                    val timeUs = (safeStartMs + (stepMs * i).toLong()) * 1000L
                    val pixels = renderPixels(mmr, timeUs, preW, preH, outW, outH, rotation)
                        ?: previous ?: throw IllegalStateException("无法读取视频第 ${i + 1} 帧")
                    previous = pixels
                    for (p in pixels.indices) indices[p] = lookup[binOf(pixels[p])]
                    encoder.addFrame(indices)
                    onProgress(0.42f + 0.58f * (i + 1) / frames, "编码 ${i + 1}/$frames")
                }
                if (isCancelled()) return false
                encoder.finish()
            }
            return true
        } finally {
            mmr.release()
        }
    }

    private fun renderPixels(
        mmr: MediaMetadataRetriever,
        timeUs: Long,
        preW: Int,
        preH: Int,
        outW: Int,
        outH: Int,
        rotation: Int,
    ): IntArray? {
        var bitmap = fetch(mmr, timeUs, preW, preH) ?: return null
        try {
            if (rotation % 360 != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) bitmap.recycle()
                bitmap = rotated
            }
            if (bitmap.width != outW || bitmap.height != outH) {
                val scaled = Bitmap.createScaledBitmap(bitmap, outW, outH, true)
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }
            return IntArray(outW * outH).also { bitmap.getPixels(it, 0, outW, 0, 0, outW, outH) }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun fetch(mmr: MediaMetadataRetriever, tUs: Long, w: Int, h: Int): Bitmap? {
        var b: Bitmap? = if (Build.VERSION.SDK_INT >= 27) {
            mmr.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
        } else {
            mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
        }
        if (b != null && (b.width != w || b.height != h)) {
            val s = Bitmap.createScaledBitmap(b, w, h, true)
            if (s !== b) b.recycle()
            b = s
        }
        return b
    }

    /** RGB888 → 5-5-5 位直方图下标 */
    private fun binOf(c: Int): Int =
        (((c shr 19) and 31) shl 10) or (((c shr 11) and 31) shl 5) or ((c shr 3) and 31)
}

/** 中位切分调色板：在 32768 格直方图上做，速度快，结果用同一张查找表套给所有帧 */
object Quantizer {
    private class Box(val from: Int, val to: Int, val pop: Long)

    /** 返回 (256 个 0xRRGGBB 调色板, 长度 32768 的"直方图下标 → 调色板下标"查找表) */
    fun build(hist: IntArray): Pair<IntArray, ByteArray> {
        val list = ArrayList<Int>()
        for (i in hist.indices) if (hist[i] > 0) list.add(i)
        val bins = list.toIntArray()
        var total = 0L
        for (b in bins) total += hist[b]

        val boxes = ArrayList<Box>()
        if (bins.isNotEmpty()) boxes.add(Box(0, bins.size, total))

        while (boxes.size < 256) {
            var bi = -1
            var best = -1L
            for (i in boxes.indices) {                       // 选人口最多、且还能再分的盒子
                val b = boxes[i]
                if (b.to - b.from > 1 && b.pop > best) { best = b.pop; bi = i }
            }
            if (bi < 0) break
            val box = boxes[bi]

            // 找最宽的颜色通道（0=R 1=G 2=B）
            val mn = intArrayOf(31, 31, 31)
            val mx = intArrayOf(0, 0, 0)
            for (i in box.from until box.to) {
                for (c in 0..2) {
                    val v = chan(bins[i], c)
                    if (v < mn[c]) mn[c] = v
                    if (v > mx[c]) mx[c] = v
                }
            }
            var ch = 0
            for (c in 1..2) if (mx[c] - mn[c] > mx[ch] - mn[ch]) ch = c

            // 按该通道排序，再按人口中位数切成两半
            val n = box.to - box.from
            val keys = LongArray(n) { (chan(bins[box.from + it], ch).toLong() shl 32) or bins[box.from + it].toLong() }
            keys.sort()
            for (i in 0 until n) bins[box.from + i] = (keys[i] and 0xFFFFFFFFL).toInt()

            val half = box.pop / 2
            var acc = 0L
            var cut = box.from + 1
            for (i in box.from until box.to - 1) {
                acc += hist[bins[i]]
                cut = i + 1
                if (acc >= half) break
            }
            var popL = 0L
            for (i in box.from until cut) popL += hist[bins[i]]

            boxes[bi] = Box(box.from, cut, popL)
            boxes.add(Box(cut, box.to, box.pop - popL))
        }

        val palette = IntArray(256)
        for ((k, b) in boxes.withIndex()) {
            var r = 0L; var g = 0L; var bl = 0L; var w = 0L
            for (i in b.from until b.to) {
                val cnt = hist[bins[i]].toLong()
                r += expand(chan(bins[i], 0)) * cnt
                g += expand(chan(bins[i], 1)) * cnt
                bl += expand(chan(bins[i], 2)) * cnt
                w += cnt
            }
            if (w > 0) palette[k] = ((r / w).toInt() shl 16) or ((g / w).toInt() shl 8) or (bl / w).toInt()
        }

        val count = max(1, boxes.size)
        val lut = ByteArray(32768)
        for (bin in 0 until 32768) {
            val r = expand(chan(bin, 0))
            val g = expand(chan(bin, 1))
            val b = expand(chan(bin, 2))
            var bestI = 0
            var bestD = Int.MAX_VALUE
            for (k in 0 until count) {
                val p = palette[k]
                val dr = r - ((p shr 16) and 0xFF)
                val dg = g - ((p shr 8) and 0xFF)
                val db = b - (p and 0xFF)
                val d = dr * dr + dg * dg + db * db
                if (d < bestD) { bestD = d; bestI = k }
            }
            lut[bin] = bestI.toByte()
        }
        return palette to lut
    }

    private fun chan(bin: Int, c: Int): Int = when (c) {
        0 -> (bin shr 10) and 31
        1 -> (bin shr 5) and 31
        else -> bin and 31
    }

    private fun expand(v5: Int): Int = (v5 shl 3) or (v5 shr 2)
}

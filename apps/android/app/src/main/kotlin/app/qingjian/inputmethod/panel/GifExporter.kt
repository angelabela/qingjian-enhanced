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
 * 内存上限：所有帧的总像素控制在约 1200 万以内（约 48MB），最多 120 帧。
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
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)

            // 以源文件真实时长为边界：短视频不能补长，长视频最多导出 20 秒。
            val sourceDurationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0L } ?: Long.MAX_VALUE
            val safeStartMs = startMs.coerceAtLeast(0L)
            require(safeStartMs < sourceDurationMs) { "选区起点超出视频时长" }
            val safeEndMs = minOf(
                endMs.coerceAtLeast(safeStartMs + 1L),
                sourceDurationMs,
                safeStartMs + 20_000L,
            )
            val spanMs = (safeEndMs - safeStartMs).coerceAtLeast(1L)
            val frames = kotlin.math.ceil(spanMs.toDouble() * fps / 1000.0).toInt().coerceIn(1, MAX_FRAMES)
            val stepMs = spanMs.toDouble() / frames

            // 先取第一帧，确定画面比例（取回来的帧已按视频自带的旋转信息摆正）
            val first = mmr.getFrameAtTime(safeStartMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw IllegalStateException("读不到视频画面")
            val swap = rotation % 180 != 0
            val dispW = if (swap) first.height else first.width
            val dispH = if (swap) first.width else first.height
            first.recycle()

            var scale = min(1f, maxSide.toFloat() / max(dispW, dispH))
            val px = frames.toLong() * (dispW * scale).toLong() * (dispH * scale).toLong()
            if (px > MAX_PIXELS) scale *= sqrt(MAX_PIXELS.toFloat() / px)
            val outW = max(2, (dispW * scale).roundToInt())
            val outH = max(2, (dispH * scale).roundToInt())
            val preW = if (swap) outH else outW        // 旋转之前的尺寸
            val preH = if (swap) outW else outH

            val hist = IntArray(32768)
            val framePixels = ArrayList<IntArray>(frames)

            for (i in 0 until frames) {
                if (isCancelled()) return false
                val tUs = (safeStartMs + (stepMs * i).toLong()) * 1000
                var bmp = fetch(mmr, tUs, preW, preH)
                if (bmp == null) {
                    // 个别帧读不到：沿用上一帧，保证时间轴不缺
                    val last = framePixels.lastOrNull() ?: throw IllegalStateException("读不到视频画面")
                    framePixels.add(last)
                } else {
                    if (rotation != 0) {
                        val m = Matrix().apply { postRotate(rotation.toFloat()) }
                        val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                        if (r !== bmp) bmp.recycle()
                        bmp = r
                    }
                    if (bmp.width != outW || bmp.height != outH) {
                        val s = Bitmap.createScaledBitmap(bmp, outW, outH, true)
                        if (s !== bmp) bmp.recycle()
                        bmp = s
                    }
                    val pixels = IntArray(outW * outH)
                    bmp.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                    bmp.recycle()
                    var j = 0
                    while (j < pixels.size) {              // 隔一个像素统计，够用且更快
                        hist[binOf(pixels[j])]++
                        j += 2
                    }
                    framePixels.add(pixels)
                }
                onProgress((i + 1f) / frames * 0.8f, "读取画面 ${i + 1}/$frames")
            }

            if (isCancelled()) return false
            onProgress(0.8f, "生成调色板")
            val (palette, lut) = Quantizer.build(hist)

            // GIF 帧延迟单位是 1/100 秒；按实际区间与帧数计算，保证总时长不被帧数上限压缩。
            val delayCs = (spanMs.toDouble() / frames / 10.0).roundToInt().coerceAtLeast(1)
            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { os ->
                val enc = GifEncoder(os, outW, outH, palette, delayCs)
                val idx = ByteArray(outW * outH)
                for ((k, pixels) in framePixels.withIndex()) {
                    if (isCancelled()) return false
                    for (j in pixels.indices) idx[j] = lut[binOf(pixels[j])]
                    enc.addFrame(idx)
                    onProgress(0.8f + 0.2f * (k + 1) / framePixels.size, "编码 ${k + 1}/${framePixels.size}")
                }
                enc.finish()
            }
            return true
        } finally {
            mmr.release()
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

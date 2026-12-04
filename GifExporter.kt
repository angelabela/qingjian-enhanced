import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 制作 GIF 的全部参数。
 * 选区 crop* 是 0~1 的归一化坐标，基于"用户旋转之后"的整幅画面。
 */
data class GifParams(
    val startMs: Long,
    val endMs: Long,
    val rotation: Int,            // 0 / 90 / 180 / 270
    val cropL: Float,
    val cropT: Float,
    val cropR: Float,
    val cropB: Float,
    val fps: Int,
    val maxSide: Int,             // 输出最长边（像素）
    val colors: Int,              // 调色板颜色数：32 / 64 / 128 / 256
)

/**
 * 把视频的一段（可旋转、可裁出选区）导出成 GIF。export 必须在后台线程调用。
 *
 * 流程：均匀取样帧 → 旋转并裁出选区、缩到输出尺寸 → 统计颜色直方图 → 中位切分得到全局调色板
 *      → 每帧查表转成调色板下标 → GifEncoder 编码。
 */
object GifExporter {
    const val MAX_FRAMES = 200
    private const val MAX_PIXELS = 12_000_000L      // 所有帧总像素上限，约 48MB 内存

    fun frameCount(p: GifParams): Int =
        (((p.endMs - p.startMs) * p.fps) / 1000f).roundToInt().coerceIn(2, MAX_FRAMES)

    /**
     * 输出尺寸：选区按 maxSide 缩到最长边（不放大），再按总像素预算收缩。
     * dispW/dispH 是"用户旋转之后"整幅画面的原始分辨率。
     */
    fun outputSize(p: GifParams, dispW: Int, dispH: Int, budgetFrames: Int = frameCount(p)): Pair<Int, Int> {
        val cw = max(1f, dispW * (p.cropR - p.cropL))
        val ch = max(1f, dispH * (p.cropB - p.cropT))
        var scale = min(1f, p.maxSide / max(cw, ch))
        val px = budgetFrames.toLong() * (cw * scale).toLong() * (ch * scale).toLong()
        if (px > MAX_PIXELS) scale *= sqrt(MAX_PIXELS.toFloat() / px)
        return max(2, (cw * scale).roundToInt()) to max(2, (ch * scale).roundToInt())
    }

    /** 取一帧 → 旋转 → 裁出选区 → 缩放到 outW×outH，返回 ARGB 像素 */
    fun grabFrame(
        mmr: MediaMetadataRetriever,
        tUs: Long,
        p: GifParams,
        dispW: Int,
        dispH: Int,
        outW: Int,
        outH: Int,
    ): IntArray? {
        val swap = p.rotation % 180 != 0
        val cw = p.cropR - p.cropL
        val ch = p.cropB - p.cropT
        // 旋转后整幅画面需要多大，选区裁出来才正好是 outW×outH
        val needW = outW / cw
        val needH = outH / ch
        val srcW = if (swap) dispH else dispW                  // 旋转前的原始尺寸
        val srcH = if (swap) dispW else dispH
        val preW = if (swap) needH else needW
        val preH = if (swap) needW else needH

        var bmp: Bitmap? =
            if (Build.VERSION.SDK_INT >= 27 && preW <= srcW && preH <= srcH) {
                mmr.getScaledFrameAtTime(
                    tUs, MediaMetadataRetriever.OPTION_CLOSEST,
                    max(2, preW.roundToInt()), max(2, preH.roundToInt())
                )
            } else {
                mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
            }
        if (bmp == null) return null

        if (p.rotation != 0) {
            val m = Matrix().apply { postRotate(p.rotation.toFloat()) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }

        val bw = bmp.width
        val bh = bmp.height
        val x = (p.cropL * bw).roundToInt().coerceIn(0, bw - 1)
        val y = (p.cropT * bh).roundToInt().coerceIn(0, bh - 1)
        val w = ((p.cropR - p.cropL) * bw).roundToInt().coerceIn(1, bw - x)
        val h = ((p.cropB - p.cropT) * bh).roundToInt().coerceIn(1, bh - y)
        if (x != 0 || y != 0 || w != bw || h != bh) {
            val c = Bitmap.createBitmap(bmp, x, y, w, h)
            if (c !== bmp) bmp.recycle()
            bmp = c
        }

        if (bmp.width != outW || bmp.height != outH) {
            val s = Bitmap.createScaledBitmap(bmp, outW, outH, true)
            if (s !== bmp) bmp.recycle()
            bmp = s
        }
        val pixels = IntArray(outW * outH)
        bmp.getPixels(pixels, 0, outW, 0, 0, outW, outH)
        bmp.recycle()
        return pixels
    }

    /** 返回 true = 写完；false = 被取消（调用方负责删除临时文件） */
    fun export(
        ctx: Context,
        uri: Uri,
        p: GifParams,
        dispW: Int,
        dispH: Int,
        outFile: File,
        onProgress: (Float, String) -> Unit,
        isCancelled: () -> Boolean,
    ): Boolean {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)

            val frames = frameCount(p)
            val stepMs = (p.endMs - p.startMs).toFloat() / frames
            val (outW, outH) = outputSize(p, dispW, dispH)

            val hist = IntArray(32768)
            val framePixels = ArrayList<IntArray>(frames)

            for (i in 0 until frames) {
                if (isCancelled()) return false
                val tUs = (p.startMs + (stepMs * i).toLong()) * 1000
                val pixels = grabFrame(mmr, tUs, p, dispW, dispH, outW, outH)
                if (pixels == null) {
                    // 个别帧读不到：沿用上一帧，保证时间轴不缺
                    val last = framePixels.lastOrNull() ?: throw IllegalStateException("读不到视频画面")
                    framePixels.add(last)
                } else {
                    var j = 0
                    while (j < pixels.size) {                // 隔一个像素统计，够用且更快
                        hist[Quantizer.binOf(pixels[j])]++
                        j += 2
                    }
                    framePixels.add(pixels)
                }
                onProgress((i + 1f) / frames * 0.8f, "读取画面 ${i + 1}/$frames")
            }

            if (isCancelled()) return false
            onProgress(0.8f, "生成调色板")
            val (palette, lut) = Quantizer.build(hist, p.colors)

            val delayCs = (100f / p.fps).roundToInt().coerceAtLeast(2)
            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { os ->
                val enc = GifEncoder(os, outW, outH, palette, p.colors, delayCs)
                val idx = ByteArray(outW * outH)
                for ((k, pixels) in framePixels.withIndex()) {
                    if (isCancelled()) return false
                    for (j in pixels.indices) idx[j] = lut[Quantizer.binOf(pixels[j])]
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
}

/** 中位切分调色板：在 32768 格直方图上做，速度快；结果用同一张查找表套给所有帧 */
object Quantizer {
    private class Box(val from: Int, val to: Int, val pop: Long)

    /** RGB888 → 5-5-5 位直方图下标 */
    fun binOf(c: Int): Int =
        (((c shr 19) and 31) shl 10) or (((c shr 11) and 31) shl 5) or ((c shr 3) and 31)

    /** 返回 (maxColors 个 0xRRGGBB 调色板, 长度 32768 的"直方图下标 → 调色板下标"查找表) */
    fun build(hist: IntArray, maxColors: Int): Pair<IntArray, ByteArray> {
        val list = ArrayList<Int>()
        for (i in hist.indices) if (hist[i] > 0) list.add(i)
        val bins = list.toIntArray()
        var total = 0L
        for (b in bins) total += hist[b]

        val boxes = ArrayList<Box>()
        if (bins.isNotEmpty()) boxes.add(Box(0, bins.size, total))

        while (boxes.size < maxColors) {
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

        val palette = IntArray(maxColors)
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

private class CountingOutputStream : OutputStream() {
    var count = 0L
    override fun write(b: Int) { count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { count += len }
}

/**
 * GIF 文件大小估算：只抓 5 帧样本，用真实的调色板和编码器各编一遍，量出每帧字节数，再乘以总帧数。
 * 因为编码器每帧独立压缩，所以估算和真实编码的差别主要来自样本是否有代表性（通常在两成以内）。
 *
 * 样本帧按较高分辨率抓一次并缓存；改帧率、尺寸、色数时只做缩放和重编码，很快。
 * 所有方法都在同一个后台线程调用。
 */
class SizeEstimator(private val ctx: Context, private val uri: Uri) {
    private companion object { const val SAMPLES = 5; const val BASE_SIDE = 480 }

    private var mmr: MediaMetadataRetriever? = null
    private var sampleKey = ""
    private var samples: List<IntArray> = emptyList()
    private var sampleW = 0
    private var sampleH = 0

    /** 返回估算字节数；失败或已过期（isStale）返回 null */
    fun estimate(p: GifParams, dispW: Int, dispH: Int, isStale: () -> Boolean): Long? {
        val m = mmr ?: MediaMetadataRetriever().also { it.setDataSource(ctx, uri); mmr = it }
        val frames = GifExporter.frameCount(p)

        val base = p.copy(maxSide = BASE_SIDE)
        val (bw, bh) = GifExporter.outputSize(base, dispW, dispH, budgetFrames = 1)
        val key = "${p.startMs}|${p.endMs}|${p.rotation}|${p.cropL}|${p.cropT}|${p.cropR}|${p.cropB}|$bw|$bh"
        if (key != sampleKey) {
            val list = ArrayList<IntArray>()
            for (i in 0 until SAMPLES) {
                if (isStale()) return null
                val t = p.startMs + ((p.endMs - p.startMs) * (i + 0.5f) / SAMPLES).toLong()
                GifExporter.grabFrame(m, t * 1000, base, dispW, dispH, bw, bh)?.let { list.add(it) }
            }
            if (list.isEmpty()) return null
            samples = list
            sampleKey = key
            sampleW = bw
            sampleH = bh
        }

        val (ow, oh) = GifExporter.outputSize(p, dispW, dispH)
        val scaled = samples.map { if (ow == sampleW && oh == sampleH) it else scale(it, sampleW, sampleH, ow, oh) }
        if (isStale()) return null

        val hist = IntArray(32768)
        for (px in scaled) {
            var j = 0
            while (j < px.size) { hist[Quantizer.binOf(px[j])]++; j += 2 }
        }
        val (palette, lut) = Quantizer.build(hist, p.colors)

        val delayCs = (100f / p.fps).roundToInt().coerceAtLeast(2)
        val counter = CountingOutputStream()
        val enc = GifEncoder(counter, ow, oh, palette, p.colors, delayCs)
        val header = counter.count
        val idx = ByteArray(ow * oh)
        var total = 0L
        for (px in scaled) {
            if (isStale()) return null
            for (j in px.indices) idx[j] = lut[Quantizer.binOf(px[j])]
            val before = counter.count
            enc.addFrame(idx)
            total += counter.count - before
        }
        val avg = total / scaled.size
        return header + avg * frames + 1
    }

    private fun scale(px: IntArray, w: Int, h: Int, ow: Int, oh: Int): IntArray {
        val b = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val s = Bitmap.createScaledBitmap(b, ow, oh, true)
        val out = IntArray(ow * oh)
        s.getPixels(out, 0, ow, 0, 0, ow, oh)
        if (s !== b) s.recycle()
        b.recycle()
        return out
    }

    fun close() {
        mmr?.release()
        mmr = null
        samples = emptyList()
    }
}

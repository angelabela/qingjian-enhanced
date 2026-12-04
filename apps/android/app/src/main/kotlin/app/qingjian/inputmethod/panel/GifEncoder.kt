package app.qingjian.inputmethod.panel

import java.io.OutputStream

/**
 * 纯 Kotlin 的 GIF89a 编码器：全局 256 色调色板，每帧独立 LZW 压缩，循环播放。
 * 用法：
 *   val enc = GifEncoder(out, w, h, palette /* 256 个 0xRRGGBB */, delayCs)
 *   enc.addFrame(indices)        // 每帧 w*h 个调色板下标
 *   enc.finish()
 *
 * LZW 的"码长增长时机"必须和解码器严格同步：先在发出编码后检查 next >= (1 shl size) 再插入新表项，
 * 结尾发 EOI 之前还要再检查一次。这里的写法与常见实现（如 omggif）一致。
 */
class GifEncoder(
    private val out: OutputStream,
    private val w: Int,
    private val h: Int,
    palette: IntArray,
    private val delayCs: Int,
) {
    private companion object {
        const val HSIZE = 16384          // 哈希表大小，远大于 4096 个表项，探测很短
        const val CLEAR = 256
        const val EOI = 257
    }

    private val buf = ByteArray(255)
    private var bufLen = 0
    private var cur = 0
    private var curBits = 0
    private val keys = IntArray(HSIZE)   // 存 key+1，0 表示空
    private val vals = IntArray(HSIZE)
    private var finished = false
    private var frameCount = 0

    init {
        require(w in 1..65535 && h in 1..65535) { "GIF 尺寸必须在 1..65535 之间" }
        require(w.toLong() * h.toLong() <= Int.MAX_VALUE) { "GIF 像素数量超出可编码范围" }
        require(palette.isNotEmpty() && palette.size <= 256) { "调色板必须包含 1..256 种颜色" }
        require(delayCs in 1..65535) { "帧延迟超出 GIF 格式范围" }
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(w)
        writeShort(h)
        out.write(0xF7)                  // 有全局调色板，256 色
        out.write(0)                     // 背景色
        out.write(0)                     // 像素宽高比
        for (i in 0 until 256) {
            val c = if (i < palette.size) palette[i] else 0
            out.write((c shr 16) and 0xFF)
            out.write((c shr 8) and 0xFF)
            out.write(c and 0xFF)
        }
        // 无限循环
        out.write(0x21); out.write(0xFF); out.write(0x0B)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(0x03); out.write(0x01); out.write(0x00); out.write(0x00); out.write(0x00)
    }

    fun addFrame(indices: ByteArray) {
        check(!finished) { "GIF 编码器已经结束" }
        require(indices.size.toLong() == w.toLong() * h.toLong()) { "帧像素数量与 GIF 尺寸不一致" }
        // 图形控制扩展：处理方式 1（不清除），帧延迟，无透明色
        out.write(0x21); out.write(0xF9); out.write(4); out.write(0x04)
        writeShort(delayCs)
        out.write(0); out.write(0)
        // 图像描述
        out.write(0x2C)
        writeShort(0); writeShort(0); writeShort(w); writeShort(h)
        out.write(0)
        out.write(8)                     // LZW 最小码长
        lzw(indices)
        frameCount++
    }

    fun finish() {
        check(!finished) { "GIF 编码器不能重复结束" }
        check(frameCount > 0) { "GIF 至少需要一帧" }
        out.write(0x3B)
        out.flush()
        finished = true
    }

    private fun writeShort(v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }

    private fun slot(key: Int): Int {
        var i = (key * -1640531527) ushr 18
        while (true) {
            val k = keys[i]
            if (k == 0 || k == key + 1) return i
            i = (i + 1) and (HSIZE - 1)
        }
    }

    private fun lzw(px: ByteArray) {
        keys.fill(0)
        var next = EOI + 1
        var size = 9
        bufLen = 0
        cur = 0
        curBits = 0

        emit(CLEAR, size)
        var prefix = px[0].toInt() and 0xFF
        for (i in 1 until px.size) {
            val k = px[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val s = slot(key)
            if (keys[s] != 0) {
                prefix = vals[s]
            } else {
                emit(prefix, size)
                if (next == 4096) {                      // 表满：发清除码，重置
                    emit(CLEAR, size)
                    keys.fill(0)
                    next = EOI + 1
                    size = 9
                } else {
                    if (next >= (1 shl size)) size++     // 先增码长，再插入新表项
                    keys[s] = key + 1
                    vals[s] = next
                    next++
                }
                prefix = k
            }
        }
        emit(prefix, size)
        if (next >= (1 shl size) && size < 12) size++     // 解码端读完最后一个码后也会增长，保持同步
        emit(EOI, size)

        if (curBits > 0) {
            buf[bufLen++] = (cur and 0xFF).toByte()
            cur = 0
            curBits = 0
            if (bufLen == 255) flushBlock()
        }
        flushBlock()
        out.write(0)                                      // 数据块结束
    }

    private fun emit(code: Int, size: Int) {
        cur = cur or (code shl curBits)
        curBits += size
        while (curBits >= 8) {
            buf[bufLen++] = (cur and 0xFF).toByte()
            cur = cur ushr 8
            curBits -= 8
            if (bufLen == 255) flushBlock()
        }
    }

    private fun flushBlock() {
        if (bufLen > 0) {
            out.write(bufLen)
            out.write(buf, 0, bufLen)
            bufLen = 0
        }
    }
}

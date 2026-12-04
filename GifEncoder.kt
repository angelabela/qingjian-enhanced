import java.io.OutputStream
import kotlin.math.max

/**
 * 纯 Kotlin 的 GIF89a 编码器：全局调色板（2~256 色），每帧独立 LZW 压缩，无限循环。
 *
 * 用法：
 *   val enc = GifEncoder(out, w, h, palette /* 0xRRGGBB */, colors /* 如 64/128/256 */, delayCs)
 *   enc.addFrame(indices)        // 每帧 w*h 个调色板下标，必须小于 colors
 *   enc.finish()
 *
 * 色数越少，调色板和 LZW 起始码长越小，文件越小，但画质下降。
 * LZW 的码长增长时机必须与解码器严格同步：先在发出编码后检查 next >= (1 shl size) 再插入新表项，
 * 结尾发 EOI 之前还要再检查一次。这套逻辑已用 Python 等价移植版，在 2~256 色、多种尺寸和噪声图下
 * 与 PIL 解码结果逐像素比对通过。
 */
class GifEncoder(
    private val out: OutputStream,
    private val w: Int,
    private val h: Int,
    palette: IntArray,
    colors: Int,
    private val delayCs: Int,
) {
    private companion object {
        const val HSIZE = 16384          // 哈希表大小，远大于 4096 个表项，探测很短
    }

    private val bits = (32 - Integer.numberOfLeadingZeros(colors.coerceIn(2, 256) - 1)).coerceIn(1, 8)
    private val tableSize = 1 shl bits
    private val minCode = max(2, bits)   // GIF 规定 LZW 最小码长不小于 2
    private val clearCode = 1 shl minCode
    private val eoiCode = clearCode + 1

    private val buf = ByteArray(255)
    private var bufLen = 0
    private var cur = 0
    private var curBits = 0
    private val keys = IntArray(HSIZE)   // 存 key+1，0 表示空
    private val vals = IntArray(HSIZE)

    init {
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(w)
        writeShort(h)
        out.write(0xF0 or (bits - 1))    // 有全局调色板，色彩分辨率 8 位，表大小 2^bits
        out.write(0)                     // 背景色
        out.write(0)                     // 像素宽高比
        for (i in 0 until tableSize) {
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
        // 图形控制扩展：处理方式 1（不清除），帧延迟，无透明色
        out.write(0x21); out.write(0xF9); out.write(4); out.write(0x04)
        writeShort(delayCs)
        out.write(0); out.write(0)
        // 图像描述
        out.write(0x2C)
        writeShort(0); writeShort(0); writeShort(w); writeShort(h)
        out.write(0)
        out.write(minCode)
        lzw(indices)
    }

    fun finish() {
        out.write(0x3B)
        out.flush()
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
        var next = eoiCode + 1
        var size = minCode + 1
        bufLen = 0
        cur = 0
        curBits = 0

        emit(clearCode, size)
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
                    emit(clearCode, size)
                    keys.fill(0)
                    next = eoiCode + 1
                    size = minCode + 1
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
        emit(eoiCode, size)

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

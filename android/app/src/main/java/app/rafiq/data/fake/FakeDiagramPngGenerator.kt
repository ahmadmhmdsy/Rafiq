package app.rafiq.data.fake

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Generates a valid, self-contained RGB PNG diagram illustrating the Auth Flow
 * without relying on Android Bitmap APIs so it works identically in JVM unit tests
 * and on device.
 */
internal object FakeDiagramPngGenerator {

    fun generateAuthFlowDiagram(width: Int = 640, height: Int = 320): ByteArray {
        val pixels = IntArray(width * height)
        val bg = 0x0B0F14
        val grid = 0x131B24
        val cardFill = 0x161D26
        val cardBorder = 0x2F4252
        val teal = 0x39D9A9
        val amber = 0xF5B546
        val blue = 0x67A8FF
        val labelLight = 0xDCE6F0
        val labelMuted = 0x7A8B9C

        pixels.fill(bg)

        // Subtle dot grid
        for (y in 20 until height step 20) {
            for (x in 20 until width step 20) {
                setPixel(pixels, width, height, x, y, grid)
            }
        }

        // Outer frame
        drawRectBorder(pixels, width, height, 16, 16, width - 32, height - 32, cardBorder, 2)

        // Top header bar
        fillRect(pixels, width, height, 32, 32, 180, 12, labelLight)
        fillRect(pixels, width, height, 224, 34, 96, 8, teal)

        // Node 1: Android Client
        val n1x = 40
        val n1y = 104
        val nodeW = 152
        val nodeH = 124
        drawNodeCard(pixels, width, height, n1x, n1y, nodeW, nodeH, cardFill, cardBorder, blue)
        fillRect(pixels, width, height, n1x + 18, n1y + 30, 88, 10, labelLight)
        fillRect(pixels, width, height, n1x + 18, n1y + 52, 112, 7, labelMuted)
        fillRect(pixels, width, height, n1x + 18, n1y + 68, 92, 7, labelMuted)
        fillRect(pixels, width, height, n1x + 18, n1y + 92, 64, 14, blue)

        // Node 2: Auth Middleware
        val n2x = 244
        val n2y = 104
        drawNodeCard(pixels, width, height, n2x, n2y, nodeW, nodeH, cardFill, cardBorder, teal)
        fillRect(pixels, width, height, n2x + 18, n2y + 30, 104, 10, labelLight)
        fillRect(pixels, width, height, n2x + 18, n2y + 52, 116, 7, labelMuted)
        fillRect(pixels, width, height, n2x + 18, n2y + 68, 86, 7, labelMuted)
        fillRect(pixels, width, height, n2x + 18, n2y + 92, 76, 14, teal)

        // Node 3: Keystore / DB
        val n3x = 448
        val n3y = 104
        drawNodeCard(pixels, width, height, n3x, n3y, nodeW, nodeH, cardFill, cardBorder, amber)
        fillRect(pixels, width, height, n3x + 18, n3y + 30, 96, 10, labelLight)
        fillRect(pixels, width, height, n3x + 18, n3y + 52, 108, 7, labelMuted)
        fillRect(pixels, width, height, n3x + 18, n3y + 68, 74, 7, labelMuted)
        fillRect(pixels, width, height, n3x + 18, n3y + 92, 68, 14, amber)

        // Forward arrows
        drawArrowRight(pixels, width, height, n1x + nodeW + 4, n1y + 46, n2x - 4, teal)
        drawArrowRight(pixels, width, height, n2x + nodeW + 4, n2y + 46, n3x - 4, amber)

        // Return arrows
        drawArrowLeft(pixels, width, height, n2x + nodeW + 4, n2y + 84, n3x - 4, teal)
        drawArrowLeft(pixels, width, height, n1x + nodeW + 4, n1y + 84, n2x - 4, blue)

        // Footer legend bars
        fillRect(pixels, width, height, 40, 260, 12, 12, blue)
        fillRect(pixels, width, height, 60, 262, 72, 8, labelMuted)
        fillRect(pixels, width, height, 156, 260, 12, 12, teal)
        fillRect(pixels, width, height, 176, 262, 96, 8, labelMuted)
        fillRect(pixels, width, height, 296, 260, 12, 12, amber)
        fillRect(pixels, width, height, 316, 262, 84, 8, labelMuted)

        return encodeRgbPng(width, height, pixels)
    }

    private fun drawNodeCard(
        pixels: IntArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        cardW: Int,
        cardH: Int,
        fill: Int,
        border: Int,
        accent: Int,
    ) {
        fillRect(pixels, w, h, x, y, cardW, cardH, fill)
        drawRectBorder(pixels, w, h, x, y, cardW, cardH, border, 2)
        fillRect(pixels, w, h, x, y, cardW, 6, accent)
    }

    private fun drawArrowRight(pixels: IntArray, w: Int, h: Int, x1: Int, y: Int, x2: Int, color: Int) {
        fillRect(pixels, w, h, x1, y - 1, (x2 - x1).coerceAtLeast(1), 3, color)
        for (step in 0..7) {
            fillRect(pixels, w, h, x2 - step, y - step, 2, 2, color)
            fillRect(pixels, w, h, x2 - step, y + step, 2, 2, color)
        }
    }

    private fun drawArrowLeft(pixels: IntArray, w: Int, h: Int, x1: Int, y: Int, x2: Int, color: Int) {
        fillRect(pixels, w, h, x1, y - 1, (x2 - x1).coerceAtLeast(1), 3, color)
        for (step in 0..7) {
            fillRect(pixels, w, h, x1 + step, y - step, 2, 2, color)
            fillRect(pixels, w, h, x1 + step, y + step, 2, 2, color)
        }
    }

    private fun drawRectBorder(
        pixels: IntArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        rectW: Int,
        rectH: Int,
        color: Int,
        thickness: Int,
    ) {
        fillRect(pixels, w, h, x, y, rectW, thickness, color)
        fillRect(pixels, w, h, x, y + rectH - thickness, rectW, thickness, color)
        fillRect(pixels, w, h, x, y, thickness, rectH, color)
        fillRect(pixels, w, h, x + rectW - thickness, y, thickness, rectH, color)
    }

    private fun fillRect(
        pixels: IntArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        rectW: Int,
        rectH: Int,
        color: Int,
    ) {
        val xStart = x.coerceIn(0, w)
        val yStart = y.coerceIn(0, h)
        val xEnd = (x + rectW).coerceIn(0, w)
        val yEnd = (y + rectH).coerceIn(0, h)
        for (py in yStart until yEnd) {
            val rowOffset = py * w
            for (px in xStart until xEnd) {
                pixels[rowOffset + px] = color
            }
        }
    }

    private fun setPixel(pixels: IntArray, w: Int, h: Int, x: Int, y: Int, color: Int) {
        if (x in 0 until w && y in 0 until h) {
            pixels[y * w + x] = color
        }
    }

    private fun encodeRgbPng(width: Int, height: Int, rgbPixels: IntArray): ByteArray {
        val raw = ByteArray(height * (1 + width * 3))
        var outIdx = 0
        for (y in 0 until height) {
            raw[outIdx++] = 0 // Filter type None
            val rowOffset = y * width
            for (x in 0 until width) {
                val color = rgbPixels[rowOffset + x]
                raw[outIdx++] = ((color shr 16) and 0xFF).toByte()
                raw[outIdx++] = ((color shr 8) and 0xFF).toByte()
                raw[outIdx++] = (color and 0xFF).toByte()
            }
        }

        val deflater = Deflater(Deflater.BEST_SPEED)
        deflater.setInput(raw)
        deflater.finish()
        val idatStream = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            if (count > 0) {
                idatStream.write(buffer, 0, count)
            }
        }
        deflater.end()

        val out = ByteArrayOutputStream()
        out.write(PNG_SIGNATURE)

        val ihdr = ByteBuffer.allocate(13)
            .putInt(width)
            .putInt(height)
            .put(8.toByte()) // bit depth
            .put(2.toByte()) // color type: RGB
            .put(0.toByte()) // compression
            .put(0.toByte()) // filter
            .put(0.toByte()) // interlace
            .array()
        writeChunk(out, "IHDR", ihdr)
        writeChunk(out, "IDAT", idatStream.toByteArray())
        writeChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
}

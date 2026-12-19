package app.rafiq

import app.rafiq.data.pairing.QrDecoder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

/** Pure JVM tests for the camera frame decoding pipeline (no Android, no camera). */
class QrDecoderTest {

    private val link = "rafiq://pair?v=1&u=http%3A%2F%2F192.168.1.50%3A7432&c=TESTCODE&s=srv_home"

    private fun qrMatrix(text: String, size: Int): Pair<ByteArray, Int> {
        val hints = mapOf(
            EncodeHintType.MARGIN to 4,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val luminance = ByteArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                luminance[y * size + x] = if (matrix[x, y]) 0 else 255.toByte()
            }
        }
        return luminance to size
    }

    @Test
    fun `decodes an upright QR code`() {
        val (luminance, size) = qrMatrix(link, 420)
        assertEquals(link, QrDecoder.decodeLuminance(luminance, size, size, rotationDegrees = 0))
    }

    @Test
    fun `decodes QR code with unicode content`() {
        val text = "rafiq://pair?v=1&u=https%3A%2F%2Fhome.example&c=CODE1234&s=srv_%D8%A8%D9%8A%D8%AA"
        val (luminance, size) = qrMatrix(text, 420)
        assertEquals(text, QrDecoder.decodeLuminance(luminance, size, size))
    }

    @Test
    fun `decodes QR code for every camera rotation`() {
        val (upright, size) = qrMatrix(link, 420)
        for (rotation in listOf(0, 90, 180, 270)) {
            // A QR finder pattern is rotation invariant, so the frame still decodes when the
            // reported rotation is applied to an upright frame...
            assertEquals(
                "upright frame with rotation=$rotation",
                link,
                QrDecoder.decodeLuminance(upright, size, size, rotationDegrees = rotation),
            )
            // ...and a frame that really is rotated by the sensor must decode after correction.
            val rotatedFrame = rotateFrame(upright, size, size, rotation)
            assertEquals(
                "rotated frame with rotation=$rotation",
                link,
                QrDecoder.decodeLuminance(rotatedFrame, size, size, rotationDegrees = rotation),
            )
        }
    }

    @Test
    fun `normalizes negative and over-360 rotations`() {
        val (luminance, size) = qrMatrix(link, 420)
        assertEquals(link, QrDecoder.decodeLuminance(luminance, size, size, rotationDegrees = -90))
        assertEquals(link, QrDecoder.decodeLuminance(luminance, size, size, rotationDegrees = 450))
    }

    @Test
    fun `copyYPlane honours row and pixel strides`() {
        val width = 8
        val height = 6
        val rowStride = 18
        val pixelStride = 2
        val buffer = ByteBuffer.allocate(rowStride * height)
        for (row in 0 until height) {
            for (col in 0 until width) {
                buffer.put(row * rowStride + col * pixelStride, (row * width + col).toByte())
            }
        }
        // Padding bytes must be ignored (0x7F sentinel everywhere else).
        for (i in 0 until buffer.capacity()) {
            if (buffer.get(i) == 0.toByte() && i != 0) {
                buffer.put(i, 0x7F)
            }
        }
        val copied = QrDecoder.copyYPlane(buffer, width, height, rowStride, pixelStride)
        assertEquals(width * height, copied.size)
        for (row in 0 until height) {
            for (col in 0 until width) {
                assertEquals(
                    "row=$row col=$col",
                    (row * width + col).toByte(),
                    copied[row * width + col],
                )
            }
        }
    }

    @Test
    fun `decodes a QR code whose rows are padded by a larger row stride`() {
        val size = 420
        val rowStride = size + 37
        val (luminance, _) = qrMatrix(link, size)
        val padded = ByteBuffer.allocate(rowStride * size)
        // Fill the padding with white so a wrong stride would shear the image.
        for (i in 0 until padded.capacity()) padded.put(i, 255.toByte())
        for (y in 0 until size) {
            for (x in 0 until size) {
                padded.put(y * rowStride + x, luminance[y * size + x])
            }
        }
        val copied = QrDecoder.copyYPlane(padded, size, size, rowStride, pixelStride = 1)
        assertEquals(link, QrDecoder.decodeLuminance(copied, size, size))
    }

    @Test
    fun `returns null for blank garbage and invalid bounds`() {
        assertNull(QrDecoder.decodeLuminance(ByteArray(0), 0, 0))
        assertNull(QrDecoder.decodeLuminance(ByteArray(100), 10, 10))
        assertNull(QrDecoder.decodeLuminance(ByteArray(400) { 255.toByte() }, 20, 20))
        assertNull(QrDecoder.decodeLuminance(ByteArray(400), 20, 20))
        assertNull(QrDecoder.decodeLuminance(ByteArray(4), 10, 10))
        assertEquals(0, QrDecoder.copyYPlane(ByteBuffer.allocate(0), 0, 5, 0, 1).size)
    }

    private fun rotateFrame(
        luminance: ByteArray,
        width: Int,
        height: Int,
        rotation: Int,
    ): ByteArray {
        val normalized = ((rotation % 360) + 360) % 360
        if (normalized == 0) return luminance
        val out = ByteArray(width * height)
        val outWidth = if (normalized % 180 == 90) height else width
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = luminance[y * width + x]
                val (outX, outY) = when (normalized) {
                    90 -> (height - 1 - y) to x
                    180 -> (width - 1 - x) to (height - 1 - y)
                    else -> y to (width - 1 - x)
                }
                out[outY * outWidth + outX] = value
            }
        }
        return out
    }
}

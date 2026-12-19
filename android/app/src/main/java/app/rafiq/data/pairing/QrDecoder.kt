package app.rafiq.data.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.nio.ByteBuffer

/**
 * Pure-JVM QR decoding over a Y-plane luminance buffer, so the camera pipeline's hard parts
 * (strides, rotation, empty frames) are covered by plain unit tests.
 */
object QrDecoder {

    /**
     * Decodes one QR code from a row-major luminance buffer (0 = black, 255 = white).
     * [rotationDegrees] is the clockwise rotation needed to make the frame upright
     * (CameraX reports 90 for a portrait phone with a landscape sensor).
     */
    fun decodeLuminance(
        luminance: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int = 0,
    ): String? {
        if (width <= 0 || height <= 0 || luminance.size < width * height) return null
        val rotation = normalizeRotation(rotationDegrees)
        val rotated = rotate(luminance, width, height, rotation)
        val outWidth = if (rotation % 180 == 90) height else width
        val outHeight = if (rotation % 180 == 90) width else height
        val source = PlanarYUVLuminanceSource(
            rotated,
            outWidth,
            outHeight,
            0,
            0,
            outWidth,
            outHeight,
            false,
        )
        val reader = MultiFormatReader()
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.CHARACTER_SET to "UTF-8",
        )
        return try {
            reader.setHints(hints)
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text?.takeIf { it.isNotBlank() }
        } catch (_: ReaderException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            reader.reset()
        }
    }

    /**
     * Copies the Y (luminance) plane out of a YUV_420_888 buffer, honouring row and pixel
     * strides. CameraX buffers are often padded (rowStride > width) and can interleave pixels.
     */
    fun copyYPlane(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): ByteArray {
        if (width <= 0 || height <= 0) return ByteArray(0)
        val rowStrideSafe = maxOf(rowStride, width)
        val pixelStrideSafe = maxOf(pixelStride, 1)
        val duplicate = buffer.duplicate()
        val out = ByteArray(width * height)
        val basePosition = duplicate.position()
        for (row in 0 until height) {
            val rowStart = basePosition + row * rowStrideSafe
            for (col in 0 until width) {
                val index = rowStart + col * pixelStrideSafe
                out[row * width + col] = if (index < duplicate.limit()) duplicate.get(index) else 0
            }
        }
        return out
    }

    private fun normalizeRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360

    private fun rotate(luminance: ByteArray, width: Int, height: Int, rotation: Int): ByteArray {
        if (rotation == 0) return luminance
        val out = ByteArray(width * height)
        val outWidth = if (rotation % 180 == 90) height else width
        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                val value = luminance[rowBase + x]
                when (rotation) {
                    90 -> {
                        val outX = height - 1 - y
                        val outY = x
                        out[outY * outWidth + outX] = value
                    }

                    180 -> {
                        val outX = width - 1 - x
                        val outY = height - 1 - y
                        out[outY * outWidth + outX] = value
                    }

                    else -> { // 270
                        val outX = y
                        val outY = width - 1 - x
                        out[outY * outWidth + outX] = value
                    }
                }
            }
        }
        return out
    }
}

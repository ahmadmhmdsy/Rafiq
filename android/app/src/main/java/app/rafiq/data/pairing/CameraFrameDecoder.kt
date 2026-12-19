package app.rafiq.data.pairing

import androidx.camera.core.ImageProxy

/** Bridges a CameraX [ImageProxy] to the pure QR decoder. */
object CameraFrameDecoder {
    fun decode(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val luminance = QrDecoder.copyYPlane(
            buffer = plane.buffer,
            width = width,
            height = height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
        )
        return QrDecoder.decodeLuminance(
            luminance = luminance,
            width = width,
            height = height,
            rotationDegrees = image.imageInfo.rotationDegrees,
        )
    }
}

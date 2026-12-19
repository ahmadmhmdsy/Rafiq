package app.rafiq.domain

import app.rafiq.core.contracts.ArtifactKind
import java.util.Locale

object TaskFileUtils {
    const val MAX_TEXT_PREVIEW_BYTES: Long = 512L * 1024L // 512 KB
    const val MAX_IMAGE_PREVIEW_BYTES: Long = 5L * 1024L * 1024L // 5 MB

    /**
     * Validates and returns a clean relative POSIX path.
     * Rejects empty paths, absolute paths, null bytes, backslashes, and `..` traversal segments.
     */
    fun validateSafeRelativePath(rawPath: String): String? {
        if (rawPath.isBlank()) return null
        if (rawPath.contains('\u0000') || rawPath.contains('\\')) return null
        val trimmed = rawPath.trim()
        if (trimmed.startsWith("/")) return null
        if (trimmed.contains("://")) return null
        val segments = trimmed.split('/')
        if (segments.any { it == ".." || it.isEmpty() || it == "." }) return null
        return segments.joinToString("/")
    }

    fun fileName(path: String): String =
        path.substringAfterLast('/', missingDelimiterValue = path)

    fun extension(path: String): String {
        val name = fileName(path)
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.lastIndex) return ""
        return name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun inferKind(path: String, mimeType: String? = null): ArtifactKind {
        val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val ext = extension(path)
        return when {
            ext in MARKDOWN_EXTENSIONS || mime == "text/markdown" -> ArtifactKind.MARKDOWN
            ext in IMAGE_EXTENSIONS || (mime.startsWith("image/") && ext != "svg") -> ArtifactKind.IMAGE
            ext in BINARY_EXTENSIONS -> ArtifactKind.BINARY
            mime.startsWith("application/pdf") ||
                mime.startsWith("application/zip") ||
                mime.startsWith("application/octet-stream") -> ArtifactKind.BINARY
            else -> ArtifactKind.CODE
        }
    }

    fun isRenderableRasterImage(path: String, mimeType: String? = null): Boolean {
        val ext = extension(path)
        val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (ext == "svg" || mime.contains("svg")) return false
        return ext in RASTER_IMAGE_EXTENSIONS ||
            mime in RASTER_IMAGE_MIMES
    }

    fun inferMimeType(path: String): String = when (extension(path)) {
        "md", "markdown" -> "text/markdown"
        "kt", "kts" -> "text/x-kotlin"
        "java" -> "text/x-java"
        "py" -> "text/x-python"
        "go" -> "text/x-go"
        "ts", "tsx" -> "text/typescript"
        "js", "jsx", "mjs" -> "text/javascript"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "yaml", "yml" -> "application/yaml"
        "sql" -> "application/sql"
        "txt", "log" -> "text/plain"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes < 0L) return "0 B"
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    private val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "mdx")
    private val RASTER_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")
    private val IMAGE_EXTENSIONS = RASTER_IMAGE_EXTENSIONS + "svg"
    private val RASTER_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/webp")
    private val BINARY_EXTENSIONS = setOf(
        "pdf", "zip", "tar", "gz", "7z", "apk", "aab", "jar", "dex", "so", "bin", "exe",
        "mp4", "mov", "mp3", "wav", "ttf", "otf", "woff", "woff2",
    )
}

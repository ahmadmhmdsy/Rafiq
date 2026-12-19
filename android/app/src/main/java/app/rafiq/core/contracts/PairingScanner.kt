package app.rafiq.core.contracts

interface PairingScanner {
    val available: Boolean
    /** Opens the scanner and returns the scanned text, or null if cancelled. */
    suspend fun scan(): String?
}

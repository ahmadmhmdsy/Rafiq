package app.rafiq.data.pairing

import app.rafiq.core.contracts.PairingScanner

class UnavailablePairingScanner : PairingScanner {
    override val available: Boolean = false

    override suspend fun scan(): String? = null
}

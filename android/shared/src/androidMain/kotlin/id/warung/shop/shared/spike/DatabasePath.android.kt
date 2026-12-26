package id.warung.shop.shared.spike

import java.io.File

internal actual fun probeDatabasePath(): String =
    File(System.getProperty("java.io.tmpdir") ?: ".", "shop-yoo-phase0.db").absolutePath

internal actual fun openProbeDatabase(path: String): ProbeDatabase =
    error("Phase 0 Room probe is iOS-only; Phase 2 will pass Android Context from DI")

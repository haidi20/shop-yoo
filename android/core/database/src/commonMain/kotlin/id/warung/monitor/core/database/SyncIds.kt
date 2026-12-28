package id.warung.monitor.core.database

import kotlin.random.Random

/**
 * Generates a random UUID-shaped identifier usable on every KMP target.
 *
 * Orders keep their local autoincrement `id` for Room relations and reports,
 * while `uid` is the stable identity shared between devices and Drive files.
 */
fun newSyncUid(): String {
    val hex = "0123456789abcdef"
    fun part(length: Int): String = buildString(length) {
        repeat(length) { append(hex[Random.nextInt(16)]) }
    }
    return "${part(8)}-${part(4)}-4${part(3)}-${"89ab"[Random.nextInt(4)]}${part(3)}-${part(12)}"
}

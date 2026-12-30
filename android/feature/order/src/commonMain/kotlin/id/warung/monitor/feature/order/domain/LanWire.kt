package id.warung.monitor.feature.order.domain

/**
 * Minimal JSON for the four LAN envelopes.
 *
 * The module deliberately has no serialization dependency: the heavy JSONL
 * payload is written by Rust and never parsed here, and the envelopes are
 * flat and few. [writeJsonString] escapes the same characters Rust's writer
 * does so the receiver can echo a store name without breaking the document.
 */
object LanWire {

    /** `GET /v1/hello` response: public info only, no warung data. */
    data class Hello(
        val name: String,
        val model: String,
        val appVersion: String,
        val protocol: Int = LanTransferProtocol.VERSION,
    )

    /** `POST /v1/pair` request body. */
    data class PairRequest(val code: String)

    /** `POST /v1/pair` success body. */
    data class PairResponse(val token: String, val expiresAt: Long)

    /** `GET /v1/import/preview` and the upload response. */
    data class PreviewResponse(
        val insert: Int,
        val update: Int,
        val skip: Int,
        val error: Int,
        val orders: Int,
        val items: Int,
        val catalog: Int,
        val paymentMethods: Int,
        val purchases: Int,
        val purchaseItems: Int,
        val hasStore: Boolean,
        val version: Int,
        val dbSchema: Int,
        val appVersion: String,
        val exportedAt: String,
        val firstOrderAt: Long? = null,
        val lastOrderAt: Long? = null,
        val conflicts: Int = 0,
        val errorsTruncated: Boolean = false,
    )

    /** Structured error body; never carries a path, IP, or file content. */
    data class ErrorResponse(val code: String, val message: String)

    /** Body of `/v1/pair` failure other than 401; the UI shows [message]. */
    const val ERROR_WRONG_CODE = "wrong_code"
    const val ERROR_CODE_EXPIRED = "code_expired"
    const val ERROR_LISTENER_CLOSED = "listener_closed"
    const val ERROR_UNAUTHORIZED = "unauthorized"
    const val ERROR_TOO_LARGE = "too_large"
    const val ERROR_BAD_FILE = "bad_file"
    const val ERROR_BUSY = "busy"
    const val ERROR_INTERNAL = "internal"

    fun helloJson(hello: Hello): String =
        """{"name":${writeJsonString(hello.name)},"model":${writeJsonString(hello.model)},""" +
            """"appVersion":${writeJsonString(hello.appVersion)},"protocol":${hello.protocol}}"""

    fun pairResponseJson(response: PairResponse): String =
        """{"token":${writeJsonString(response.token)},"expiresAt":${response.expiresAt}}"""

    fun errorJson(error: ErrorResponse): String =
        """{"error":${writeJsonString(error.code)},"message":${writeJsonString(error.message)}}"""

    fun previewJson(preview: PreviewResponse): String = buildString {
        append('{')
        append("\"insert\":").append(preview.insert)
        append(",\"update\":").append(preview.update)
        append(",\"skip\":").append(preview.skip)
        append(",\"error\":").append(preview.error)
        append(",\"orders\":").append(preview.orders)
        append(",\"items\":").append(preview.items)
        append(",\"catalog\":").append(preview.catalog)
        append(",\"paymentMethods\":").append(preview.paymentMethods)
        append(",\"purchases\":").append(preview.purchases)
        append(",\"purchaseItems\":").append(preview.purchaseItems)
        append(",\"hasStore\":").append(preview.hasStore)
        append(",\"version\":").append(preview.version)
        append(",\"dbSchema\":").append(preview.dbSchema)
        append(",\"appVersion\":").append(writeJsonString(preview.appVersion))
        append(",\"exportedAt\":").append(writeJsonString(preview.exportedAt))
        append(",\"firstOrderAt\":").append(preview.firstOrderAt ?: "null")
        append(",\"lastOrderAt\":").append(preview.lastOrderAt ?: "null")
        append(",\"conflicts\":").append(preview.conflicts)
        append(",\"errorsTruncated\":").append(preview.errorsTruncated)
        append('}')
    }

    /** Plain JSON string literal, including the surrounding quotes. */
    fun writeJsonString(text: String): String = buildString(text.length + 2) {
        append('"')
        for (char in text) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (char < ' ') {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }

    /** Reads `"code"` from a small flat body; null when absent or malformed. */
    fun readStringField(json: String, field: String): String? {
        val key = "\"$field\""
        val keyIndex = json.indexOf(key)
        if (keyIndex < 0) return null
        var index = keyIndex + key.length
        while (index < json.length && json[index].isWhitespace()) index += 1
        if (index >= json.length || json[index] != ':') return null
        index += 1
        while (index < json.length && json[index].isWhitespace()) index += 1
        if (index >= json.length || json[index] != '"') return null
        index += 1
        val out = StringBuilder()
        while (index < json.length) {
            when (val char = json[index]) {
                '"' -> return out.toString()
                '\\' -> {
                    index += 1
                    if (index >= json.length) return null
                    when (val escape = json[index]) {
                        '"', '\\', '/' -> out.append(escape)
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (index + 4 >= json.length) return null
                            val code = json.substring(index + 1, index + 5).toIntOrNull(16)
                                ?: return null
                            out.append(code.toChar())
                            index += 4
                        }
                        else -> return null
                    }
                }
                else -> out.append(char)
            }
            index += 1
        }
        return null
    }

    /** Projects a Rust preview into the flat response above. */
    fun previewOf(preview: TransferPreview): PreviewResponse = PreviewResponse(
        insert = preview.counts.insert,
        update = preview.counts.update,
        skip = preview.counts.skip,
        error = preview.counts.error,
        orders = preview.orders,
        items = preview.items,
        catalog = preview.catalog,
        paymentMethods = preview.paymentMethods,
        purchases = preview.purchases,
        purchaseItems = preview.purchaseItems,
        hasStore = preview.hasStore,
        version = preview.version,
        dbSchema = preview.dbSchema,
        appVersion = preview.appVersion,
        exportedAt = preview.exportedAt,
        firstOrderAt = preview.firstOrderAt,
        lastOrderAt = preview.lastOrderAt,
        conflicts = preview.conflicts.size,
        errorsTruncated = preview.errorsTruncated,
    )
}

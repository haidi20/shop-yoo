package id.warung.monitor.feature.order.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout

/**
 * CIO client of the iOS sender.
 *
 * OkHttp does not exist on Kotlin/Native, but CIO has an iOS klib and runs the
 * same request/response path, so the shared sender logic is unchanged.
 */
internal actual fun lanSendHttpClient(): HttpClient = HttpClient(CIO) {
    expectSuccess = false
    install(HttpTimeout) {
        requestTimeoutMillis = LanSendTimeouts.REQUEST_MILLIS
        connectTimeoutMillis = LanSendTimeouts.CONNECT_MILLIS
        socketTimeoutMillis = LanSendTimeouts.SOCKET_MILLIS
    }
}

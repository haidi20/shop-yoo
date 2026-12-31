package id.warung.monitor.feature.order.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout

/**
 * OkHttp client of the Android sender.
 *
 * `expectSuccess = false` keeps every refusal on the screen's state machine
 * instead of throwing before the JSON body is read; the timeouts are shared
 * with iOS through [LanSendTimeouts].
 */
internal actual fun lanSendHttpClient(): HttpClient = HttpClient(OkHttp) {
    expectSuccess = false
    install(HttpTimeout) {
        requestTimeoutMillis = LanSendTimeouts.REQUEST_MILLIS
        connectTimeoutMillis = LanSendTimeouts.CONNECT_MILLIS
        socketTimeoutMillis = LanSendTimeouts.SOCKET_MILLIS
    }
}

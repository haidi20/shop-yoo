package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LanSendSourceTest {

    private val request = TransferExportRequest(
        dbPath = "/data/monitor.db",
        period = ReportPeriod(
            preset = ReportPreset.All,
            zoneId = "Asia/Makassar",
            nowMillis = 1_797_681_600_000,
        ),
        format = TransferFormat.Csv,
        includeLogo = true,
        includeDeviceSettings = true,
        includeCameraConfig = true,
        appVersion = "0.2.71",
        nowMillis = 1_797_681_600_000,
    )

    @Test
    fun the_whole_database_uses_the_change_snapshot_not_the_all_period() {
        val source = request.forLanSend(onlyCurrentPeriod = false, deviceId = "android-abc")

        val backup = assertIs<TransferSendSource.FullBackup>(source)
        assertEquals(0, backup.request.sinceMillis)
        assertEquals("/data/monitor.db", backup.request.dbPath)
        assertEquals("android-abc", backup.request.deviceId)
        assertEquals("0.2.71", backup.request.appVersion)
        assertEquals(1_797_681_600_000, backup.request.nowMillis)
        assertEquals(true, backup.request.includeLogo)
        assertEquals(true, backup.request.includeCameraConfig)
    }

    @Test
    fun the_current_period_keeps_the_screen_period_and_forces_jsonl() {
        val source = request.forLanSend(onlyCurrentPeriod = true, deviceId = "android-abc")

        val period = assertIs<TransferSendSource.Period>(source)
        assertEquals(ReportPreset.All, period.request.period.preset)
        assertEquals(TransferFormat.Jsonl, period.request.format)
        assertEquals("android-abc", period.request.deviceId)
    }

    @Test
    fun the_period_mode_does_not_silently_switch_the_preset() {
        val today = request.copy(
            period = request.period.copy(preset = ReportPreset.Today),
        )

        val source = today.forLanSend(onlyCurrentPeriod = true, deviceId = "android-abc")

        assertEquals(ReportPreset.Today, assertIs<TransferSendSource.Period>(source).request.period.preset)
    }
}

package id.warung.monitor.feature.order.data

import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferCancelled
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferFormat
import id.warung.monitor.feature.order.domain.TransferSendSource
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LanExportCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var database: MonitorDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private val request = TransferExportRequest(
        dbPath = "/data/monitor.db",
        period = ReportPeriod(
            preset = ReportPreset.Today,
            zoneId = "Asia/Makassar",
            nowMillis = 1_797_681_600_000,
        ),
        format = TransferFormat.Csv,
    )

    /** Records the file the writer opened, then writes to it the way Rust would. */
    private class FakeEngine(
        private val written: ByteArray = "{\"type\":\"order\"}\n".toByteArray(),
        private val result: () -> TransferExportResult = {
            TransferExportResult(bytes = written.size.toLong(), lines = 1, orders = 1, sha256 = "abc")
        },
    ) : TransferEngine {
        var usedRequest: TransferExportRequest? = null
        var usedChangesRequest: TransferChangeExportRequest? = null
        var openedFile: File? = null

        override fun previewExport(request: TransferExportRequest): TransferExportPreview =
            throw AssertionError("not used")

        override fun export(
            request: TransferExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            usedRequest = request
            openedFile?.writeBytes(written)
            return result()
        }

        override fun exportChanges(
            request: TransferChangeExportRequest,
            outFd: Long,
            cancel: TransferCancelHandle,
        ): TransferExportResult {
            usedChangesRequest = request
            openedFile?.writeBytes(written)
            return result()
        }

        override fun openImport(path: String): ImportSession =
            throw AssertionError("not used")

        override fun openImportBytes(bytes: ByteArray): ImportSession =
            throw AssertionError("not used")
    }

    private fun cache(engine: FakeEngine, maxBytes: Long = MAX_IMPORT_BYTES): LanExportCache =
        LanExportCache(
            directory = Path(temp.root.absolutePath),
            write = FdLanExportWriter(repository(engine)) { file ->
                engine.openedFile = file
                ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_TRUNCATE,
                )
            },
            maxBytes = maxBytes,
        )

    private fun repository(engine: TransferEngine?) = ReportTransferRepository(
        engine = engine,
        writer = TransferWriter(database),
    )

    @Test
    fun writes_jsonl_to_a_ready_cache_file() = runTest {
        val engine = FakeEngine()

        val prepared = cache(engine).prepare(TransferSendSource.Period(request), NoopCancel)

        assertEquals(TransferFormat.Jsonl, engine.usedRequest?.format)
        assertEquals("abc", prepared.result.sha256)
        assertEquals("lan-export-1.jsonl", prepared.name)
        assertTrue(File(prepared.path.toString()).exists())
        assertEquals("{\"type\":\"order\"}\n", File(prepared.path.toString()).readText())
        assertEquals(0, temp.root.listFiles()!!.count { it.name.endsWith(".part") })
    }

    @Test
    fun a_failed_export_leaves_no_file_behind() = runTest {
        val engine = FakeEngine(result = { throw TransferFailure("gagal") })

        assertFailsWith<TransferFailure> {
            cache(engine).prepare(TransferSendSource.Period(request), NoopCancel)
        }

        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun a_cancel_removes_the_partial_file() = runTest {
        val engine = FakeEngine(result = { throw TransferCancelled() })

        assertFailsWith<TransferCancelled> {
            cache(engine).prepare(TransferSendSource.Period(request), NoopCancel)
        }

        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun a_missing_engine_is_reported_and_cleaned_up() = runTest {
        val cache = LanExportCache(
            directory = Path(temp.root.absolutePath),
            write = FdLanExportWriter(repository(null)),
        )

        assertFailsWith<TransferFailure> {
            cache.prepare(TransferSendSource.Period(request), NoopCancel)
        }

        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun an_export_above_the_receiver_cap_is_refused() = runTest {
        val engine = FakeEngine(
            result = {
                TransferExportResult(
                    bytes = MAX_IMPORT_BYTES + 1,
                    lines = 1,
                    orders = 1,
                    sha256 = "abc",
                )
            },
        )

        assertFailsWith<TransferFailure> {
            cache(engine).prepare(TransferSendSource.Period(request), NoopCancel)
        }

        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun delete_removes_the_cached_backup() = runTest {
        val engine = FakeEngine()

        val prepared = cache(engine).prepare(TransferSendSource.Period(request), NoopCancel)

        assertTrue(prepared.delete())
        assertFalse(File(prepared.path.toString()).exists())
    }

    @Test
    fun a_full_backup_uses_the_change_snapshot_not_the_period_export() = runTest {
        val engine = FakeEngine()
        val backup = TransferSendSource.FullBackup(
            TransferChangeExportRequest(
                dbPath = "/data/monitor.db",
                deviceId = "android-abc",
                sinceMillis = 0,
                appVersion = "0.2.71",
                nowMillis = 1_797_681_600_000,
            ),
        )

        val prepared = cache(engine).prepare(backup, NoopCancel)

        assertEquals(null, engine.usedRequest, "export_data must not run for a backup")
        assertEquals(0, engine.usedChangesRequest?.sinceMillis)
        assertEquals("android-abc", engine.usedChangesRequest?.deviceId)
        assertTrue(File(prepared.path.toString()).exists())
    }

    @Test
    fun each_export_gets_its_own_cache_name() = runTest {
        val engine = FakeEngine()
        val cache = cache(engine)

        val first = cache.prepare(TransferSendSource.Period(request), NoopCancel)
        val second = cache.prepare(TransferSendSource.Period(request), NoopCancel)

        assertTrue(first.name != second.name)
        assertTrue(File(first.path.toString()).exists() && File(second.path.toString()).exists())
        first.delete()
        second.delete()
    }

    private object NoopCancel : TransferCancelHandle {
        override fun cancel() = Unit
    }
}

package id.warung.monitor.feature.settings.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackupClipboardTest {

    @Test
    fun backupErrorIsCopiedVerbatimToTheSystemClipboard() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val error = "Akses Google Drive ditolak\nCoba lagi setelah akun diizinkan."

        copyBackupError(context, error)

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(error, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }
}

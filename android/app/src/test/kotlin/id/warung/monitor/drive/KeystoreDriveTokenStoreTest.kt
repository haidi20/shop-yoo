package id.warung.monitor.drive

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.data.AeadCrypto
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Google refresh token must never sit in plaintext on disk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeystoreDriveTokenStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val encryptedFile: File
        get() = File(context.filesDir, "drive/token.bin")

    private fun store(key: String = KEY_A) = KeystoreDriveTokenStore(context, JvmAead(key))

    @Test
    fun aSavedRefreshTokenRoundTripsFromEncryptedStorage() = runTest {
        val store = store()

        store.writeRefreshToken("refresh-abc")

        assertEquals("refresh-abc", store.readRefreshToken())
        assertTrue(store.hasRefreshToken())
        val raw = String(encryptedFile.readBytes(), Charsets.ISO_8859_1)
        assertFalse("the refresh token must not be readable on disk", raw.contains("refresh-abc"))
    }

    @Test
    fun anUnenrolledStoreHasNoToken() = runTest {
        val store = store()

        assertNull(store.readRefreshToken())
        assertFalse(store.hasRefreshToken())
        assertFalse(encryptedFile.exists())
    }

    @Test
    fun clearingTheTokenDeletesTheEncryptedFile() = runTest {
        val store = store()
        store.writeRefreshToken("refresh-abc")

        store.writeRefreshToken(null)

        assertNull(store.readRefreshToken())
        assertFalse(store.hasRefreshToken())
        assertFalse(encryptedFile.exists())
    }

    @Test
    fun aBlankTokenIsStoredAsNoToken() = runTest {
        val store = store()
        store.writeRefreshToken("refresh-abc")

        store.writeRefreshToken("   ")

        assertNull(store.readRefreshToken())
        assertFalse(encryptedFile.exists())
    }

    @Test
    fun aTruncatedBlobIsDroppedInsteadOfWedgingSync() = runTest {
        encryptedFile.parentFile!!.mkdirs()
        encryptedFile.writeBytes(byteArrayOf(1, 2, 3))

        assertNull(store().readRefreshToken())
        assertFalse(encryptedFile.exists())
    }

    @Test
    fun aTokenEncryptedWithALostKeyIsForgotten() = runTest {
        store(KEY_A).writeRefreshToken("refresh-abc")

        assertNull(store(KEY_B).readRefreshToken())
        assertFalse(encryptedFile.exists())
    }

    private companion object {
        const val KEY_A = "0123456789abcdef0123456789abcdef"
        const val KEY_B = "fedcba9876543210fedcba9876543210"
    }
}

private class JvmAead(secret: String) : AeadCrypto {
    private val key = javax.crypto.spec.SecretKeySpec(secret.toByteArray(), "AES")

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            key,
            javax.crypto.spec.GCMParameterSpec(128, blob.copyOfRange(0, 12)),
        )
        return cipher.doFinal(blob, 12, blob.size - 12)
    }
}

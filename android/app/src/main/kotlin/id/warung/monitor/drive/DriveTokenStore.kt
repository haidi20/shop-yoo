package id.warung.monitor.drive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import id.warung.monitor.data.AEAD_IV_BYTES
import id.warung.monitor.data.AeadCrypto
import id.warung.monitor.data.AndroidKeystoreAead
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val KEY_ALIAS = "google_drive_refresh_token"
private const val DIRECTORY = "drive"
private const val FILE_NAME = "token.bin"

/**
 * Encrypted storage for the Google Drive refresh token.
 *
 * The access token is kept in memory only by [GoogleDriveAuthManager]; this
 * seam persists the long-lived refresh token behind Android Keystore. Callers
 * can never read the raw disk blob.
 */
interface DriveTokenStore {
    suspend fun readRefreshToken(): String?

    suspend fun hasRefreshToken(): Boolean

    /** `null` or a blank value removes the stored token. */
    suspend fun writeRefreshToken(token: String?)
}

@Singleton
class KeystoreDriveTokenStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DriveTokenStore {

    private var crypto: AeadCrypto? = null

    /** Test seam: Robolectric has no AndroidKeyStore provider. */
    constructor(context: Context, crypto: AeadCrypto) : this(context) {
        this.crypto = crypto
    }

    override suspend fun readRefreshToken(): String? = withContext(Dispatchers.IO) {
        val file = tokenFile()
        if (!file.exists()) return@withContext null
        val bytes = file.readBytes()
        if (bytes.size <= AEAD_IV_BYTES) {
            file.delete()
            return@withContext null
        }
        try {
            String(crypto().decrypt(bytes), Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            // A rotated or wiped key makes the old blob unreadable. Treat it
            // as disconnected instead of retrying a lost key forever.
            file.delete()
            null
        }
    }

    override suspend fun hasRefreshToken(): Boolean = readRefreshToken() != null

    override suspend fun writeRefreshToken(token: String?) = withContext(Dispatchers.IO) {
        val file = tokenFile()
        val trimmed = token?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed == null) {
            file.delete()
            return@withContext Unit
        }
        val encrypted = crypto().encrypt(trimmed.toByteArray(Charsets.UTF_8))
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(encrypted)
        if (!temp.renameTo(file)) {
            file.writeBytes(encrypted)
            temp.delete()
        }
        Unit
    }

    private fun crypto(): AeadCrypto = crypto ?: AndroidKeystoreAead(KEY_ALIAS).also { crypto = it }

    private fun tokenFile(): File = File(directory(), FILE_NAME)

    private fun directory(): File = File(context.filesDir, DIRECTORY).apply { mkdirs() }
}

package id.warung.monitor.drive

import android.content.Intent

/** Narrow auth seam so the backup controller can be tested without AppAuth. */
interface GoogleDriveAuth {
    suspend fun connectionState(): GoogleDriveConnection

    fun authorizationIntent(): Intent?

    suspend fun completeAuthorization(
        resultCode: Int,
        data: Intent?,
    ): GoogleDriveConnectResult

    suspend fun disconnect()
}

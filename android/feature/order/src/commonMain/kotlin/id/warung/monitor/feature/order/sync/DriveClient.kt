package id.warung.monitor.feature.order.sync

/**
 * Metadata of one file or folder in the app's fixed Google Drive tree.
 *
 * [appProperties] carries the small, app-owned keys (`kind`, `deviceId`, `seq`,
 * `createdAt`, `complete`) so pruning never has to trust a user-editable file
 * name and only prunes after a complete backup snapshot exists.
 */
data class DriveFile(
    val id: String,
    val name: String,
    val parentId: String,
    val isFolder: Boolean,
    val createdAt: Long,
    val modifiedAt: Long,
    val size: Long,
    val appProperties: Map<String, String> = emptyMap(),
)

/**
 * Minimal Google Drive v3 seam used by [GoogleDriveSyncEngine].
 *
 * The production implementation lives in `app` and adds OAuth + REST. Keeping
 * the seam here lets the common tests run two devices, retention and full
 * resync against an in-memory Drive without Android or network.
 */
interface DriveClient {
    /** Finds a folder by name under [parentId], creating it when absent. */
    suspend fun ensureFolder(parentId: String, name: String): DriveFile

    /** Lists direct child folders of [parentId]. */
    suspend fun listFolders(parentId: String): List<DriveFile>

    /** Lists direct child files of [parentId]. */
    suspend fun listFiles(parentId: String): List<DriveFile>

    suspend fun uploadFile(
        parentId: String,
        name: String,
        bytes: ByteArray,
        mimeType: String,
        appProperties: Map<String, String> = emptyMap(),
    ): DriveFile

    suspend fun downloadFile(fileId: String): ByteArray

    /** Permanently deletes a file; a missing file is treated as already gone. */
    suspend fun deleteFile(fileId: String)
}

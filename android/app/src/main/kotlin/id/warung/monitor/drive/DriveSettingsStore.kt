package id.warung.monitor.drive

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import id.warung.monitor.feature.settings.domain.BackupFrequency
import kotlinx.coroutines.flow.first

/** Non-secret Google Drive settings. The refresh token stays in [DriveTokenStore]. */
data class DriveSettings(
    val email: String? = null,
    val needsReauth: Boolean = false,
    val lastSyncAt: Long? = null,
    val lastBackupAt: Long? = null,
    val backupFrequency: BackupFrequency = BackupFrequency.Monthly,
    val backupEnabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val deviceLabel: String = "",
)

interface DriveSettingsStore {
    suspend fun read(): DriveSettings

    suspend fun setEmail(email: String?)

    suspend fun setNeedsReauth(value: Boolean)

    suspend fun setLastSyncAt(value: Long)

    suspend fun setLastBackupAt(value: Long)

    suspend fun setBackupFrequency(frequency: BackupFrequency)

    suspend fun setBackupEnabled(enabled: Boolean)

    suspend fun setWifiOnly(wifiOnly: Boolean)

    suspend fun setDeviceLabel(label: String)

    /** Removes account-specific metadata while keeping schedule and device label. */
    suspend fun clearAccount()
}

class DataStoreDriveSettingsStore(
    private val dataStore: DataStore<Preferences>,
) : DriveSettingsStore {

    override suspend fun read(): DriveSettings {
        val prefs = dataStore.data.first()
        return DriveSettings(
            email = prefs[KEY_EMAIL]?.takeIf { it.isNotBlank() },
            needsReauth = prefs[KEY_NEEDS_REAUTH] ?: false,
            lastSyncAt = prefs[KEY_LAST_SYNC]?.takeIf { it > 0L },
            lastBackupAt = prefs[KEY_LAST_BACKUP]?.takeIf { it > 0L },
            backupFrequency = BackupFrequency.fromStored(prefs[KEY_FREQUENCY]),
            backupEnabled = prefs[KEY_BACKUP_ENABLED] ?: true,
            wifiOnly = prefs[KEY_WIFI_ONLY] ?: true,
            deviceLabel = prefs[KEY_DEVICE_LABEL].orEmpty(),
        )
    }

    override suspend fun setEmail(email: String?) {
        dataStore.edit { prefs ->
            val clean = email?.trim()?.takeIf { it.isNotEmpty() }
            if (clean == null) prefs.remove(KEY_EMAIL) else prefs[KEY_EMAIL] = clean
        }
    }

    override suspend fun setNeedsReauth(value: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_NEEDS_REAUTH] = value }
    }

    override suspend fun setLastSyncAt(value: Long) {
        dataStore.edit { prefs -> prefs[KEY_LAST_SYNC] = value }
    }

    override suspend fun setLastBackupAt(value: Long) {
        dataStore.edit { prefs -> prefs[KEY_LAST_BACKUP] = value }
    }

    override suspend fun setBackupFrequency(frequency: BackupFrequency) {
        dataStore.edit { prefs -> prefs[KEY_FREQUENCY] = frequency.name }
    }

    override suspend fun setBackupEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_BACKUP_ENABLED] = enabled }
    }

    override suspend fun setWifiOnly(wifiOnly: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_WIFI_ONLY] = wifiOnly }
    }

    override suspend fun setDeviceLabel(label: String) {
        dataStore.edit { prefs ->
            val clean = label.trim().take(40)
            if (clean.isEmpty()) prefs.remove(KEY_DEVICE_LABEL) else prefs[KEY_DEVICE_LABEL] = clean
        }
    }

    override suspend fun clearAccount() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_EMAIL)
            prefs.remove(KEY_NEEDS_REAUTH)
            prefs.remove(KEY_LAST_SYNC)
            prefs.remove(KEY_LAST_BACKUP)
        }
    }

    private companion object {
        val KEY_EMAIL = stringPreferencesKey("google_email")
        val KEY_NEEDS_REAUTH = booleanPreferencesKey("needs_reauth")
        val KEY_LAST_SYNC = longPreferencesKey("last_sync_at")
        val KEY_LAST_BACKUP = longPreferencesKey("last_backup_at")
        val KEY_FREQUENCY = stringPreferencesKey("backup_frequency")
        val KEY_BACKUP_ENABLED = booleanPreferencesKey("backup_enabled")
        val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val KEY_DEVICE_LABEL = stringPreferencesKey("device_label")
    }
}

/** One DataStore per process. */
val Context.driveDataStore by preferencesDataStore(name = "google_drive")

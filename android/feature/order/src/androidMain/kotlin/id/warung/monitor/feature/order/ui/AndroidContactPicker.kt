package id.warung.monitor.feature.order.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import id.warung.monitor.feature.order.domain.normalizePhoneTo62

/**
 * Contact picker behind the shared order form.
 *
 * The system picker can return a URI whose phone number still needs
 * `READ_CONTACTS`, so a denial is reported through [onError] instead of
 * thrown. The launcher chain is remembered inside composition, which is why
 * the shared seam exposes it as a composable returning the click action.
 */
@Composable
fun rememberContactPickerAction(
    onPicked: (name: String, phone: String) -> Unit,
    onError: (String) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickContact(),
    ) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val picked = readContactFromUri(context, uri)
        if (picked != null) {
            onPicked(picked.first, picked.second)
        } else {
            report(context, onError, "Kontak tidak bisa dibaca. Isi nama dan no HP manual.")
        }
    }
    val permission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            picker.launch(null)
        } else {
            report(context, onError, "Izin kontak ditolak. Isi nama dan no HP manual.")
        }
    }
    return {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            picker.launch(null)
        } else {
            permission.launch(Manifest.permission.READ_CONTACTS)
        }
    }
}

/** Shows the reason as a Toast and also reports it to the caller. */
private fun report(context: Context, onError: (String) -> Unit, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    onError(message)
}

/**
 * Reads name and phone from a picked contact URI.
 *
 * Returns null on any failure (missing READ_CONTACTS, provider error) so the
 * activity-result callback never crashes the form.
 */
private fun readContactFromUri(context: Context, contactUri: Uri): Pair<String, String>? = try {
    queryContactFromUri(context, contactUri)
} catch (_: SecurityException) {
    null
} catch (_: Exception) {
    null
}

private fun queryContactFromUri(context: Context, contactUri: Uri): Pair<String, String>? {
    val cursor = context.contentResolver.query(contactUri, null, null, null, null) ?: return null
    cursor.use { c ->
        if (c.moveToFirst()) {
            val idIdx = c.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIdx = c.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
            val hasPhoneIdx = c.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER)
            val id = if (idIdx >= 0) c.getString(idIdx) else return null
            val name = if (nameIdx >= 0) c.getString(nameIdx) ?: "Pelanggan" else "Pelanggan"
            val hasPhone = if (hasPhoneIdx >= 0) c.getInt(hasPhoneIdx) else 0
            var phone = ""
            if (hasPhone > 0) {
                val phoneCursor = context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    null,
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                    arrayOf(id),
                    null,
                )
                phoneCursor?.use { pc ->
                    if (pc.moveToFirst()) {
                        val numIdx = pc.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                        if (numIdx >= 0) {
                            phone = normalizePhoneTo62(pc.getString(numIdx) ?: "")
                        }
                    }
                }
            }
            return Pair(name, phone)
        }
    }
    return null
}

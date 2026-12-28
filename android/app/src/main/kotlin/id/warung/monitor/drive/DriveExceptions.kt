package id.warung.monitor.drive

/** The refresh token is missing/revoked; the user must reconnect Google. */
class GoogleDriveReauthRequiredException(
    message: String = "Perlu hubungkan ulang akun Google",
) : Exception(message)

/** A retryable network/Google-side failure. */
class GoogleDriveTransientException(
    message: String = "Tidak dapat menghubungi Google",
    cause: Throwable? = null,
) : Exception(message, cause)

/** A non-retryable Drive/auth failure that should be shown to the user. */
class GoogleDrivePermanentException(
    message: String = "Permintaan Google Drive gagal",
    cause: Throwable? = null,
) : Exception(message, cause)

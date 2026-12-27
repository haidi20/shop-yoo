package id.warung.monitor.feature.order.domain

internal actual fun Throwable.isLinkageFailure(): Boolean = this is LinkageError

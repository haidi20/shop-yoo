package id.warung.monitor.feature.order.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.warung.monitor.feature.order.data.FdLanExportWriter
import id.warung.monitor.feature.order.data.ImportOutcome
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import id.warung.monitor.feature.order.domain.LanWire
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.toUserMessage
import id.warung.monitor.feature.order.net.AndroidLanDiscovery
import id.warung.monitor.feature.order.net.LanReceiveServer
import id.warung.monitor.feature.order.net.LanSendController
import java.security.SecureRandom
import kotlinx.coroutines.launch

/**
 * Stateful shell of "Pindahkan data".
 *
 * Owns the two long-lived workers for this screen only: the sender controller
 * (export + upload) and, while the Terima tab is open, the Ktor receiver with
 * its NSD registration. Both are torn down on dispose, so the listener never
 * outlives the screen. The screen itself stays stateless.
 */
@Composable
fun LanTransferRoute(
    repository: ReportTransferRepository?,
    dbPath: String?,
    exportRequest: () -> TransferExportRequest?,
    /** Stable per-install id stamped on exported rows; suspend, never blank. */
    deviceId: suspend () -> String,
    storeName: String,
    appVersion: String,
    darkTheme: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var tab by rememberSaveable { mutableStateOf(LanTab.Kirim) }
    var onlyCurrentPeriod by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    // True while a re-preview is running: the numbers on screen still belong
    // to the previous policy, so "Impor" must wait for the new ones.
    var policyBusy by remember { mutableStateOf(false) }
    var repreviewSeq by remember { mutableStateOf(0) }
    var policy by remember { mutableStateOf(TransferConflictPolicy.UpdateIfNewer) }
    var receiveState by remember { mutableStateOf<LanReceiveState>(LanReceiveState.Closed) }

    val discovery = remember(context.applicationContext) {
        AndroidLanDiscovery(context.applicationContext)
    }
    val sendController = remember(repository, dbPath) {
        repository?.let {
            LanSendController(
                repository = it,
                cacheDir = kotlinx.io.files.Path(context.cacheDir.absolutePath),
                exportRequest = exportRequest,
                deviceId = deviceId,
                exportWriter = FdLanExportWriter(it),
            )
        }
    }
    // Same lifecycle rule as the other order screens: the upload state stops
    // updating while the screen is not visible instead of recomposing behind
    // a different destination.
    val fallbackSendState = remember {
        kotlinx.coroutines.flow.MutableStateFlow(
            id.warung.monitor.feature.order.domain.LanSendState.Idle(),
        )
    }
    val sendState by (sendController?.state ?: fallbackSendState)
        .collectAsStateWithLifecycle()

    // The receiver needs the same repository; without it the Terima tab can
    // only explain that the report engine is unavailable.
    val pairing = remember(repository) {
        LanPairingState(
            now = System::currentTimeMillis,
            newCode = ::newPairingCode,
            newToken = ::newSessionToken,
        )
    }
    val receiveServer = remember(repository, dbPath) {
        if (repository == null || dbPath == null) {
            null
        } else {
            LanReceiveServer(
                repository = repository,
                dbPath = dbPath,
                pairing = pairing,
                hello = {
                    LanWire.Hello(
                        name = storeName.ifBlank { "Warung" },
                        model = Build.MODEL.orEmpty(),
                        appVersion = appVersion,
                    )
                },
                cacheDir = context.cacheDir.absolutePath,
            )
        }
    }
    var receiveAddress by remember { mutableStateOf<String?>(null) }
    var receiveNotice by remember { mutableStateOf<String?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }
    var sendJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // The listener is bound to the Terima tab: leaving it stops NSD and the
    // server, revokes the token, and deletes any file still waiting.
    LaunchedEffect(tab, receiveServer) {
        if (tab != LanTab.Terima || receiveServer == null) return@LaunchedEffect
        val port = try {
            receiveServer.start()
        } catch (error: Exception) {
            // Binding can fail (port exhaustion, engine refused). Show it
            // instead of letting the exception leave the effect silently.
            receiveState = LanReceiveState.Failed(
                "Tidak bisa membuka penerima di jaringan ini. Coba lagi.",
            )
            return@LaunchedEffect
        }
        // 0 means the tab was left (or the screen disposed) while the bind
        // was in flight; that listener is already stopped, so there is
        // nothing to advertise.
        if (port == 0) return@LaunchedEffect
        val address = discovery.localIpv4()
        receiveAddress = if (address == null) "Port $port" else "$address:$port"
        val advertised = discovery.register(
            instanceName = id.warung.monitor.feature.order.domain.LanDiscovery.instanceName(
                storeName = storeName,
                model = Build.MODEL.orEmpty(),
                sessionId = newSessionId(),
            ),
            port = port,
        )
        // A refused NSD registration must not replace the Waiting state: the
        // sender still pairs with the six-digit code, only automatic discovery
        // is unavailable. The notice is shown above the code instead.
        receiveNotice = if (advertised == null) {
            "Penemuan otomatis tidak aktif di jaringan ini. Ketik alamat di atas " +
                "pada HP pengirim; kode tetap dipakai."
        } else {
            null
        }
    }
    // Mirror the server state into the screen only while Terima is visible.
    DisposableEffect(tab, receiveServer) {
        val server = receiveServer
        val subscription = if (tab == LanTab.Terima && server != null) {
            scope.launch { server.state.collect { receiveState = it } }
        } else {
            null
        }
        onDispose {
            subscription?.cancel()
            if (tab == LanTab.Terima) {
                discovery.unregister()
                receiveAddress = null
                receiveNotice = null
            }
        }
    }
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            discovery.unregister()
            sendJob?.cancel()
            sendJob = null
            sendController?.close()
            // Leaving the screen must not leave a listener or a cache file
            // behind; shutdown is non-suspending so it survives scope cancel.
            receiveServer?.shutdown()
        }
    }

    fun runImport(
        server: LanReceiveServer,
        pending: LanReceiveServer.PendingUpload,
    ) {
        val repo = repository ?: return
        val chosenPolicy = pending.policy
        importing = true
        scope.launch {
            try {
                val outcome = repo.import(
                    session = pending.session,
                    singleTransaction = chosenPolicy == TransferConflictPolicy.ReplaceAll,
                )
                when (outcome) {
                    is ImportOutcome.Finished -> {
                        val summary = outcome.summary
                        server.release(pending)
                        server.markDone(
                            insert = summary.insert,
                            update = summary.update,
                            skip = summary.skip,
                            error = summary.error,
                        )
                    }
                    is ImportOutcome.Cancelled -> {
                        // The acknowledged batch prefix stays saved; the
                        // cached file is released so nothing is left behind.
                        server.release(pending)
                        server.markFailed("Impor dibatalkan")
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                // Leaving the screen: the file is released by shutdown().
                throw cancelled
            } catch (error: Exception) {
                // Keep the preview and the pending file so "Impor lagi" can
                // resume from the acknowledged prefix instead of making the
                // cashier walk back to the other phone and re-send.
                server.markImportFailed(error.toUserMessage("Gagal menyimpan data"))
            } finally {
                importing = false
            }
        }
    }

    LanTransferScreen(
        tab = tab,
        send = sendState,
        receive = receiveState,
        receiveAddress = receiveAddress,
        receiveNotice = receiveNotice,
        receivePolicy = policy,
        importing = importing,
        policyBusy = policyBusy,
        onlyCurrentPeriod = onlyCurrentPeriod,
        darkTheme = darkTheme,
        onTabChange = { next ->
            tab = next
            if (next == LanTab.Terima) {
                if (receiveServer == null) {
                    receiveState = LanReceiveState.Failed("Mesin laporan tidak tersedia")
                }
            } else {
                // Synchronous on purpose: an async stop() could interleave
                // with a later start() after a fast switch back to Terima,
                // leaving a visible code with a dead listener.
                receiveServer?.pause()
                receiveState = LanReceiveState.Closed
                discovery.unregister()
                receiveAddress = null
                receiveNotice = null
            }
        },
        onBack = onBack,
        onSearch = {
            scope.launch { sendController?.discover(discovery) }
        },
        onSelectPeer = { sendController?.select(it) },
        onManualAddress = { sendController?.useManualAddress(it) },
        onCodeChange = { sendController?.updateCode(it) },
        onConnect = {
            val state = sendState
            if (state is id.warung.monitor.feature.order.domain.LanSendState.Paired) {
                sendJob = scope.launch {
                    sendController?.send(state.peer, state.typedCode, onlyCurrentPeriod)
                }
            }
        },
        onOnlyCurrentPeriodChange = { onlyCurrentPeriod = it },
        onCancelSend = {
            // Cancel the whole coroutine, not just the Rust export handle:
            // otherwise an upload already in flight keeps writing and later
            // overwrites the reset screen with a stale Done/Failed state.
            sendJob?.cancel()
            sendJob = null
            sendController?.cancel()
            sendController?.backToPeers()
        },
        onReceiveNewCode = {
            // A new session must not inherit the previous one's policy, which
            // could still be ReplaceAll and delete local rows by accident.
            policy = TransferConflictPolicy.UpdateIfNewer
            repreviewSeq += 1
            policyBusy = false
            scope.launch {
                receiveServer?.let { server ->
                    if (server.port == 0) {
                        val port = server.start()
                        // start() now returns 0 when the tab was left or the
                        // screen disposed mid-bind; don't advertise a dead one.
                        if (port == 0) return@launch
                        val address = discovery.localIpv4()
                        receiveAddress = if (address == null) "Port $port" else "$address:$port"
                    } else {
                        // Explicit new session: drop any file still waiting
                        // for the old code, or the next sender is refused
                        // "busy" with no way to clear it from this screen.
                        server.newCode(dropPending = true)
                    }
                }
            }
        },
        onPolicyChange = { chosen ->
            policy = chosen
            repreviewSeq += 1
            val mine = repreviewSeq
            policyBusy = true
            // Re-preview against the new policy without writing anything.
            scope.launch {
                try {
                    receiveServer?.repreview(chosen)
                } finally {
                    // Only the newest re-preview clears the flag; an older one
                    // finishing must not re-enable a button mid-preview.
                    if (mine == repreviewSeq) policyBusy = false
                }
            }
        },
        onImport = {
            val server = receiveServer ?: return@LanTransferScreen
            val pending = server.pendingUpload() ?: return@LanTransferScreen
            // ReplaceAll deletes local rows, so it runs only after an explicit
            // second confirmation; every other policy imports immediately.
            if (pending.policy == TransferConflictPolicy.ReplaceAll) {
                confirmReplace = true
            } else {
                runImport(server, pending)
            }
        },
        modifier = modifier,
    )

    if (confirmReplace) {
        ReplaceAllDialog(
            darkTheme = darkTheme,
            onConfirm = {
                confirmReplace = false
                val server = receiveServer
                val pending = server?.pendingUpload()
                if (server != null && pending != null) {
                    runImport(server, pending)
                }
            },
            onDismiss = { confirmReplace = false },
        )
    }
}

/** Confirms the `ReplaceAll` import, which ignores the local timestamps. */
@Composable
private fun ReplaceAllDialog(
    darkTheme: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { androidx.compose.material3.Text("Timpa dengan kiriman?") },
        text = {
            androidx.compose.material3.Text(
                "Baris pesanan, katalog, dan pembelian yang ada di kiriman akan menimpa " +
                    "punya HP ini, termasuk yang lebih baru. Data lain di HP ini tetap, " +
                    "tidak ada yang dihapus. Tindakan ini tidak bisa dibatalkan.",
            )
        },
        confirmButton = {
            androidx.compose.material3.Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("lan-replace-confirm"),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFD32F2F),
                    contentColor = Color.White,
                ),
            ) { androidx.compose.material3.Text("Timpa") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("lan-replace-cancel"),
            ) { androidx.compose.material3.Text("Batal") }
        },
    )
}

private fun newPairingCode(): String {
    val random = SecureRandom()
    return buildString {
        repeat(LanTransferProtocol.CODE_LENGTH) { append(random.nextInt(10)) }
    }
}

private fun newSessionToken(): String {
    val bytes = ByteArray(LanTransferProtocol.TOKEN_BITS / 8)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

private fun newSessionId(): String {
    val bytes = ByteArray(3)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import id.warung.monitor.feature.order.data.ImportOutcome
import id.warung.monitor.feature.order.data.IosLanExportWriter
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.LanTransferProtocol
import id.warung.monitor.feature.order.domain.LanWire
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.toUserMessage
import id.warung.monitor.feature.order.net.IosLanDiscovery
import id.warung.monitor.feature.order.net.LanReceiveServer
import id.warung.monitor.feature.order.net.LanSendController
import kotlin.time.Clock
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.launch
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice

/**
 * iOS shell of "Pindahkan data".
 *
 * Same rules as the Android shell, with the platform seams swapped: Bonjour
 * `NSNetService` for discovery, the path-based C ABI writer for the export,
 * the C ABI import engine for the receive side, and `NSTemporaryDirectory()`
 * for both caches. The screen itself is the shared [LanTransferScreen].
 *
 * The listener lives only while the Terima tab is open, exactly like Android:
 * leaving it revokes the token and deletes a file still waiting, so a phone in
 * a pocket never accepts a backup.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
fun LanTransferRoute(
    repository: ReportTransferRepository?,
    dbPath: String?,
    deviceId: suspend () -> String,
    storeName: String,
    zoneId: String,
    appVersion: String,
    darkTheme: Boolean = true,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(LanTab.Kirim) }
    var onlyCurrentPeriod by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var policyBusy by remember { mutableStateOf(false) }
    var repreviewSeq by remember { mutableStateOf(0) }
    var policy by remember { mutableStateOf(TransferConflictPolicy.UpdateIfNewer) }
    var receiveState by remember { mutableStateOf<LanReceiveState>(LanReceiveState.Closed) }

    val cacheRoot = remember { NSTemporaryDirectory() }
    val discovery = remember { IosLanDiscovery() }
    val sendController = remember(repository, dbPath) {
        repository?.let {
            LanSendController(
                repository = it,
                cacheDir = kotlinx.io.files.Path(cacheRoot, "lan-out"),
                exportRequest = { exportRequest(dbPath, zoneId, appVersion) },
                deviceId = deviceId,
                exportWriter = IosLanExportWriter(),
            )
        }
    }
    val fallbackSendState = remember { kotlinx.coroutines.flow.MutableStateFlow(LanSendState.Idle()) }
    val sendState by (sendController?.state ?: fallbackSendState)
        .collectAsState(initial = LanSendState.Idle())

    val pairing = remember(repository) {
        LanPairingState(
            now = ::nowMillis,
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
                        model = UIDevice.currentDevice.model,
                        appVersion = appVersion,
                    )
                },
                cacheDir = kotlinx.io.files.Path(cacheRoot, "lan-in").toString(),
            )
        }
    }
    var receiveAddress by remember { mutableStateOf<String?>(null) }
    var receiveNotice by remember { mutableStateOf<String?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }
    var sendJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    LaunchedEffect(tab, receiveServer) {
        if (tab != LanTab.Terima || receiveServer == null) return@LaunchedEffect
        val port = try {
            receiveServer.start()
        } catch (error: Exception) {
            receiveState = LanReceiveState.Failed(
                "Tidak bisa membuka penerima di jaringan ini. Coba lagi.",
            )
            return@LaunchedEffect
        }
        if (port == 0) return@LaunchedEffect
        val address = discovery.localIpv4()
        receiveAddress = address?.let { "$it:$port" } ?: "Port $port"
        val advertised = discovery.advertise(
            instanceName = LanDiscovery.instanceName(
                storeName = storeName,
                model = UIDevice.currentDevice.model,
                sessionId = newSessionId(),
            ),
            port = port,
            txt = LanDiscovery.txtRecord(),
        )
        receiveNotice = if (advertised == null) {
            "Penemuan otomatis tidak aktif di jaringan ini. Ketik alamat di atas " +
                "pada HP pengirim; kode tetap dipakai."
        } else {
            null
        }
    }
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
                discovery.unadvertise()
                receiveAddress = null
                receiveNotice = null
            }
        }
    }
    DisposableEffect(Unit) {
        UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose {
            UIApplication.sharedApplication.idleTimerDisabled = false
            discovery.unadvertise()
            sendJob?.cancel()
            sendJob = null
            sendController?.close()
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
                        server.release(pending)
                        server.markFailed("Impor dibatalkan")
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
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
                receiveServer?.pause()
                receiveState = LanReceiveState.Closed
                discovery.unadvertise()
                receiveAddress = null
                receiveNotice = null
            }
        },
        onBack = onBack,
        onSearch = { scope.launch { sendController?.discover(discovery) } },
        onSelectPeer = { sendController?.select(it) },
        onManualAddress = { sendController?.useManualAddress(it) },
        onCodeChange = { sendController?.updateCode(it) },
        onConnect = {
            val state = sendState
            if (state is LanSendState.Paired) {
                sendJob = scope.launch {
                    sendController?.send(state.peer, state.typedCode, onlyCurrentPeriod)
                }
            }
        },
        onOnlyCurrentPeriodChange = { onlyCurrentPeriod = it },
        onCancelSend = {
            sendJob?.cancel()
            sendJob = null
            sendController?.cancel()
            sendController?.backToPeers()
        },
        onReceiveNewCode = {
            policy = TransferConflictPolicy.UpdateIfNewer
            repreviewSeq += 1
            policyBusy = false
            scope.launch {
                receiveServer?.let { server ->
                    if (server.port == 0) {
                        val port = server.start()
                        if (port == 0) return@launch
                        val address = discovery.localIpv4()
                        receiveAddress = address?.let { "$it:$port" } ?: "Port $port"
                    } else {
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
            scope.launch {
                try {
                    receiveServer?.repreview(chosen)
                } finally {
                    if (mine == repreviewSeq) policyBusy = false
                }
            }
        },
        onImport = {
            val server = receiveServer ?: return@LanTransferScreen
            val pending = server.pendingUpload() ?: return@LanTransferScreen
            if (pending.policy == TransferConflictPolicy.ReplaceAll) {
                confirmReplace = true
            } else {
                runImport(server, pending)
            }
        },
    )

    if (confirmReplace) {
        ReplaceAllImportDialog(
            darkTheme = darkTheme,
            onConfirm = {
                confirmReplace = false
                val server = receiveServer
                val pending = server?.pendingUpload()
                if (server != null && pending != null) runImport(server, pending)
            },
            onDismiss = { confirmReplace = false },
        )
    }
}

private fun exportRequest(
    dbPath: String?,
    zoneId: String,
    appVersion: String,
): TransferExportRequest? {
    if (dbPath == null) return null
    val now = nowMillis()
    return TransferExportRequest(
        dbPath = dbPath,
        period = ReportPeriod(
            preset = ReportPreset.Today,
            zoneId = zoneId,
            nowMillis = now,
        ),
        appVersion = appVersion,
        nowMillis = now,
    )
}

/** `NSNetService` accepts the full UUID text; the hex form keeps the TXT short. */
private fun newSessionToken(): String =
    NSUUID().UUIDString.replace("-", "") + NSUUID().UUIDString.replace("-", "")

private fun newSessionId(): String = NSUUID().UUIDString.replace("-", "").take(6)

/**
 * Six random digits, the same shape Android generates.
 *
 * The code only authorizes one upload against one receiver and expires, so a
 * shared PRNG is enough here; the session token (256 bits, from `NSUUID`) is
 * what actually protects the body.
 */
private fun newPairingCode(): String = buildString(LanTransferProtocol.CODE_LENGTH) {
    repeat(LanTransferProtocol.CODE_LENGTH) { append(kotlin.random.Random.nextInt(10)) }
}

/** Wall clock in UTC millis; the pairing state and the meta line share it. */
private fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()

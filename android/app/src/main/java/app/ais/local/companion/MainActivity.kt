package app.ais.local.companion

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ais.local.companion.ui.*
import app.ais.local.companion.ui.components.BionicSymbolGlyph
import app.ais.local.companion.ui.components.BionicSymbolId
import app.ais.local.companion.ui.components.StatusDiamondBadge
import app.ais.local.companion.ui.components.StatusTone
import app.ais.local.companion.ui.screens.*
import app.ais.local.companion.ui.theme.MineralBloomTheme
import app.ais.local.companion.ui.theme.MineralColors
import app.ais.local.companion.ui.theme.MineralMetrics
import org.json.JSONException
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.function.Consumer

class MainActivity : ComponentActivity() {
    companion object {
        private const val NOTIFICATIONS = 1
        private const val EXPORT = 2
        private const val IMPORT_ACCOUNT = 3
        private var copyVersion = 0
        private var pairingCopiedAt = 0L
        private var pendingClipboardClear = false
    }

    private lateinit var controller: CompanionController
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var pendingReport: String? = null
    private var pendingImportAddAsNew = true
    private var pendingImportDisplayName = ""

    private val uiState = mutableStateOf(CompanionUiSnapshot())

    private val serviceListener = Runnable { refreshCoreSnapshot() }
    private val eventListener = Consumer<JSONObject> { evt ->
        val type = evt.optString("type")
        if (type == "service_state_changed" || type == "account_state_changed" || type == "config_changed" || type == "events_overflow") {
            bumpGleam()
            refreshAll()
        } else if (type == "model_state_changed") {
            val payload = evt.optJSONObject("payload")
            val models = parseModelItems(payload?.optJSONArray("models"))
            uiState.value = uiState.value.copy(models = models, gleamKey = uiState.value.gleamKey + 1)
        } else if (type == "update_state_changed") {
            val payload = evt.optJSONObject("payload")
            if (payload != null) uiState.value = uiState.value.copy(updateStatus = payload)
        } else if (type == "queue_state_changed") {
            val q = evt.optJSONObject("payload")
            if (q != null) {
                uiState.value = uiState.value.copy(
                    queueRunning = q.optInt("running", 0),
                    queueQueued = q.optInt("queued", 0),
                    queueMaxSize = q.optInt("max_queue_size", uiState.value.queueMaxSize),
                    currentModel = q.optString("current_model", ""),
                )
            }
        }
    }

    private val countdownTick: Runnable = object : Runnable {
        override fun run() {
            if (!pendingClipboardClear) {
                if (uiState.value.clipboardCountdownSec != 0) {
                    uiState.value = uiState.value.copy(clipboardCountdownSec = 0)
                }
                return
            }
            val remainingMs = 60_000L - (SystemClock.elapsedRealtime() - pairingCopiedAt)
            if (remainingMs <= 0L) {
                if (resumed && hasWindowFocus()) clearPairingClipboard(copyVersion)
                uiState.value = uiState.value.copy(clipboardCountdownSec = 0)
            } else {
                uiState.value = uiState.value.copy(clipboardCountdownSec = ((remainingMs + 999L) / 1000L).toInt())
                handler.postDelayed(this, 1000L)
            }
        }
    }

    private val pollAccountVerify = Runnable { refreshManagedAndModels() }

    private fun installedVersion(): String {
        return try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: PackageManager.NameNotFoundException) {
            ""
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF1C1B20.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF1C1B20.toInt()),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            pendingReport = savedInstanceState.getString("report")
        }
        controller = CompanionController(this)
        val ver = installedVersion()
        val rt = if (BuildConfig.HAS_MAG_RUNTIME) "Mag Client + SpiderMonkey" else "Mag receiver fixture"
        uiState.value = uiState.value.copy(
            versionName = ver,
            runtimeLabel = rt,
            listenPort = controller.listenPort,
            baseUrl = controller.baseUrl,
        )

        setContent {
            MineralBloomTheme {
                MineralCompanionApp()
            }
        }
    }

    @Composable
    private fun MineralCompanionApp() {
        val ui by uiState
        var selectedTab by remember { mutableStateOf(MobileTab.Overview) }
        val config = LocalConfiguration.current
        val useRail = config.screenWidthDp >= 600

        LaunchedEffect(selectedTab) {
            when (selectedTab) {
                MobileTab.Models -> loadModels()
                MobileTab.Diagnostics -> refreshDiagnostics(false)
                MobileTab.Accounts -> refreshAccountsList()
                else -> {}
            }
        }

        val screenContent: @Composable (Modifier) -> Unit = { mod ->
            Box(modifier = mod.background(MineralColors.Charcoal900)) {
                when (selectedTab) {
                    MobileTab.Overview -> OverviewScreen(
                        ui = ui,
                        onStartService = ::requestStart,
                        onStopService = { controller.stopService(); bumpGleam() },
                        onRecoverService = {
                            controller.recoverService("manual_recover", false) {
                                bumpGleam()
                                toast("Connection recovery triggered")
                                refreshAll()
                            }
                        },
                        onCopyEndpoint = {
                            copyToClipboard("AIS local endpoint", controller.baseUrl, false)
                            bumpGleam()
                            toast("API address copied")
                        },
                        onCopyPairingKey = {
                            controller.getPairingKey { key ->
                                if (key.isNullOrBlank()) {
                                    toast("Could not read the key. Reset the pairing key first.")
                                } else {
                                    copyToClipboard("AIS pairing key", key, true)
                                    bumpGleam()
                                    toast("Pairing key copied (auto-clears in 60 seconds)")
                                }
                            }
                        },
                        onFetchPairingKey = { cb -> controller.getPairingKey { cb(it) } },
                        onForgetPairing = {
                            clearPairingClipboard()
                            controller.forgetPairing {
                                bumpGleam()
                                toast("Pairing key revoked and service stopped")
                                refreshAll()
                            }
                        },
                        onCancelActive = {
                            controller.cancelActiveRequest {
                                toast("Abort of the in-flight generation requested")
                                refreshAll()
                            }
                        },
                        onSignInOffline = {
                            controller.signInOfflineTestSession { refreshOfflineSession(); toast("24-hour offline test session enabled") }
                        },
                        onClearOffline = {
                            controller.clearOfflineTestSession { refreshOfflineSession(); toast("Test account data cleared") }
                        },
                        onNavigate = { selectedTab = it },
                    )

                    MobileTab.Accounts -> AccountsScreen(
                        ui = ui,
                        onOpenAiStudio = ::openGoogleAiStudio,
                        onPickSessionFile = { addNew, name ->
                            pendingImportAddAsNew = addNew
                            pendingImportDisplayName = name
                            pickAccountFile()
                        },
                        onOpenSecurePasteDialog = ::openSecureCookieDialog,
                        onSwitchAccount = ::switchManagedAccount,
                        onVerifyAccount = { id, isActive ->
                            if (!ui.isRunningLike) {
                                toast("Start the on-device service first.")
                            } else if (isActive) {
                                controller.refreshActiveAccount {
                                    bumpGleam()
                                    toast("Online verification and model refresh triggered")
                                    refreshAll()
                                }
                            } else {
                                controller.verifyAccount(id) {
                                    bumpGleam()
                                    toast("Account verification complete")
                                    refreshAll()
                                }
                            }
                        },
                        onRenameAccount = { id, name ->
                            controller.renameAccountAsync(id, name) { reply ->
                                if (reply.optBoolean("ok")) {
                                    toast("Account renamed")
                                    refreshAccountsList()
                                } else {
                                    toast("Rename failed")
                                }
                            }
                        },
                        onClearCache = { id ->
                            controller.clearAccountCache(id) {
                                bumpGleam()
                                toast("Current account session cache cleared")
                            }
                        },
                        onDeleteAccount = { id ->
                            controller.deleteAccount(id, true) { ok ->
                                toast(if (ok) "Account deleted" else "Failed to delete account")
                                refreshAll()
                            }
                        },
                        onClearAllAccounts = {
                            controller.clearAccounts {
                                toast("All on-device accounts cleared")
                                refreshAll()
                            }
                        },
                    )

                    MobileTab.Models -> ModelsScreen(
                        ui = ui,
                        onRefreshCatalog = {
                            controller.refreshActiveAccount {
                                bumpGleam()
                                toast("Model catalog refreshed")
                                loadModels()
                            }
                        },
                        onToggleHidden = { model, hidden ->
                            controller.setModelHidden(model.accountId, model.id, hidden) { reply ->
                                if (reply.optBoolean("ok")) {
                                    val arr = reply.optJSONObject("result")?.optJSONArray("models")
                                    if (arr != null) uiState.value = uiState.value.copy(models = parseModelItems(arr))
                                    else loadModels()
                                    bumpGleam()
                                } else {
                                    toast("Failed to update model visibility")
                                }
                            }
                        },
                        onResetStates = { includeHidden ->
                            val activeId = ui.accounts.firstOrNull { it.active }?.id ?: ""
                            controller.resetModelStates(activeId, includeHidden) {
                                bumpGleam()
                                toast(if (includeHidden) "All models shown again" else "Model cooldown state reset")
                                loadModels()
                            }
                        },
                    )

                    MobileTab.Network -> NetworkScreen(
                        ui = ui,
                        onSavePortAndQueue = { port, qMax, qTimeout ->
                            if (port !in 1024..65535) {
                                toast("Listen port must be between 1024–65535")
                                return@NetworkScreen
                            }
                            if (qMax !in 0..32 || qTimeout !in 1..300) {
                                toast("Queue capacity must be 0–32, timeout must be 1–300 seconds")
                                return@NetworkScreen
                            }
                            if (port != ui.listenPort) {
                                controller.updateListenPort(port) { reply ->
                                    if (reply.optBoolean("ok")) {
                                        bumpGleam()
                                        toast("Port updated to $port. Update the API address in SillyTavern too.")
                                    } else {
                                        toast("Port update failed (may be in use); the original port was kept.")
                                    }
                                    refreshAll()
                                }
                            }
                            controller.updateSchedulerConfig(qMax, qTimeout) {
                                bumpGleam()
                                toast("Scheduling queue settings saved")
                                refreshAll()
                            }
                        },
                        onTestProxy = { proxy, cb ->
                            controller.testProxyConfig(proxy) { reply ->
                                if (reply.optBoolean("ok")) {
                                    val res = reply.optJSONObject("result")
                                    cb(res?.optBoolean("ok", true) ?: true, res?.optString("message", "Proxy connectivity OK") ?: "Proxy connectivity OK")
                                } else {
                                    cb(false, reply.optString("error", "Proxy test failed. Make sure the service is started."))
                                }
                            }
                        },
                        onSaveProxy = { proxy, preserveAuth ->
                            controller.updateProxyConfig(proxy, false, preserveAuth) { reply ->
                                if (reply.optBoolean("ok")) {
                                    bumpGleam()
                                    toast("Upstream proxy encrypted, saved and applied")
                                    refreshAll()
                                } else {
                                    toast("Invalid proxy settings; not applied.")
                                }
                            }
                        },
                        onResetProxy = {
                            controller.resetProxyConfig {
                                bumpGleam()
                                toast("Restored to default: follow system proxy")
                                refreshAll()
                            }
                        },
                    )

                    MobileTab.Diagnostics -> DiagnosticsScreen(
                        ui = ui,
                        onRefreshDiagnostics = { probe ->
                            refreshDiagnostics(probe)
                            bumpGleam()
                            toast("Diagnostics snapshot refreshed")
                        },
                        onExportDiagnostics = ::startExportDiagnostics,
                        onClearHistory = {
                            controller.clearRequestHistory {
                                uiState.value = uiState.value.copy(history = emptyList())
                                toast("Request history cleared")
                            }
                        },
                        onExplainError = { code, cb ->
                            controller.explainError(code) { reply ->
                                cb(reply.optJSONObject("result"))
                            }
                        },
                        onCheckUpdates = { chan ->
                            controller.checkForUpdates(chan) { reply ->
                                if (reply.optBoolean("ok")) {
                                    val res = reply.optJSONObject("result")
                                    uiState.value = uiState.value.copy(updateStatus = res)
                                    bumpGleam()
                                    val avail = res?.optJSONObject("info")?.optBoolean("update_available") == true
                                    toast(if (avail) "New version found" else "Already on the latest version")
                                } else {
                                    toast(reply.optString("error", "Update check failed"))
                                }
                            }
                        },
                        onDownloadUpdate = { url, name, sha ->
                            controller.downloadUpdate(url, name, sha) { reply ->
                                if (reply.optBoolean("ok")) {
                                    uiState.value = uiState.value.copy(updateStatus = reply.optJSONObject("result"))
                                    toast("Background download and SHA-256 verification started")
                                } else {
                                    toast(reply.optString("error", "Download failed to start"))
                                }
                            }
                        },
                        onCancelUpdate = {
                            controller.cancelUpdateDownload { reply ->
                                uiState.value = uiState.value.copy(updateStatus = reply.optJSONObject("result"))
                                toast("Download cancelled")
                            }
                        },
                        onInstallDownloadedApk = { path, sha ->
                            controller.installDownloadedApk(this@MainActivity, path, sha) { reply ->
                                if (!reply.optBoolean("ok")) {
                                    toast(reply.optString("error", "APK verification failed or the system installer could not be opened"))
                                }
                            }
                        },
                    )
                }
            }
        }

        if (useRail) {
            // Landscape / Tablet Left Monolith Rail
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MineralColors.Charcoal900)
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                Column(
                    modifier = Modifier
                        .width(80.dp)
                        .fillMaxHeight()
                        .background(MineralColors.Charcoal850),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val (_, railTone) = serviceStateUi(ui.serviceState)
                    val railDotColor = when (railTone) {
                        StatusTone.OK -> MineralColors.StatusOkText
                        StatusTone.WARN -> MineralColors.StatusWarnText
                        StatusTone.ERROR -> MineralColors.StatusErrorText
                        StatusTone.BRAND -> MineralColors.MistViolet300
                        StatusTone.IDLE -> MineralColors.StatusIdleText
                    }
                    Row(
                        modifier = Modifier.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BionicSymbolGlyph(symbol = BionicSymbolId.BrandMark, size = 24.dp, gleamKey = ui.gleamKey)
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .rotate(45f)
                                .background(railDotColor),
                        )
                    }
                    HorizontalDivider(thickness = 1.dp, color = MineralColors.Groove)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp, horizontal = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        MobileTab.entries.forEach { tab ->
                            val active = tab == selectedTab
                            val shape = RoundedCornerShape(MineralMetrics.RadiusSm)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 46.dp)
                                    .clip(shape)
                                    .background(if (active) MineralColors.Ceramic800 else androidx.compose.ui.graphics.Color.Transparent)
                                    .border(1.dp, if (active) MineralColors.AccentRim else androidx.compose.ui.graphics.Color.Transparent, shape)
                                    .clickable { selectedTab = tab }
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    tab.index,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.5.sp,
                                    color = if (active) MineralColors.MistViolet300 else MineralColors.Ash500,
                                )
                                Text(
                                    tab.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) MineralColors.Bone100 else MineralColors.Ash400,
                                )
                            }
                        }
                    }
                }
                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MineralColors.Groove))
                screenContent(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            // Portrait Top Brand Strip + Content + Etched Bottom Ceramic Bar
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MineralColors.Charcoal900)
                    .statusBarsPadding(),
            ) {
                // Compact Top Monolith Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MineralColors.Charcoal850)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BionicSymbolGlyph(symbol = BionicSymbolId.BrandMark, size = 24.dp, gleamKey = ui.gleamKey)
                        Text(
                            text = "AIS Companion",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MineralColors.Bone100,
                        )
                    }
                    val (lbl, tone) = serviceStateUi(ui.serviceState)
                    StatusDiamondBadge(label = lbl, tone = tone)
                }
                HorizontalDivider(thickness = 1.dp, color = MineralColors.Groove)

                screenContent(Modifier.weight(1f).fillMaxWidth())

                // Etched Bottom Navigation Bar
                HorizontalDivider(thickness = 1.dp, color = MineralColors.Etched)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MineralColors.Charcoal850)
                        .navigationBarsPadding()
                        .height(MineralMetrics.BottomBarHeight)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MobileTab.entries.forEach { tab ->
                        val active = tab == selectedTab
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable { selectedTab = tab },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(24.dp)
                                    .height(2.dp)
                                    .background(if (active) MineralColors.MistViolet300 else androidx.compose.ui.graphics.Color.Transparent),
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = tab.index,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = if (active) MineralColors.MistViolet300 else MineralColors.Ash500,
                            )
                            Text(
                                text = tab.label,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) MineralColors.Bone100 else MineralColors.Ash400,
                            )
                        }
                    }
                }
            }
        }
    }

    // --- Lifecycle & Data Sync ---

    override fun onResume() {
        super.onResume()
        resumed = true
        controller.addServiceListener(serviceListener)
        controller.addControlEventListener(eventListener)
        if ("stopped" == CompanionService.state && CompanionService.wasRunning(this) &&
            getSharedPreferences("companion-service", MODE_PRIVATE).getBoolean("boot_recovery_deferred", false)
        ) {
            controller.startService()
        }
        refreshAll()
        flushPendingClipboardClear()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) flushPendingClipboardClear()
    }

    override fun onPause() {
        resumed = false
        controller.removeServiceListener(serviceListener)
        controller.removeControlEventListener(eventListener)
        handler.removeCallbacks(pollAccountVerify)
        handler.removeCallbacks(countdownTick)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (pendingReport != null) outState.putString("report", pendingReport)
    }

    private fun bumpGleam() {
        uiState.value = uiState.value.copy(gleamKey = uiState.value.gleamKey + 1)
    }

    private fun refreshAll() {
        refreshCoreSnapshot()
        refreshAccountsList()
        refreshOfflineSession()
        refreshManagedAndModels()
        refreshDiagnostics(false)
    }

    private fun refreshCoreSnapshot() {
        val st = CompanionService.state
        val msg = if ("stopped" == st && CompanionService.wasRunning(this)) {
            "The previous service ended. Tap Start to reconnect."
        } else {
            CompanionService.status
        }
        val svcCfg = ConfigVault.loadServiceConfig(this)
        val proxyCfg = ConfigVault.loadProxy(this)
        uiState.value = uiState.value.copy(
            serviceState = st,
            serviceMessage = msg,
            listenPort = svcCfg.listenPort,
            baseUrl = CompanionService.currentEndpoint(this),
            queueMaxSize = svcCfg.queueMaxSize,
            queueTimeoutSec = svcCfg.queueTimeoutSec,
            proxy = proxyCfg,
        )
        controller.getServiceStatus { reply ->
            if (!resumed || !reply.optBoolean("ok")) return@getServiceStatus
            val res = reply.optJSONObject("result") ?: return@getServiceStatus
            val q = res.optJSONObject("queue")
            val acct = res.optJSONObject("account")
            val upd = res.optJSONObject("update")
            uiState.value = uiState.value.copy(
                uptimeMs = res.optLong("uptime_ms", uiState.value.uptimeMs),
                queueRunning = q?.optInt("running", 0) ?: 0,
                queueQueued = q?.optInt("queued", 0) ?: 0,
                currentModel = q?.optString("current_model", "") ?: "",
                activeAccountState = acct?.optString("state", uiState.value.activeAccountState) ?: uiState.value.activeAccountState,
                activeAccountModels = acct?.optInt("model_count", uiState.value.activeAccountModels) ?: uiState.value.activeAccountModels,
                activeDeviceBound = acct?.optBoolean("device_bound", uiState.value.activeDeviceBound) ?: uiState.value.activeDeviceBound,
                updateStatus = upd ?: uiState.value.updateStatus,
            )
        }
    }

    private fun refreshAccountsList() {
        controller.listAccountsAsync { list ->
            if (!resumed) return@listAccountsAsync
            uiState.value = uiState.value.copy(
                accounts = list,
                indexUnreadable = controller.isAccountIndexUnreadable,
            )
        }
    }

    private fun refreshOfflineSession() {
        controller.getOfflineTestSession { obj ->
            if (!resumed) return@getOfflineTestSession
            uiState.value = uiState.value.copy(
                offlineState = obj.optString("state", "signed_out"),
                offlineExpiresAtMs = obj.optLong("expires_at_ms", 0L),
            )
        }
    }

    private fun refreshManagedAndModels() {
        handler.removeCallbacks(pollAccountVerify)
        CompanionService.managedAccountStatus(this) { status ->
            if (!resumed) return@managedAccountStatus
            uiState.value = uiState.value.copy(
                activeAccountState = status,
                activeAccountModels = CompanionService.managedModelCount(),
                activeDeviceBound = CompanionService.isManagedDeviceBound(),
            )
            if (status == "verifying" || status == "online_ready" || status == "mock_ready") {
                loadModels()
            }
            if (status == "verifying") {
                handler.postDelayed(pollAccountVerify, 1500L)
            }
        }
    }

    private fun loadModels() {
        if (!CompanionService.isRunningLikeState(CompanionService.state)) return
        controller.listModels("") { reply ->
            if (!resumed || !reply.optBoolean("ok")) return@listModels
            uiState.value = uiState.value.copy(models = parseModelItems(reply.optJSONArray("result")))
        }
    }

    private fun refreshDiagnostics(probeNetwork: Boolean) {
        controller.getDiagnostics { report ->
            if (!resumed || report == null) return@getDiagnostics
            val env = report.optJSONObject("account_environment")
            uiState.value = uiState.value.copy(
                diagnostics = report,
                envTimezone = env?.optString("timezone", "") ?: "",
                envLocale = env?.optString("locale", "") ?: "",
                envSource = env?.optString("timezone_source", "") ?: "",
            )
        }
        if (CompanionService.isRunningLikeState(CompanionService.state)) {
            controller.healthCheck(probeNetwork) { reply ->
                if (resumed && reply.optBoolean("ok")) {
                    uiState.value = uiState.value.copy(health = reply.optJSONObject("result"))
                }
            }
            controller.listRequestHistory(40) { reply ->
                if (resumed && reply.optBoolean("ok")) {
                    uiState.value = uiState.value.copy(history = parseHistoryItems(reply.optJSONArray("result")))
                }
            }
        }
    }

    // --- Platform Intents, Security & Clipboard ---

    private fun requestStart() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notification_prompted", false)
        ) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notification_prompted", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
            return
        }
        if (!controller.startService()) {
            toast("Android refused the foreground service operation. Retry with the app in the foreground.")
        } else {
            bumpGleam()
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATIONS) {
            controller.startService()
            bumpGleam()
        }
    }

    private fun openGoogleAiStudio() {
        val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/"))
        browser.addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            startActivity(browser)
        } catch (_: Exception) {
            toast("Could not open the browser. Visit aistudio.google.com in your browser.")
        }
    }

    @Suppress("DEPRECATION")
    private fun pickAccountFile() {
        val picker = Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        try {
            startActivityForResult(picker, IMPORT_ACCOUNT)
        } catch (_: Exception) {
            toast("Could not open the on-device file picker.")
        }
    }

    private fun openSecureCookieDialog(hasExisting: Boolean) {
        val dp = resources.displayMetrics.density
        val pad = (18 * dp).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val addNewRadio = RadioButton(this).apply { text = "Add as new account and enable"; isChecked = true }
        val updateRadio = RadioButton(this).apply { text = "Update current active account credentials" }
        if (hasExisting) {
            val rg = RadioGroup(this).apply {
                orientation = RadioGroup.VERTICAL
                addView(addNewRadio)
                addView(updateRadio)
            }
            container.addView(rg)
        }

        val nameInput = EditText(this).apply {
            hint = "Account name (optional, blank = auto-number)"
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(64))
        }
        container.addView(nameInput)

        val cookieInput = EditText(this).apply {
            hint = "Paste Cookie / JSON (masked by default, screenshot-safe)"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            filters = arrayOf(InputFilter.LengthFilter(ManagedAccountVault.MAX_BYTES))
        }
        container.addView(cookieInput)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Enter your Cookie")
            .setMessage("Credentials are stored only on this device, Keystore-encrypted, and verified directly with Google AI Studio after the service starts.")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Import encrypted") { _, _ ->
                val bytes = cookieInput.text.toString().toByteArray(StandardCharsets.UTF_8)
                val addNew = !hasExisting || addNewRadio.isChecked
                val displayName = nameInput.text.toString().trim()
                cookieInput.text.clear()
                importManagedBytes(displayName.ifEmpty { null }, addNew, bytes)
            }
            .create()
        dialog.setOnDismissListener { cookieInput.text.clear() }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun importManagedBytes(displayName: String?, addAsNew: Boolean, rawBytes: ByteArray) {
        CompanionService.importManagedAccount(this, displayName, addAsNew, { rawBytes }) { result ->
            Arrays.fill(rawBytes, 0.toByte())
            handleImportResult(result)
        }
    }

    private fun handleImportResult(result: String?) {
        if (!resumed) return
        val deviceBoundNotice = result != null && result.endsWith(":bound")
        val state = if (deviceBoundNotice) result!!.removeSuffix(":bound") else result ?: "unavailable"
        when (state) {
            "invalid" -> toast("Unrecognized session format, missing required Google Cookie, or file over 256 KiB.")
            "unsupported" -> toast("This build does not support this session type (e.g. external browser auto-renew extension).")
            "expired" -> toast("This virtual session has expired.")
            "unavailable" -> toast("Could not read, save or restore the on-device account.")
            else -> {
                bumpGleam()
                toast("Account imported encrypted")
            }
        }
        if (deviceBoundNotice && !isFinishing && !isDestroyed) {
            AlertDialog.Builder(this)
                .setTitle("Device-bound session imported")
                .setMessage("This Cookie contains a device-bound field (__Secure-1PSIDRTS); it was allowed and verification continues.\n\nThis session is bound to the original browser device and may expire in about 2 hours; re-export and import after expiry. For a longer lifetime, sign in to Google AI Studio again in Firefox or a private window and export from there.")
                .setPositiveButton("Got it", null)
                .show()
        }
        refreshAll()
    }

    private fun switchManagedAccount(accountId: String, forceCancel: Boolean) {
        controller.switchActiveAccount(accountId, forceCancel) { reply ->
            if (isFinishing || isDestroyed) return@switchActiveAccount
            if (!reply.optBoolean("ok") && "busy" == reply.optString("error_code")) {
                AlertDialog.Builder(this)
                    .setTitle("Account busy")
                    .setMessage("The current account still has running or queued requests. Cancel them and switch?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Cancel and switch") { _, _ -> switchManagedAccount(accountId, true) }
                    .show()
            } else {
                bumpGleam()
                refreshAll()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startExportDiagnostics() {
        controller.getDiagnostics { report ->
            if (!resumed || isFinishing) return@getDiagnostics
            if (report == null) {
                toast("Could not read diagnostics. Please retry.")
                return@getDiagnostics
            }
            try {
                pendingReport = report.toString(2) + "\n"
                val picker = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "ais-diagnostics.json")
                startActivityForResult(picker, EXPORT)
            } catch (_: Exception) {
                pendingReport = null
                toast("Could not open the file save screen.")
            }
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == IMPORT_ACCOUNT) {
            if (resultCode == RESULT_OK && data?.data != null) {
                val uri = data.data!!
                val addNew = pendingImportAddAsNew
                val name = pendingImportDisplayName.ifEmpty { null }
                CompanionService.importManagedAccount(this, name, addNew, { app ->
                    ManagedAccountVault.readBounded(app.contentResolver.openInputStream(uri), ManagedAccountVault.MAX_BYTES)
                }) { result ->
                    handleImportResult(result)
                }
            }
            return
        }
        if (requestCode != EXPORT) return
        val report = pendingReport
        pendingReport = null
        if (resultCode != RESULT_OK || data?.data == null || report == null) return
        controller.saveDiagnostics(data.data, report) { saved ->
            toast(if (saved) "Redacted diagnostic report exported" else "Failed to save the file. Please retry.")
        }
    }

    private fun copyToClipboard(label: String, value: String, sensitive: Boolean) {
        val clip = ClipData.newPlainText(label, value)
        if (sensitive) {
            val flags = PersistableBundle()
            flags.putBoolean("android.content.extra.IS_SENSITIVE", true)
            flags.putInt("aisCopyVersion", ++copyVersion)
            clip.description.extras = flags
            pairingCopiedAt = SystemClock.elapsedRealtime()
            pendingClipboardClear = true
            handler.removeCallbacks(countdownTick)
            handler.post(countdownTick)
        }
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }

    private fun flushPendingClipboardClear() {
        handler.removeCallbacks(countdownTick)
        if (!pendingClipboardClear || !resumed || !hasWindowFocus()) return
        val remaining = 60_000L - (SystemClock.elapsedRealtime() - pairingCopiedAt)
        if (remaining > 0L) {
            handler.post(countdownTick)
        } else {
            clearPairingClipboard(copyVersion)
            uiState.value = uiState.value.copy(clipboardCountdownSec = 0)
        }
    }

    private fun clearPairingClipboard() {
        pendingClipboardClear = false
        clearPairingClipboard(0)
        uiState.value = uiState.value.copy(clipboardCountdownSec = 0)
    }

    private fun clearPairingClipboard(version: Int) {
        pendingClipboardClear = false
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val description = clipboard.primaryClipDescription ?: return
        if ("AIS pairing key" != description.label?.toString()) return
        if (version != 0 && (description.extras == null || description.extras.getInt("aisCopyVersion") != version)) return
        if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
        else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

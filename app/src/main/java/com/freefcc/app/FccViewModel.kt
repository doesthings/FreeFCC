package com.freefcc.app

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Immutable UI state for the entire app.
 *
 * The ViewModel updates this via copy() and the Compose layer observes it
 * with collectAsStateWithLifecycle(). Every field here represents something
 * the UI needs to render.
 */
data class AppState(
    val status: String = "idle",
    val message: String = "",
    val isConnected: Boolean = false,
    val isFccEnabled: Boolean = false,
    val is4gBusy: Boolean = false,
    val cellularSession: Boolean = false,
    val wirelessOnly: Boolean = false,
    val fourGMessage: String = "",
    val isBusy: Boolean = false,
    val isHardwareBusy: Boolean = false,
    val busyProgress: Float = 0f,
    val aircraftSerial: String = "",
    val manualSerial: String = "",
    val isProbingSerial: Boolean = false,
    val controllerModel: String = "",
    val deviceInfo: String = "",
    val isQueryingInfo: Boolean = false,
    val autoFcc: Boolean = false,
    val isLedBusy: Boolean = false,
    val ledStatus: String = "",
    val logMessages: List<String> = emptyList(),
    // Update state
    val updateInfo: UpdateInfo? = null,
    val isCheckingUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Float = 0f,
    val isUpdateDownloaded: Boolean = false,
    val updateAvailable: Boolean = false,
    val updateChecked: Boolean = false,
    // Keepalive state
    val isKeepaliveRunning: Boolean = false,
    // ACK summary of the last FCC apply, e.g. "ACKs: 40 ok, 2 rejected, ..."
    val lastAckSummary: String = "",
    // FCC diagnostic (per-frame ACK report, copyable for bug reports)
    val isRunningDiagnostic: Boolean = false,
    val diagnosticReport: String = "",
    // Region result: what was written, over which path, and what the radio reported back
    val fccOutcome: String = "",
    val fccDetail: String = "",
    val regionReadback: String = "",
    val appliedVia: String = "",
    val fccPath: FccPath = FccPath.LEGACY,
    val fccMode: FccMode = FccMode.AUTO,
    // 4G: last link-mode reading from the radio
    val fourGLinkMode: String = "",
    val aircraftFirmware: String = ""
)

enum class FccPath { LEGACY, COMPACT, ROUTED }

/**
 * Manages all app state and business logic.
 *
 * The UI never touches the transport layer directly. It calls methods on
 * this ViewModel, which runs operations on a background thread (Dispatchers.IO)
 * and updates the observable [state] flow. The UI reacts to state changes
 * automatically via Compose's collectAsStateWithLifecycle().
 *
 * @param app The Application context, used for SharedPreferences and asset loading
 */
class FccViewModel(private val app: Application) : AndroidViewModel(app) {

    companion object {
        const val APP_VERSION = "1.7.5"

        /**
         * How long a user action waits for a background keepalive write to
         * finish before reporting "busy". A keepalive write holds the lock for
         * about 100 ms, so this never blocks noticeably.
         */
        private const val USER_LOCK_WAIT_MS = 600L

        /** Auto-FCC connection attempts, 2 s apart. */
        private const val AUTO_CONNECT_ATTEMPTS = 10

        /** How long the diagnostic waits for each frame's ACK. */
        private const val DIAGNOSTIC_ACK_WINDOW_MS = 400
    }

    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    private val transport = DumlTransport()
    private val prefs = app.getSharedPreferences("freefcc", Context.MODE_PRIVATE)
    private var routeLearner: Job? = null

    /**
     * Keeps one read-only connection to the local proxy while connected and
     * teaches the live route table from every valid frame. Never writes
     * anything.
     */
    private fun startRouteLearner() {
        routeLearner?.cancel()
        routeLearner = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                transport.listenContinuously { isActive }
                delay(500)
            }
        }
    }

    private fun stopRouteLearner() {
        routeLearner?.cancel()
        routeLearner = null
    }

    /**
     * Runs one route discovery right after connecting, so component addresses
     * are known before the first apply. Discovery only reads and queries the
     * route table.
     */
    private fun primeRoutes() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                transport.discoverFccRouting(
                    _state.value.controllerModel, ::log, _state.value.wirelessOnly
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onCleared() {
        stopRouteLearner()
        super.onCleared()
    }

    init {
        // MainActivity.onCreate() calls init() below on every Activity re-creation
        // (e.g. config change), but this class init{} runs exactly once per
        // ViewModel instance — the collector must live here, not in init().
        viewModelScope.launch {
            HardwareLock.busy.collect { busy -> update { copy(isHardwareBusy = busy) } }
        }
        // Restore the cached aircraft serial from a previous session so the
        // user does not have to re-probe before 4G if the drone is the same.
        // A manually-entered serial takes priority and is shown in the field.
        val manual = prefs.getString("manual_aircraft_sn", "").orEmpty()
        val cachedSerial = prefs.getString("aircraft_serial", "").orEmpty()
        val shown = if (manual.isNotEmpty()) manual else cachedSerial
        update { copy(manualSerial = manual, aircraftSerial = shown) }
    }

    /**
     * Stores (or clears) a manually-entered aircraft serial. A manual serial
     * takes priority over auto-detection everywhere — the reliable fallback
     * when the controller never surfaces the serial on its own.
     */
    fun setManualSerial(serial: String) {
        val s = serial.trim().uppercase()
        prefs.edit().putString("manual_aircraft_sn", s).apply()
        if (s.isEmpty()) {
            update { copy(manualSerial = "") }
            log("Manual serial cleared — auto-detection will be used")
        } else {
            update { copy(manualSerial = s, aircraftSerial = s) }
            log(if (DumlTransport.isValidSerial(s)) "Manual serial saved" else "Manual serial saved (unusual format)")
        }
    }

    /** Claims the shared hardware lock for one operation. Returns false if another (including the keepalive service) is already running. */
    private fun beginHardwareOp(): Boolean = HardwareLock.tryBeginWithin(USER_LOCK_WAIT_MS)

    /** Releases the shared hardware lock. Must run in a finally block covering every exit path. */
    private fun endHardwareOp() = HardwareLock.end()

    /**
     * One-time start-up. MainActivity calls this from every onCreate(), and an
     * Activity is re-created on many config changes, so the guard matters:
     * without it every re-creation re-ran auto-FCC (re-sending the FCC frames
     * and re-launching DJI Fly, which shows up as the screen flashing).
     */
    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        val model = try { Build.DEVICE } catch (_: Exception) { "unknown" }
        val cellular = prefs.contains("cellular_aircraft")
        val autoEnabled = !cellular && prefs.getBoolean("auto_fcc", false)
        // Sync the keepalive toggle with the persistent flag so the UI is
        // correct after a process restart (e.g. low-memory kill + sticky restart).
        val keepaliveRunning = FccKeepaliveService.isRunningFlagSet(app)
        update { copy(controllerModel = model, status = "disconnected", autoFcc = autoEnabled,
            isKeepaliveRunning = keepaliveRunning, cellularSession = cellular) }

        if (autoEnabled) {
            log("Auto-FCC enabled — connecting and applying...")
            autoConnectAndApply()
        }

        checkForUpdates()
    }

    // --- Auto-FCC ---

    /**
     * Toggles auto-FCC on or off. When enabled, the app will automatically
     * connect to the controller and apply FCC mode every time it launches.
     * The setting is saved to SharedPreferences and persists across restarts.
     */
    fun toggleAutoFcc() {
        if (_state.value.cellularSession || _state.value.is4gBusy) return
        val newValue = !_state.value.autoFcc
        prefs.edit().putBoolean("auto_fcc", newValue).apply()
        update { copy(autoFcc = newValue) }
        log(if (newValue) "Auto-FCC enabled — will auto-connect on next launch" else "Auto-FCC disabled")
    }

    /**
     * Connects to the controller and applies FCC mode automatically.
     * Waits for connection, then sends the FCC profile, starts the keepalive
     * service, and launches DJI Fly.
     */
    private fun autoConnectAndApply() {
        runOnIO {
            // Wait briefly for an in-flight keepalive write rather than
            // aborting, which would make auto-FCC flaky on relaunch.
            if (!HardwareLock.tryBeginWithin(2500)) {
                log("Auto-FCC skipped — another hardware operation is already running")
                return@runOnIO
            }
            try {
                if (_state.value.cellularSession || _state.value.is4gBusy) {
                    log("Auto-FCC skipped — 4G is active")
                    return@runOnIO
                }
                DumlTransport.learnedRoutes.clear()
                // Wait a moment for the UI to render
                delay(1000)

                // Try to connect — scans all known ports
                update { copy(status = "connecting", message = "Auto-connecting...") }
                // Right after the controller boots, DJI's local services can
                // take a few seconds to come up; retry instead of giving up on
                // the first miss (about 20 s in total).
                var found = transport.connectRadio(_state.value.controllerModel, ::log)
                var attempt = 1
                while (!found && attempt < AUTO_CONNECT_ATTEMPTS) {
                    update { copy(message = "Waiting for the controller... ($attempt/$AUTO_CONNECT_ATTEMPTS)") }
                    delay(2000)
                    found = transport.connectRadio(_state.value.controllerModel, ::log)
                    attempt++
                }
                if (!found) {
                    log("Auto-FCC: controller not found — is the drone powered on?")
                    update { copy(status = "disconnected", message = "Controller not found. Auto-FCC will retry when you tap Connect.") }
                    return@runOnIO
                }

                log("Auto-FCC: controller connected")
                val detectedPort = transport.getDetectedPort()
                log(if (detectedPort > 0) "DUML port detected: $detectedPort" else "Wireless-only connection")
                val serial = if (detectedPort > 0) transport.probeSerial(1500) else ""
                if (serial.isNotEmpty()) {
                    prefs.edit().putString("aircraft_serial", serial).apply()
                }
                startRouteLearner()
                update {
                    copy(
                        status = "connected",
                        isConnected = true,
                        aircraftSerial = serial,
                        wirelessOnly = detectedPort < 0,
                        message = "Connected. Auto-applying FCC..."
                    )
                }
                if (serial.isNotEmpty()) log("Aircraft serial: ${DiagnosticReport.maskSerial(serial)}")

                // Apply FCC
                delay(500)
                update { copy(status = "applying", isBusy = true, busyProgress = 0f, message = "Applying FCC mode...") }
                log("Auto-FCC: applying FCC mode...")

                val result = applyRegion(Region.FCC, _state.value.fccMode)
                publishApplyResult(result)

                if (result.verdict.outcome != ApplyOutcome.FAILED) {
                    if (_state.value.fccPath == FccPath.LEGACY) startKeepalive()
                    delay(500)
                    update { copy(message = "Launching DJI Fly...") }
                    log("Auto-FCC: launching DJI Fly")
                    launchDjiFly()
                } else {
                    update {
                        copy(
                            status = "connected",
                            message = "Auto-FCC failed — try manually",
                            isBusy = false,
                            busyProgress = 0f
                        )
                    }
                    log("Auto-FCC: apply failed — try manually")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Auto-FCC error: ${e.message}")
                update { copy(status = "disconnected", message = "Auto-FCC error: ${e.message}", isBusy = false, busyProgress = 0f) }
            } finally {
                endHardwareOp()
            }
        }
    }

    // --- Connection ---

    /**
     * Connects to the DUML proxy, auto-detecting the correct port.
     * Probes for the aircraft serial number after connecting.
     */
    fun connect() {
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }
        update { copy(status = "connecting", message = "Connecting to controller...") }
        log("Connecting to controller...")

        runOnIO {
            try {
                // A learned route belongs to one link session; start clean.
                DumlTransport.learnedRoutes.clear()
                if (transport.connectRadio(_state.value.controllerModel, ::log)) {
                    log("Controller connected")
                    startRouteLearner()
                    val detectedPort = transport.getDetectedPort()
                    log(if (detectedPort > 0) "DUML port detected: $detectedPort" else "Wireless-only connection")
                    // Fast passive probe only at connect; the full probe runs on
                    // demand (Read Serial, Info) so Connect stays quick.
                    val serial = if (detectedPort > 0) transport.probeSerial(1500) else ""
                    if (serial.isNotEmpty()) {
                        prefs.edit().putString("aircraft_serial", serial).apply()
                    }
                    val manualSerial = prefs.getString("manual_aircraft_sn", "").orEmpty()
                    val cachedSerial = prefs.getString("aircraft_serial", "").orEmpty()
                    val shownSerial = when {
                        serial.isNotEmpty() -> serial
                        manualSerial.isNotEmpty() -> manualSerial
                        else -> cachedSerial
                    }
                    update {
                        copy(
                            status = "connected",
                            message = if (shownSerial.isNotEmpty()) {
                                "Connected — $shownSerial" +
                                    if (serial.isEmpty()) " (from previous session/manual entry)" else ""
                            } else {
                                "Connected. Ready to apply FCC."
                            },
                            isConnected = true,
                            aircraftSerial = shownSerial,
                            wirelessOnly = detectedPort < 0
                        )
                    }
                    if (serial.isNotEmpty()) log("Aircraft serial: ${DiagnosticReport.maskSerial(serial)}")
                    primeRoutes()
                } else {
                    update {
                        copy(
                            status = "disconnected",
                            message = "Controller not found. Make sure the drone is powered on and linked.",
                            isConnected = false
                        )
                    }
                    log("Connection failed — is the drone powered on?")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                update {
                    copy(
                        status = "disconnected",
                        message = "Connection error: ${e.message}",
                        isConnected = false
                    )
                }
                log("Connect error: ${e.message}")
            } finally {
                endHardwareOp()
            }
        }
    }

    // --- FCC ---

    /** Selection is local to this session. Changing it never sends a command. */
    fun selectFccMode(mode: FccMode) {
        update { if (isHardwareBusy || isBusy || isRunningDiagnostic) this else copy(fccMode = mode) }
    }

    fun enableFcc() {
        if (_state.value.cellularSession || _state.value.is4gBusy) return
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }
        update { copy(status = "applying", isBusy = true, busyProgress = 0f, message = "Switching to FCC...") }
        log("Switching region to FCC...")

        runOnIO {
            try {
                val result = applyRegion(Region.FCC, _state.value.fccMode)
                publishApplyResult(result)
                if (result.verdict.outcome != ApplyOutcome.FAILED && _state.value.fccPath == FccPath.LEGACY) {
                    startKeepalive()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("FCC apply error: ${e.message}")
                update { copy(status = "connected", message = "FCC apply error: ${e.message}", isBusy = false, busyProgress = 0f, isFccEnabled = false, fccOutcome = "failed") }
            } finally {
                endHardwareOp()
            }
        }
    }

    /** Restores the CE (Europe) region descriptor. */
    fun disableFcc() {
        if (_state.value.fccPath == FccPath.ROUTED || _state.value.cellularSession || _state.value.wirelessOnly) return
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }
        // Stop keepalive first — otherwise it re-applies FCC 2 seconds after
        // we restore CE, undoing the user's intent.
        if (_state.value.isKeepaliveRunning) stopKeepalive()
        update { copy(status = "restoring", isBusy = true, busyProgress = 0f, message = "Restoring CE region...") }
        log("Restoring CE region...")

        runOnIO {
            try {
                val result = applyRegion(Region.CE)
                publishApplyResult(result, restored = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("CE restore error: ${e.message}")
                update { copy(status = "connected", message = "CE restore error: ${e.message}", isBusy = false, isFccEnabled = false, fccOutcome = "failed") }
            } finally {
                endHardwareOp()
            }
        }
    }

    private fun fccProfile(mode: FccMode): Profiles.Profile {
        val model = _state.value.controllerModel
        val started = android.os.SystemClock.elapsedRealtime()
        if (_state.value.isBusy) update { copy(message = "Checking firmware routes…") }
        val wirelessOnly = _state.value.wirelessOnly
        var discovered = transport.discoverFccRouting(model, ::log, wirelessOnly)
        // New FW may rely on component addresses advertised in periodic
        // telemetry rather than a discovery reply. Listen once before giving up.
        if (mode == FccMode.NEW_FW && !discovered.routed && !DumlTransport.learnedRoutes.hasLearnedRoutes()) {
            transport.learnPassively(1500)
            if (DumlTransport.learnedRoutes.hasLearnedRoutes()) {
                log("Route table learned from passive telemetry")
                discovered = transport.discoverFccRouting(model, ::log, wirelessOnly)
            }
        }
        check(!wirelessOnly || discovered.wirelessOnly) { "Wireless route lost. Check the aircraft link and retry. Nothing sent." }
        val routerOk = transport.isRouterReachable()
        val preferred = discovered.forMode(mode, model,
            wlmAvailable = mode != FccMode.AUTO && (discovered.datagram || routerOk))
        val routing = if (preferred.datagram && !routerOk) preferred.fallbackToTcp() else preferred
        val path = when {
            routing.routed -> FccPath.ROUTED
            routing.compact -> FccPath.COMPACT
            else -> FccPath.LEGACY
        }
        if (path != FccPath.LEGACY && FccKeepaliveService.isRunningFlagSet(app)) stopKeepalive()
        val description = routing.describe()
        update { copy(fccPath = path, appliedVia = description) }
        log("$description · discovery ${android.os.SystemClock.elapsedRealtime() - started} ms")
        // New FW uses the 21-frame profile once component routes are known and
        // falls back to the 5-frame profile when no route was learned.
        val hasRoutes = discovered.routed || DumlTransport.learnedRoutes.hasLearnedRoutes()
        val compact = routing.compact || (mode == FccMode.NEW_FW && !hasRoutes)
        return Profiles.load(app, if (compact) "fcc_compact.json" else "fcc.json", routing)
    }

    private fun applyRegion(requested: Region, mode: FccMode = FccMode.AUTO): RegionApplier.Result {
        val profile = if (requested == Region.CE) Profiles.load(app, "ce_restore.json") else fccProfile(mode)
        val started = android.os.SystemClock.elapsedRealtime()
        val sending = "Sending ${profile.frames.size} frames × ${profile.rounds} rounds ($requested)"
        log("$sending · frame ${profile.interFrameDelay} ms · round ${profile.interRoundDelay} ms")
        update { copy(message = sending) }
        val services = ControllerServices(_state.value.controllerModel)
        services.begin()
        val result = try {
            RegionApplier(transport).apply(
                profile, requested,
                onProgress = { progress ->
                    update { copy(busyProgress = progress, message = if (progress == 1f) "Reading radio region…" else sending) }
                },
                onWritesDone = { services.end() }
            )
        } finally {
            services.end()
        }
        val summary = if (profile.routing.datagram) {
            "Wireless write: ${result.report.acks.size} attempted, ${result.report.count(AckStatus.WRITE_FAILED)} failed"
        } else result.report.summary()
        update { copy(lastAckSummary = summary) }
        log("$summary · ${android.os.SystemClock.elapsedRealtime() - started} ms")
        val failures = result.report.acks.filter { it.status == AckStatus.WRITE_FAILED || it.status == AckStatus.ACK_ERROR }
        if (failures.isNotEmpty()) {
            log(failures.joinToString(limit = 6) {
                "R${it.round + 1} #${it.index + 1} %02x:%02x→%02x ".format(it.cmdSet, it.cmdId, it.dst) +
                    (it.retCode?.let { code -> "rejected %02x".format(code) } ?: "write failed")
            })
        }
        log("Region readback: ${result.readback ?: "no response"}")
        return result
    }

    /** Publishes the final state for a region switch. */
    private fun publishApplyResult(result: RegionApplier.Result, restored: Boolean = false) {
        val outcome = result.verdict.outcome
        val target = if (restored) "CE" else "FCC"
        val message = when (outcome) {
            ApplyOutcome.VERIFIED -> "$target mode active — ${result.verdict.detail}"
            ApplyOutcome.SENT -> "$target frames sent — ${result.verdict.detail}"
            ApplyOutcome.MISMATCH -> "$target frames sent, but ${result.verdict.detail}"
            ApplyOutcome.FAILED -> "$target switch failed — ${result.verdict.detail}"
        } + if (restored && outcome != ApplyOutcome.FAILED) {
            ". If DJI Fly still shows FCC, restart the aircraft and the controller."
        } else {
            ""
        }
        update {
            copy(
                status = if (!restored && outcome == ApplyOutcome.VERIFIED) "fcc_enabled" else "connected",
                message = message,
                isFccEnabled = !restored && outcome != ApplyOutcome.FAILED,
                isBusy = false,
                busyProgress = if (outcome == ApplyOutcome.FAILED) 0f else 1f,
                isConnected = true,
                fccOutcome = outcome.name.lowercase(),
                fccDetail = result.verdict.detail,
                regionReadback = result.readback.orEmpty(),
                appliedVia = if (restored) "CE restore · TCP" else appliedVia
            )
        }
        log(message)
    }

    // --- FCC Keepalive ---

    /**
     * Starts a foreground service that re-applies the FCC profile every 2 seconds.
     * This prevents DJI Fly from resetting the radio back to CE mode when it
     * connects to the drone. The service runs independently of the Activity
     * lifecycle so it keeps working when the user switches to DJI Fly.
     */
    fun startKeepalive() {
        if (_state.value.fccPath != FccPath.LEGACY || _state.value.cellularSession ||
            _state.value.is4gBusy || _state.value.wirelessOnly) return
        if (_state.value.isKeepaliveRunning) {
            log("Keepalive already running")
            return
        }
        update { copy(isKeepaliveRunning = true) }
        FccKeepaliveService.start(app)
        log("Started FCC keepalive — re-applies the radio hold frames every ${FccKeepaliveService.TICK_MS / 1000}s")
    }

    /** Stops the keepalive foreground service. */
    fun stopKeepalive() {
        FccKeepaliveService.stop(app)
        update { copy(isKeepaliveRunning = false) }
        log("FCC keepalive stopped")
    }

    // --- Launch DJI Fly ---

    /**
     * Launches the DJI Fly app (dji.go.v5) so the user can continue flying
     * with FCC mode active. The keepalive service keeps re-applying FCC in the
     * background while DJI Fly runs.
     */
    fun launchDjiFly() {
        val pm = app.packageManager
        // Try the standard launch intent first
        var intent = pm.getLaunchIntentForPackage("dji.go.v5")
        if (intent != null) {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(intent)
                log("Launched DJI Fly")
                return
            } catch (_: Exception) {}
        }

        // Fallback: try explicit component — DJI Fly's main activity
        for (activityName in listOf(
            "dji.pilot2.lite.LauncherActivity",
            "dji.go.v5.MainActivity",
            "dji.pilot2.lite.LiteLauncherActivity",
            "dji.go.v5.SplashActivity"
        )) {
            val explicitIntent = android.content.Intent().apply {
                component = android.content.ComponentName("dji.go.v5", activityName)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                app.startActivity(explicitIntent)
                log("Launched DJI Fly")
                return
            } catch (_: Exception) {}
        }

        // Fallback 2: try dji.go.v4
        intent = pm.getLaunchIntentForPackage("dji.go.v4")
        if (intent != null) {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(intent)
                log("Launched DJI Go 4")
                return
            } catch (_: Exception) {}
        }

        log("DJI Fly not installed or cannot launch on this controller")
    }

    // --- 4G ---

    fun check4gLink(monitor: Boolean = false) {
        if (_state.value.is4gBusy) return
        val token = HardwareLock.tryBeginToken(silent = monitor) ?: return
        if (!monitor) update { copy(is4gBusy = true) }
        runOnIO {
            try {
                val text = ApplyPolicy.describeLinkMode(WlmProbe.read())
                val changed = _state.value.fourGLinkMode != text
                update { copy(fourGLinkMode = text, fourGMessage = if (changed || !monitor) "" else fourGMessage) }
                if (!monitor || changed) log("4G link: $text")
            } finally {
                if (!monitor) update { copy(is4gBusy = false) }
                HardwareLock.end(token)
            }
        }
    }

    fun change4g(serial: String, enable: Boolean) {
        val state = _state.value
        val owner = prefs.getString("cellular_aircraft", null)
        val error = when {
            !state.isConnected -> "Connect first."
            state.autoFcc || FccKeepaliveService.isRunningFlagSet(app) -> "Turn off Auto-FCC and Keepalive first."
            !CellularSession.validSerial(serial) -> "Enter the full 20-character serial."
            enable && owner != null && owner != serial -> "Use the aircraft serial that started this session."
            else -> null
        }
        if (error != null) {
            update { copy(fourGMessage = error) }
            return
        }
        if (!beginHardwareOp()) {
            update { copy(fourGMessage = "Radio busy. Wait a moment and retry.") }
            return
        }
        val action = if (enable) "on" else "off"
        update { copy(is4gBusy = true, fourGMessage = "Checking 4G prerequisites…", fourGLinkMode = "") }
        log("4G $action requested")
        runOnIO {
            try {
                val session = CellularSession(ControllerCellularLink(transport, _state.value.controllerModel), holdFcc = { hold ->
                    if (hold && owner == serial) return@CellularSession
                    val edit = prefs.edit()
                    if (hold) edit.putString("cellular_aircraft", serial) else edit.remove("cellular_aircraft")
                    check(edit.commit()) { "Cannot save 4G session state" }
                    update { copy(cellularSession = hold, isFccEnabled = false, fccOutcome = "",
                        fccDetail = "", regionReadback = "", appliedVia = "", lastAckSummary = "",
                        status = "connected", fourGMessage = "Changing 4G link…") }
                })
                val services = ControllerServices(_state.value.controllerModel)
                services.begin()
                val result = try {
                    session.change(serial, enable)
                } finally {
                    services.end()
                }
                val text = ApplyPolicy.describeLinkMode(result.mode)
                var message = result.message
                if (!enable && result.requestSent) {
                    delay(600)
                    val ceServices = ControllerServices(_state.value.controllerModel)
                    ceServices.begin()
                    val restored = try { session.restoreCe() } finally { ceServices.end() }
                    message = if (restored) "$message CE region restored." else "$message CE restore did not confirm."
                    log(if (restored) "4G off: CE region restored" else "4G off: CE restore did not confirm")
                }
                update { copy(fourGLinkMode = text, fourGMessage = message) }
                log("4G $action: $text · $message")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                update { copy(fourGMessage = "Session storage failed. Check the link and region before flight.") }
                log("4G $action: cannot save session")
            } finally {
                update { copy(is4gBusy = false) }
                endHardwareOp()
            }
        }
    }

    // --- LED ---

    /**
     * Turns the aircraft arm LEDs on or off.
     * Uses port 40007 (different from the standard 40009 DUML port).
     * Requires DJI Fly running with the aircraft connected.
     *
     * Sends the LED command in 2 bursts of 5 writes each (10 total), with
     * 100ms between writes — the repeats cover a dropped frame on a busy link.
     *
     * **Does NOT hold HardwareLock.** The LED command targets port 40007
     * (camera/LED subsystem) while the FCC keepalive targets port 40009
     * (radio subsystem). They use different ports and different subsystems,
     * so they can run concurrently without conflict. Holding the lock during
     * the LED command would block the keepalive for ~1.5s, creating a gap
     * where DJI Fly could reset the radio to CE. By not holding the lock,
     * the keepalive continues re-applying FCC throughout the LED command.
     * Only the [isLedBusy] UI flag prevents double-taps.
     *
     * @param on true for LED ON, false for LED OFF
     */
    fun setLed(on: Boolean) {
        if (_state.value.isLedBusy) {
            log("LED busy — please wait.")
            return
        }
        update { copy(isLedBusy = true, ledStatus = if (on) "Turning LEDs on..." else "Turning LEDs off...") }
        log(if (on) "Turning LEDs on..." else "Turning LEDs off...")

        runOnIO {
            try {
                val fileName = if (on) "led_on.json" else "led_off.json"
                val profile = Profiles.load(app, fileName)
                log("Loaded LED profile: ${profile.frames.size} frames (port ${profile.port})")

                // Separate transport instance — the LED command on port 40007
                // must not share state with the FCC transport on port 40009.
                val ledTransport = DumlTransport()

                var anySuccess = false

                // 2 connection bursts × 5 writes each = 10 total sends, with
                // 100ms between writes and 100ms between bursts, so one dropped
                // frame does not fail the command.
                for (attempt in 0 until 2) {
                    if (attempt > 0) delay(100)

                    val success = ledTransport.sendFrames(
                        frames = profile.frames,
                        rounds = 5,
                        interFrameDelayMs = 100,
                        interRoundDelayMs = 0,
                        readWindowMs = 100,
                        port = profile.port,
                        routeFrames = true
                    )

                    if (success) anySuccess = true
                }

                if (anySuccess) {
                    update { copy(isLedBusy = false, ledStatus = if (on) "ON" else "OFF") }
                    log(if (on) "LEDs turned on" else "LEDs turned off")
                } else {
                    update { copy(isLedBusy = false, ledStatus = "Failed — is DJI Fly running?") }
                    log("LED command failed — make sure DJI Fly is running with aircraft connected")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("LED error: ${e.message}")
                update { copy(isLedBusy = false, ledStatus = "Error: ${e.message}") }
            }
        }
    }

    // --- Device Info ---

    /**
     * Queries the controller for hardware version, bootloader version, and
     * firmware version via the GENERAL VersionInquiry command
     * (cmd_set=0, cmd_id=1). Uses sendAndReceive to capture the response.
     */
    fun queryDeviceInfo() {
        if (!isControllerReachable()) return
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }

        update { copy(isQueryingInfo = true) }
        log("Querying device info...")

        runOnIO {
            try {
                val profile = Profiles.load(app, "device_info.json")
                if (profile.frames.isEmpty()) {
                    update { copy(isQueryingInfo = false, deviceInfo = "device_info.json is empty") }
                    log("Device info: profile has no frames")
                    return@runOnIO
                }
                val frame = profile.frames.first()

                val response = transport.sendAndReceive(frame, profile.readWindowMs)

                if (response == null || response.isEmpty()) {
                    update { copy(isQueryingInfo = false, deviceInfo = "No response from controller") }
                    log("Device info: no response")
                    return@runOnIO
                }
                val info = formatVersionResponse(response)
                val firmware = firmwareVersionFrom(response)
                if (firmware != null) {
                    update { copy(aircraftFirmware = firmware) }
                }
                update { copy(isQueryingInfo = false, deviceInfo = info) }
                log("Device info received: ${response.size} bytes")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Device info error: ${e.message}")
                update { copy(isQueryingInfo = false, deviceInfo = "Error: ${e.message}") }
            } finally {
                endHardwareOp()
            }
        }
    }

    // --- FCC diagnostic ---

    /**
     * Runs one round of the FCC profile with a long ACK window and records,
     * per frame, whether the target answered and with which result code.
     * Also queries controller / aircraft versions so a report from a 0800
     * aircraft can be compared with one from a 0900 aircraft.
     *
     * This writes one round. Replace any previous verification with the new
     * measurement, but never start a background hold from a diagnostic.
     */
    fun runFccDiagnostic() {
        if (!isControllerReachable() || _state.value.cellularSession) return
        if (!beginHardwareOp()) {
            log("Hardware busy — stop the keepalive or wait for the current operation, then retry the diagnostic.")
            return
        }
        update { copy(isRunningDiagnostic = true, diagnosticReport = "") }
        log("Running FCC diagnostic...")

        runOnIO {
            try {
                val profile = fccProfile(_state.value.fccMode)
                val routing = profile.routing
                val builder = DumlBuilder()
                // Read-only version inquiries (GENERAL 0x00/0x01).
                // dst 0 = controller, 3 = aircraft flight controller, 9 = aircraft-side radio.
                val versions = listOf(0 to "Controller", 3 to "Aircraft FC", 9 to "Aircraft radio").map { (dst, label) ->
                    val frame = builder.buildFrame(
                        DumlFrame(sender = 130, cmdType = 32, cmdSet = 0, cmdId = 1, dst = dst, payload = ByteArray(0))
                    )
                    val payload = transport.queryRadio(frame, 500, routing)
                    label to if (payload == null || payload.isEmpty()) "no response"
                    else firmwareVersionFrom(payload)?.let { "Firmware: $it" } ?: "Incomplete version reply"
                }
                val aircraftFirmwareFromDiagnostic = versions.firstOrNull { it.first == "Aircraft FC" }
                    ?.second
                    ?.substringAfter("Firmware: ", "")
                    ?.substringBefore(" |")
                    ?.trim()
                    .orEmpty()
                if (aircraftFirmwareFromDiagnostic.isNotEmpty()) {
                    update { copy(aircraftFirmware = aircraftFirmwareFromDiagnostic) }
                }
                val regionBefore = transport.readRegion(routing = routing)
                val linkMode = ApplyPolicy.describeLinkMode(WlmProbe.read())

                val report = transport.sendFramesDetailed(
                    datagram = routing.datagram,
                    frames = profile.frames,
                    rounds = 1,
                    interFrameDelayMs = profile.interFrameDelay,
                    readWindowMs = DIAGNOSTIC_ACK_WINDOW_MS,
                    port = profile.port,
                    waitForAck = true,
                    routeFrames = true
                )

                val regionAfter = transport.readRegion(routing = routing)
                val acked = report.count(AckStatus.ACK_OK)
                val rejected = report.count(AckStatus.ACK_ERROR)
                val verdict = ApplyPolicy.decide(Region.FCC, report.allWritesOk, acked, rejected, regionAfter)
                update { copy(lastAckSummary = report.summary()) }
                publishApplyResult(RegionApplier.Result(report.allWritesOk, acked, rejected, regionAfter, verdict, report))

                val text = DiagnosticReport.format(
                    appVersion = APP_VERSION,
                    controllerModel = _state.value.controllerModel,
                    port = transport.getDetectedPort(),
                    aircraftSerial = _state.value.aircraftSerial,
                    timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
                    versions = versions + listOf(
                        "FCC path" to routing.describe(),
                        "Region readback" to "${regionBefore ?: "no response"} → ${regionAfter ?: "no response"}",
                        "4G link mode" to linkMode
                    ),
                    report = report
                )
                update { copy(isRunningDiagnostic = false, diagnosticReport = text) }
                log("FCC diagnostic done — ${report.summary()}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("FCC diagnostic error: ${e.message}")
                update { copy(isRunningDiagnostic = false, diagnosticReport = "Error: ${e.message}") }
            } finally {
                endHardwareOp()
            }
        }
    }

    fun probeSerial() {
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }
        log("Reading aircraft serial...")
        update { copy(isProbingSerial = true) }
        runOnIO {
            try {
                // Active query first (fast, deterministic when the aircraft is
                // linked), then a longer passive telemetry listen as a fallback.
                var serial = transport.probeSerialActive(600)
                if (serial.isEmpty()) {
                    log("No reply to the serial query (tried aircraft FC and controller radio) — listening for telemetry (up to 5s)...")
                    serial = transport.probeSerial(5000)
                }
                if (serial.isNotEmpty()) {
                    update { copy(aircraftSerial = serial) }
                    prefs.edit().putString("aircraft_serial", serial).apply()
                    log("Aircraft serial: ${DiagnosticReport.maskSerial(serial)} (cached)")
                } else {
                    log("Aircraft S/N not detected (active query + 5s passive listen). Power on and link the aircraft with the live view up, or enter the serial manually.")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Serial probe error: ${e.message}")
            } finally {
                update { copy(isProbingSerial = false) }
                endHardwareOp()
            }
        }
    }

    // --- Updates ---

    fun checkForUpdates(force: Boolean = false) {
        // Rate-limit: don't hit GitHub API more than once per hour.
        // Unauthenticated limit is 60 requests/hour per IP.
        // The timestamp is saved ONLY on success — a failed check does NOT
        // consume the rate-limit window, so the user can retry immediately.
        val lastCheck = prefs.getLong("last_update_check", 0)
        val now = System.currentTimeMillis()
        // Only skip when this process already holds the result: after a
        // relaunch the ViewModel is new and has nothing to show, and skipping
        // would display "Could not check for updates" instead of the update.
        if (!force && _state.value.updateInfo != null && lastCheck > 0 && now - lastCheck in 0 until 60 * 60 * 1000) {
            update { copy(isCheckingUpdate = false, updateChecked = true) }
            return
        }
        update { copy(isCheckingUpdate = true) }
        log("Checking for updates...")

        runOnIO {
            val info = UpdateChecker.fetchLatest()
            if (info == null) {
                // Don't save lastCheck on failure — let the user retry immediately.
                update { copy(isCheckingUpdate = false, updateChecked = true) }
                log("Update check failed — ${UpdateChecker.lastError.ifEmpty { "GitHub unreachable" }}. Tap Retry to try again.")
                return@runOnIO
            }

            // Save the timestamp only on success.
            prefs.edit().putLong("last_update_check", System.currentTimeMillis()).apply()

            val isNewer = info.isNewerThan(APP_VERSION)
            update {
                copy(
                    updateInfo = info,
                    isCheckingUpdate = false,
                    updateChecked = true,
                    updateAvailable = isNewer
                )
            }
            if (isNewer) {
                log("Update available: v${info.version}")
            } else {
                log("App is up to date (v$APP_VERSION)")
            }
        }
    }

    private var downloadedApk: java.io.File? = null
    private var downloadedApkVersion: String? = null

    /**
     * Checks if the app can install packages. If not, opens the system
     * Settings page for "Install unknown apps" so the user can grant it.
     * Returns true if permission is already granted (proceed with download),
     * false if we opened Settings (user needs to grant, then tap Download again).
     */
    fun ensureInstallPermission(): Boolean {
        val pm = app.packageManager
        if (android.os.Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
            log("Install permission needed — opening Settings. Grant 'Install unknown apps' for FreeFCC, then tap Download again.")
            val settingsIntent = android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
            ).apply {
                data = android.net.Uri.parse("package:${app.packageName}")
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            try {
                app.startActivity(settingsIntent)
            } catch (_: Exception) {
                log("Settings page not available — you may need to install updates via SD card + FileManager.")
            }
            return false
        }
        return true
    }

    fun downloadUpdate() {
        val info = _state.value.updateInfo ?: return
        if (_state.value.isDownloadingUpdate) return
        // The install permission is requested at install time, not here: on
        // controllers that hide the "Install unknown apps" page, gating the
        // download on it meant the update could never even be downloaded.
        update { copy(isDownloadingUpdate = true, updateDownloadProgress = 0f, isUpdateDownloaded = false) }
        log("Downloading update v${info.version}...")

        runOnIO {
            var lastShown = -1
            val file = UpdateChecker.downloadApk(app, info) { progress ->
                // One UI update per percent, not one per 8 KB chunk.
                val pct = (progress * 100).toInt()
                if (pct != lastShown) {
                    lastShown = pct
                    update { copy(updateDownloadProgress = progress) }
                }
            }

            if (file == null) {
                update { copy(isDownloadingUpdate = false, updateDownloadProgress = 0f) }
                log("Update download failed — ${UpdateChecker.lastError.ifEmpty { "check the controller's Wi-Fi connection" }}.")
                return@runOnIO
            }

            downloadedApk = file
            downloadedApkVersion = info.version
            update { copy(isDownloadingUpdate = false, updateDownloadProgress = 1f, isUpdateDownloaded = true) }
            log("Update downloaded — tap Install to apply")
        }
    }

    /** Re-downloads the update after a failed install. Resets the downloaded state first. */
    fun reDownloadUpdate() {
        if (_state.value.isDownloadingUpdate) return
        downloadedApk = null
        downloadedApkVersion = null
        update { copy(isUpdateDownloaded = false) }
        downloadUpdate()
    }

    fun installUpdate() {
        val file = downloadedApk ?: run {
            log("No downloaded APK found — download first")
            return
        }
        val offeredVersion = _state.value.updateInfo?.version
        if (offeredVersion != null && downloadedApkVersion != null && downloadedApkVersion != offeredVersion) {
            // A newer release was found after this APK was downloaded.
            // Installing the old file would silently downgrade the update path.
            log("Downloaded APK is v$downloadedApkVersion, but v$offeredVersion is offered — download again")
            downloadedApk = null
            downloadedApkVersion = null
            update { copy(isUpdateDownloaded = false) }
            return
        }
        if (!file.exists()) {
            log("Downloaded APK file missing — download again")
            downloadedApk = null
            update { copy(isUpdateDownloaded = false) }
            return
        }
        update { copy(isBusy = true, message = "Preparing install...") }
        runOnIO {
            try {
                val pm = app.packageManager

                // Check 1: does this app have permission to install packages?
                // On Android 8+ the user must grant "Install unknown apps"
                // per-app. The RC2 may hide this Settings page — if so, the
                // user needs to install via SD card + FileManager instead.
                // Without "Install unknown apps" the system installer shows its
                // own prompt with a Settings shortcut, so launch it anyway rather
                // than stopping here (some controllers hide that Settings page).
                if (android.os.Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
                    log("FreeFCC does not have 'Install unknown apps' yet — the installer will ask for it. If it cannot, install the APK from an SD card with a file manager.")
                }

                // Copy the APK to a location the installer can access.
                // The RC2's package installer may not handle content:// URIs
                // from app-private cacheDir (a known Android issue). Copying
                // to the app-specific external directory is more reliable.
                val externalDir = app.getExternalFilesDir(null)
                val extFile = externalDir?.let { java.io.File(it, "updates/freefcc_update.apk") }
                val installFile = if (extFile != null) {
                    try {
                        extFile.parentFile?.mkdirs()
                        file.copyTo(extFile, overwrite = true)
                        extFile
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("Could not copy APK to external storage: ${e.message}")
                        file
                    }
                } else {
                    log("External files directory unavailable — using the downloaded cache file.")
                    file
                }

                val uri = androidx.core.content.FileProvider.getUriForFile(
                    app, "${app.packageName}.fileprovider", installFile
                )
                val viewIntent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                }

                // Check 2: does a package installer actually exist?
                if (viewIntent.resolveActivity(pm) == null) {
                    log("No package installer found. Sideload 01_PackageInstaller from the SD card, reboot, then retry.")
                    update { copy(isBusy = false, message = "No installer. Sideload 01_PackageInstaller from SD card, reboot, retry.") }
                    return@runOnIO
                }

                // Grant URI permission to all resolved installer activities —
                // some OEM forks don't honor FLAG_GRANT_READ_URI_PERMISSION
                // alone for the staging step.
                val targets = pm.queryIntentActivities(viewIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                for (info in targets) {
                    app.grantUriPermission(
                        info.activityInfo.packageName, uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }

                try {
                    app.startActivity(viewIntent)
                    log("Launching installer...")
                    update { copy(isBusy = false, message = "Installer launched — follow the on-screen prompts.") }
                } catch (e: android.content.ActivityNotFoundException) {
                    log("No package installer on this device. Install via SD card + FileManager.")
                    update { copy(isBusy = false, message = "No installer. Install via SD card + FileManager.") }
                } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                    log("Install failed: ${e.message}")
                    update { copy(isBusy = false, message = "Install failed: ${e.message}") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Install error: ${e.message}")
                update { copy(isBusy = false, message = "Install error: ${e.message}") }
            }
        }
    }

    // --- Helpers ---

    /** Returns true if the controller is connected, logs a hint if not. */
    private fun isControllerReachable(): Boolean {
        if (_state.value.isConnected) return true
        log("Connect to the controller first")
        return false
    }

    /**
     * Parses a DUML VersionInquiry response payload into a human-readable string.
     *
     * Response layout (from dji-firmware-tools DJIPayload_General_VersionInquiryRe):
     *   byte  0-1    unknown
     *   bytes 2-17   hardware version (16-char ASCII string)
     *   bytes 18-21  bootloader version (uint32 LE)
     *   bytes 22-25  firmware version (uint32 LE)
     */
    private fun formatVersionResponse(payload: ByteArray): String {
        val lines = mutableListOf<String>()

        if (payload.size >= 18) {
            val hwVersion = String(payload, 2, 16, Charsets.US_ASCII).trimEnd('\u0000')
            lines.add("Hardware: $hwVersion")
        }

        if (payload.size >= 22) {
            val ldrVersion = readUInt32LE(payload, 18)
            lines.add("Bootloader: ${formatVersion(ldrVersion)}")
        }

        if (payload.size >= 26) {
            val appVersion = readUInt32LE(payload, 22)
            lines.add("Firmware: ${formatVersion(appVersion)}")
        }

        lines.add("")
        lines.add("Raw payload (${payload.size} bytes):")
        lines.add(payload.joinToString(" ") { "%02x".format(it) })

        return lines.joinToString("\n")
    }

    /** Reads a 32-bit little-endian unsigned integer from a byte array. */
    private fun readUInt32LE(data: ByteArray, offset: Int): Long {
        return ((data[offset].toLong() and 0xFF)) or
               ((data[offset + 1].toLong() and 0xFF) shl 8) or
               ((data[offset + 2].toLong() and 0xFF) shl 16) or
               ((data[offset + 3].toLong() and 0xFF) shl 24)
    }

    /**
     * Formats a DJI firmware version uint32 the way DJI prints it:
     * AA.BB.CCDD, e.g. 0x01000900 -> "01.00.0900".
     */
    private fun formatVersion(version: Long): String =
        DiagnosticReport.formatDjiVersion(version)

    /** Extracts the normalized firmware version from a VersionInquiry payload. */
    private fun firmwareVersionFrom(payload: ByteArray): String? =
        if (payload.size >= 26) formatVersion(readUInt32LE(payload, 22)) else null

    /** Atomically updates the state via a copy() block. */
    private fun update(block: AppState.() -> AppState) {
        _state.update { it.block() }
    }

    /** In-memory only. Keep enough context for several consecutive attempts. */
    private fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val entry = "[$time] $message"
        update {
            copy(logMessages = buildList(minOf(120, logMessages.size + 1)) {
                add(entry)
                addAll(if (logMessages.size < 120) logMessages else logMessages.subList(0, 119))
            })
        }
    }

    /**
     * Launches a coroutine on Dispatchers.IO for network operations.
     *
     * ATOMIC start: callers often take [HardwareLock] *before* calling this and
     * release it in the block's finally. With the default start, a coroutine
     * cancelled before it begins (screen closed in that instant) never runs
     * its block, so the lock would stay held and the keepalive could never
     * write again until the process died.
     */
    private fun runOnIO(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) { block() }
    }
}
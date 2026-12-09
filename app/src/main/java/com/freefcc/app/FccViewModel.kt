package com.freefcc.app

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    val deepFallback: Boolean = true,
    // 4G: last link-mode reading from the radio
    val fourGLinkMode: String = "",
    val aircraftFirmware: String = "",
    val aircraftModelHint: String = ""
)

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
        const val APP_VERSION = "1.6.0"

        /**
         * Aircraft model codes *hinted* to support the DJI Cellular Dongle 2 / 4G.
         *
         * This is ADVISORY ONLY — it is not a hard gate. Two reasons:
         *  1. It cannot be applied reliably. probeSerial() usually returns the
         *     full 1581… factory serial, which does not contain a W[AM]xxx model
         *     code at all, so there is nothing here to match against.
         *  2. The codes themselves are uncertain. Public sources disagree on what
         *     wa233/wa234 map to, and DJI ships the Cellular Dongle 2 for the
         *     Mini 4 Pro (wa140) with a mounting kit — contrary to the old
         *     assumption that the Mini series has no cellular option.
         *     Source: DJI Cellular Dongle 2 listed compatibility — Air 3,
         *     Air 3S, Mini 4 Pro, Matrice 4T, Matrice 4E.
         *
         * The authoritative "can this aircraft do 4G" signal is
         * DumlTransport.is4gDonglePresent(): if the /duss/mb/0x205 socket is
         * connectable, a cellular module is attached. That is what actually
         * gates activation. This set only lets us log a helpful note.
         */
        private val MODELS_WITH_4G = setOf("wa341", "wa233", "wa234", "wm630", "wa140")

        /** How long the diagnostic waits for each frame's ACK. */
        private const val DIAGNOSTIC_ACK_WINDOW_MS = 400
    }

    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    private val transport = DumlTransport()
    private val prefs = app.getSharedPreferences("freefcc", Context.MODE_PRIVATE)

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
            log(if (DumlTransport.isValidSerial(s)) "Manual serial set: $s" else "Manual serial set: $s (note: unusual format)")
        }
    }

    /** Claims the shared hardware lock for one operation. Returns false if another (including the keepalive service) is already running. */
    private fun beginHardwareOp(): Boolean = HardwareLock.tryBegin()

    /** Releases the shared hardware lock. Must run in a finally block covering every exit path. */
    private fun endHardwareOp() = HardwareLock.end()

    fun init() {
        val model = try { Build.DEVICE } catch (_: Exception) { "unknown" }
        val autoEnabled = prefs.getBoolean("auto_fcc", false)
        val deepFallback = prefs.getBoolean("deep_fallback", true)
        // Sync the keepalive toggle with the persistent flag so the UI is
        // correct after a process restart (e.g. low-memory kill + sticky restart).
        val keepaliveRunning = FccKeepaliveService.isRunningFlagSet(app)
        update { copy(controllerModel = model, status = "disconnected", autoFcc = autoEnabled, isKeepaliveRunning = keepaliveRunning, deepFallback = deepFallback) }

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
    /** Toggles whether an unverified region switch escalates to the full frame set. */
    fun setDeepFallback(enabled: Boolean) {
        prefs.edit().putBoolean("deep_fallback", enabled).apply()
        update { copy(deepFallback = enabled) }
        log(if (enabled) "Full frame set will be sent when the region switch cannot be confirmed" else "Full frame set fallback disabled — only the short region switch is sent")
    }

    fun toggleAutoFcc() {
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
            // Wait briefly for an in-flight tick rather than aborting: a 2 s
            // keepalive tick would otherwise make auto-FCC flaky on relaunch.
            if (!HardwareLock.tryBeginWithin(2500)) {
                log("Auto-FCC skipped — another hardware operation is already running")
                return@runOnIO
            }
            try {
                // Wait a moment for the UI to render
                delay(1000)

                // Try to connect — scans all known ports
                update { copy(status = "connecting", message = "Auto-connecting...") }
                if (!transport.connect()) {
                    log("Auto-FCC: controller not found — is the drone powered on?")
                    update { copy(status = "disconnected", message = "Controller not found. Auto-FCC will retry when you tap Connect.") }
                    return@runOnIO
                }

                log("Auto-FCC: controller connected")
                val detectedPort = transport.getDetectedPort()
                if (detectedPort > 0) {
                    log("DUML port detected: $detectedPort")
                }
                val serial = transport.probeSerial(1500)
                if (serial.isNotEmpty()) {
                    prefs.edit().putString("aircraft_serial", serial).apply()
                }
                update {
                    copy(
                        status = "connected",
                        isConnected = true,
                        aircraftSerial = serial,
                        message = "Connected. Auto-applying FCC..."
                    )
                }
                if (serial.isNotEmpty()) log("Aircraft serial: $serial")

                // Apply FCC
                delay(500)
                update { copy(status = "applying", isBusy = true, busyProgress = 0f, message = "Applying FCC mode...") }
                log("Auto-FCC: applying FCC mode...")

                val result = applyRegion(Region.FCC, allowDeep = _state.value.deepFallback)
                publishApplyResult(result)

                if (result.effective.verdict.outcome != ApplyOutcome.FAILED) {
                    delay(500)
                    update { copy(isKeepaliveRunning = true) }
                    FccKeepaliveService.start(app)
                    log("Auto-FCC: keepalive started")

                    delay(500)
                    update { copy(message = "FCC set. Launching DJI Fly...") }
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
                if (transport.connect()) {
                    log("Controller connected")
                    val detectedPort = transport.getDetectedPort()
                    if (detectedPort > 0) {
                        log("DUML port detected: $detectedPort")
                    }
                    // Fast passive probe only at connect; the full probe runs on
                    // demand (Read Serial, Info) so Connect stays quick.
                    val serial = transport.probeSerial(1500)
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
                            aircraftSerial = shownSerial
                        )
                    }
                    if (serial.isNotEmpty()) log("Aircraft serial: $serial")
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
            } finally {
                endHardwareOp()
            }
        }
    }

    // --- FCC ---

    /**
     * Switches the radio to the FCC region descriptor.
     *
     * The short region switch runs first: five frames that write the region
     * and nothing else. When the radio cannot confirm the result, the full
     * frame set is sent as a fallback (unless the user turned that off), which
     * is what older builds sent unconditionally.
     */
    fun enableFcc() {
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }
        update { copy(status = "applying", isBusy = true, busyProgress = 0f, message = "Switching to FCC...") }
        log("Switching region to FCC...")

        runOnIO {
            try {
                val result = applyRegion(Region.FCC, allowDeep = _state.value.deepFallback)
                publishApplyResult(result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("FCC apply error: ${e.message}")
                update { copy(status = "connected", message = "FCC apply error: ${e.message}", isBusy = false, busyProgress = 0f, fccOutcome = "failed") }
            } finally {
                endHardwareOp()
            }
        }
    }

    /** Restores the CE (Europe) region descriptor. */
    fun disableFcc() {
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
                val result = applyRegion(Region.CE, allowDeep = false)
                publishApplyResult(result, restored = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("CE restore error: ${e.message}")
                update { copy(status = "connected", message = "CE restore error: ${e.message}", isBusy = false, fccOutcome = "failed") }
            } finally {
                endHardwareOp()
            }
        }
    }

    /**
     * One region switch plus its verification.
     *
     * @param requested   region to write
     * @param allowDeep   try the full frame set when the short one does not verify
     */
    private fun applyRegion(requested: Region, allowDeep: Boolean): ApplyProgress {
        val quickName = if (requested == Region.CE) "ce_restore.json" else "fcc.json"
        val applier = RegionApplier(transport, _state.value.controllerModel)
        val quick = Profiles.load(app, quickName)
        val aircraftHint = currentAircraftHint()
        val aircraftFirmware = queryFirmware(dst = 3) ?: _state.value.aircraftFirmware
        if (aircraftFirmware.isNotEmpty()) {
            update {
                copy(
                    aircraftFirmware = aircraftFirmware,
                    aircraftModelHint = aircraftHint
                )
            }
        }
        if (FirmwarePolicy.isNewerCommandExchange(aircraftHint, aircraftFirmware)) {
            log(FirmwarePolicy.newerFirmwareMessage(aircraftHint, aircraftFirmware))
        }

        log("Writing region: ${quick.frames.size} frames × ${quick.rounds} rounds (${quickName})")
        val quickResult = applier.apply(quick, requested) { progress -> update { copy(busyProgress = progress * if (allowDeep) 0.6f else 1f) } }
        logApplyStep("short switch", quickResult)

        val shouldDeepFallback = FirmwarePolicy.shouldRetryAlternateTransport(
            aircraftText = aircraftHint,
            firmwareText = aircraftFirmware,
            firstWritesOk = quickResult.writesOk,
            firstReadback = quickResult.readback,
            firstAcked = quickResult.acked
        )
        if (
            quickResult.verdict.outcome == ApplyOutcome.VERIFIED ||
            !allowDeep ||
            requested == Region.CE ||
            !shouldDeepFallback
        ) {
            return ApplyProgress(quickResult, deep = null)
        }

        val deep = Profiles.load(app, "fcc_deep.json")
        log("Short switch not confirmed (${quickResult.verdict.detail}) — sending the full frame set")
        val deepResult = applier.apply(deep, requested) { progress ->
            update { copy(busyProgress = 0.6f + progress * 0.4f) }
        }
        logApplyStep("full frame set", deepResult)
        return ApplyProgress(quickResult, deepResult)
    }

    private data class ApplyProgress(val quick: RegionApplier.Result, val deep: RegionApplier.Result?) {
        /** The result the user is told about: the deepest attempt that verified, else the last one. */
        val effective: RegionApplier.Result
            get() = deep?.takeIf { it.verdict.outcome == ApplyOutcome.VERIFIED } ?: deep ?: quick
    }

    private fun logApplyStep(label: String, result: RegionApplier.Result) {
        val path = if (result.path == RegionApplier.Path.WLM) "wireless-link" else "DUML proxy"
        val ack = when {
            result.path == RegionApplier.Path.WLM -> "no acknowledgement channel"
            result.rejected > 0 -> "${result.rejected} rejected, ${result.acked} accepted"
            result.acked > 0 -> "${result.acked} accepted"
            else -> "no acknowledgement"
        }
        log("$label via $path — $ack; ${result.verdict.detail}")
    }

    /** Publishes the final state for a region switch. */
    private fun publishApplyResult(progress: ApplyProgress, restored: Boolean = false) {
        val effective = progress.effective
        val outcome = effective.verdict.outcome
        val path = if (effective.path == RegionApplier.Path.WLM) "wireless-link" else "DUML proxy"
        val summary = buildString {
            append(effective.verdict.detail)
            if (progress.deep != null && progress.deep !== effective) {
                append(" — full frame set: ")
                append(progress.deep.verdict.detail)
            }
        }
        val baseMessage = when (outcome) {
            ApplyOutcome.VERIFIED -> if (restored) "CE region restored — $summary" else summary
            ApplyOutcome.SENT -> "Region switch sent, not confirmed — $summary"
            ApplyOutcome.MISMATCH -> "Region not changed — $summary"
            ApplyOutcome.FAILED -> "Region switch failed — $summary"
        }
        val newerNote = if (
            outcome != ApplyOutcome.VERIFIED &&
            FirmwarePolicy.isNewerCommandExchange(
                _state.value.aircraftModelHint,
                _state.value.aircraftFirmware
            )
        ) {
            " " + FirmwarePolicy.newerFirmwareMessage(
                _state.value.aircraftModelHint,
                _state.value.aircraftFirmware
            )
        } else {
            ""
        }
        val message = baseMessage + newerNote
        update {
            copy(
                status = if (restored || outcome == ApplyOutcome.FAILED) "connected" else "fcc_enabled",
                message = message,
                isFccEnabled = !restored && outcome != ApplyOutcome.FAILED,
                isBusy = false,
                busyProgress = 1f,
                isConnected = true,
                fccOutcome = outcome.name.lowercase(),
                fccDetail = summary,
                regionReadback = effective.readback.orEmpty(),
                appliedVia = path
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
        if (_state.value.isKeepaliveRunning) {
            log("Keepalive already running")
            return
        }
        update { copy(isKeepaliveRunning = true) }
        FccKeepaliveService.start(app)
        log("Started FCC keepalive — re-applying every 2s to prevent CE reset")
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

    /**
     * Sends the 128-frame 4G activation profile.
     * The aircraft serial is embedded in each frame's payload at runtime.
     * 4G frames are sent via Unix domain socket (/duss/mb/0x205), not TCP.
     *
     * The socket does not respond, so this can only confirm the frames were
     * written — never confirm the aircraft actually activated 4G. There is
     * no "off" action: no send-only command exists to reliably deactivate it.
     *
     * Guards (fail fast on the common failure modes, but do not over-block):
     * 1. Aircraft serial must be present — it is embedded in every 4G payload.
     *    We do not reject on a specific length: the probe may return either the
     *    full 1581… factory serial or a short W[AM]xxx model code, and both are
     *    valid inputs to the profile builder.
     * 2. The 4G dongle must be present — this is the AUTHORITATIVE gate. If the
     *    abstract socket `/duss/mb/0x205` is not connectable, no cellular module
     *    is attached and no frame can succeed, so we stop before writing 128.
     * 3. Model code is only an advisory note. A full 1581… serial carries no
     *    model code to check, and the code list is not reliable enough to block
     *    on (DJI ships the Cellular Dongle 2 for the Mini 4 Pro too). If the
     *    dongle is attached, we proceed regardless of model.
     */
    fun send4gActivationFrames() = send4g(activate = true)

    /**
     * Sends the same 4G frames with the activation flag cleared, which is the
     * only off path this protocol offers. Whether the module honors it is
     * confirmed (or not) by the same link-mode read used for activation.
     */
    fun stop4gActivationFrames() = send4g(activate = false)

    private fun send4g(activate: Boolean) {
        if (!beginHardwareOp()) {
            log("Hardware busy — please wait for the current operation to finish.")
            return
        }
        update { copy(is4gBusy = true, busyProgress = 0f, fourGMessage = "") }
        log(if (activate) "Sending 4G activation frames..." else "Sending 4G deactivation frames...")

        runOnIO {
            try {
                val serial = getOrProbeSerial()

                // Guard 1: we need *some* serial to embed in the payload.
                if (serial.isEmpty()) {
                    update {
                        copy(is4gBusy = false, fourGMessage = "4G needs the aircraft connected. Power on the drone, link it, and tap Connect first.")
                    }
                    log("4G ${if (activate) "activation" else "deactivation"} failed — no aircraft serial detected; power on the drone and tap Connect first")
                    return@runOnIO
                }

                // Advisory only: pull a W[AM]xxx model code from anywhere in the
                // serial (a full 1581… serial won't contain one). Never blocks —
                // the dongle probe below is the real gate.
                val modelHint = Regex("[wW][aAmM][0-9]{3}").find(serial)?.value?.lowercase()
                if (modelHint != null && modelHint !in MODELS_WITH_4G) {
                    log("Note: model '$modelHint' isn't in the known-4G list, but a dongle check follows — trying anyway.")
                }

                // Guard 2 (authoritative): dongle pre-check. If the endpoint
                // isn't connectable, no cellular module is attached — stop
                // before writing 128 frames that cannot succeed.
                if (!transport.is4gDonglePresent()) {
                    update {
                        copy(is4gBusy = false, fourGMessage = "4G dongle not detected. Connect a DJI Cellular Dongle 2 to the aircraft (Mini 4 Pro also needs its 4G mounting kit) and try again.")
                    }
                    log("4G ${if (activate) "activation" else "deactivation"} aborted — /duss/mb/0x205 not connectable (no dongle?)")
                    return@runOnIO
                }

                val before = WlmProbe.read()
                log("Link mode before: ${ApplyPolicy.describeLinkMode(before)}")

                val profile = Profiles.load4g(app, serial, activate)
                log("Loaded 4G profile: ${profile.frames.size} frames (serial: $serial, model: ${modelHint ?: "unknown"})")

                val success = transport.sendFramesWlm(
                    frames = profile.frames,
                    interFrameDelayMs = profile.interFrameDelay,
                    rounds = profile.rounds
                ) { progress -> update { copy(busyProgress = progress) } }

                if (!success) {
                    update { copy(is4gBusy = false, fourGMessage = "4G apply failed — is the 4G dongle connected?") }
                    log("4G ${if (activate) "activation" else "deactivation"} failed — at least one frame write failed")
                    return@runOnIO
                }

                // Give the module a moment to settle before asking for the mode.
                delay(1200)
                val after = WlmProbe.read()
                val mode = ApplyPolicy.describeLinkMode(after)
                log("Link mode after: $mode")

                val message = when {
                    after == WlmProbe.LinkMode.HYBRID && activate -> "4G link is up — the radio reports HYBRID."
                    after == WlmProbe.LinkMode.SDR && !activate -> "4G link is down — the radio reports SDR."
                    after == WlmProbe.LinkMode.UNKNOWN ->
                        "Frames written. The radio did not report its link mode, so check the 4G indicator on the aircraft."
                    activate -> "Frames written, but the radio still reports ${mode.removePrefix("No 4G link ").removePrefix("4G link ")}."
                    else -> "Off frames written, but the radio still reports $mode."
                }
                update { copy(is4gBusy = false, busyProgress = 0f, fourGMessage = message, fourGLinkMode = mode) }
                log("4G ${if (activate) "activation" else "deactivation"}: $message")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("4G error: ${e.message}")
                update { copy(is4gBusy = false, fourGMessage = "4G error: ${e.message}") }
            } finally {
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
                        port = profile.port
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
     * This DOES send the FCC frames (one round, over the DUML proxy so every
     * reply can be recorded), just like Enable FCC, and reads the region back
     * before and after. It does not change isFccEnabled — it is a measurement,
     * not an apply.
     */
    fun runFccDiagnostic() {
        if (!isControllerReachable()) return
        if (!beginHardwareOp()) {
            log("Hardware busy — stop the keepalive or wait for the current operation, then retry the diagnostic.")
            return
        }
        update { copy(isRunningDiagnostic = true, diagnosticReport = "") }
        log("Running FCC diagnostic...")

        runOnIO {
            try {
                val builder = DumlBuilder()
                // Read-only version inquiries (GENERAL 0x00/0x01).
                // dst 0 = controller, 3 = aircraft flight controller, 9 = aircraft-side radio.
                val versions = listOf(0 to "Controller", 3 to "Aircraft FC", 9 to "Aircraft radio").map { (dst, label) ->
                    val frame = builder.buildFrame(
                        DumlFrame(sender = 130, cmdType = 32, cmdSet = 0, cmdId = 1, dst = dst, payload = ByteArray(0))
                    )
                    val payload = transport.sendAndReceive(frame, 500)
                    label to if (payload == null || payload.isEmpty()) "no response"
                    else formatVersionResponse(payload).replace("\n\n", "\n").replace("\n", " | ")
                }
                val aircraftFirmwareFromDiagnostic = versions.firstOrNull { it.first == "Aircraft FC" }
                    ?.second
                    ?.substringAfter("Firmware: ", "")
                    ?.substringBefore(" |")
                    ?.trim()
                    .orEmpty()
                val aircraftHintForDiagnostic = currentAircraftHint()
                if (aircraftFirmwareFromDiagnostic.isNotEmpty()) {
                    update {
                        copy(
                            aircraftFirmware = aircraftFirmwareFromDiagnostic,
                            aircraftModelHint = aircraftHintForDiagnostic
                        )
                    }
                }
                val newerExchangeNote = if (
                    FirmwarePolicy.isNewerCommandExchange(
                        aircraftHintForDiagnostic,
                        aircraftFirmwareFromDiagnostic
                    )
                ) {
                    FirmwarePolicy.newerFirmwareMessage(
                        aircraftHintForDiagnostic,
                        aircraftFirmwareFromDiagnostic
                    )
                } else {
                    ""
                }
                val regionBefore = transport.readRegion()?.let { "Region before: $it" } ?: "Region before: no response"
                val linkMode = ApplyPolicy.describeLinkMode(WlmProbe.read())

                val profile = Profiles.load(app, "fcc.json")
                val report = transport.sendFramesDetailed(
                    frames = profile.frames,
                    rounds = 1,
                    interFrameDelayMs = profile.interFrameDelay,
                    readWindowMs = DIAGNOSTIC_ACK_WINDOW_MS,
                    port = profile.port,
                    waitForAck = true
                )

                val regionAfter = transport.readRegion()?.let { "Region after: $it" } ?: "Region after: no response"

                val text = DiagnosticReport.format(
                    appVersion = APP_VERSION,
                    controllerModel = _state.value.controllerModel,
                    port = transport.getDetectedPort(),
                    aircraftSerial = _state.value.aircraftSerial,
                    timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
                    versions = versions + listOf(
                        "Region readback" to if (regionBefore.contains("no response")) {
                            regionAfter.substringAfter(": ")
                        } else {
                            regionBefore.substringAfter(": ") + " → " + regionAfter.substringAfter(": ")
                        },
                        "4G link mode" to linkMode,
                        "Newer command exchange" to newerExchangeNote.ifEmpty { "not detected" }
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
                    log("Aircraft serial: $serial (cached)")
                } else {
                    log("Aircraft S/N not detected (active query + 5s passive listen). Power on and link the aircraft with the live view up, or enter the serial manually.")
                }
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
        if (!force && lastCheck > 0 && now - lastCheck in 0 until 60 * 60 * 1000) {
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
                log("Update check failed — no internet or GitHub unreachable. Tap Retry to try again.")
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
        // Check install permission BEFORE downloading so the user can grant
        // it first, then come back and tap Download again.
        if (!ensureInstallPermission()) {
            return
        }
        update { copy(isDownloadingUpdate = true, updateDownloadProgress = 0f, isUpdateDownloaded = false) }
        log("Downloading update v${info.version}...")

        runOnIO {
            val file = UpdateChecker.downloadApk(app, info) { progress ->
                update { copy(updateDownloadProgress = progress) }
            }

            if (file == null) {
                update { copy(isDownloadingUpdate = false, updateDownloadProgress = 0f) }
                log("Update download failed — check your Wi-Fi connection. The RC2 needs Wi-Fi to download updates.")
                return@runOnIO
            }

            downloadedApk = file
            update { copy(isDownloadingUpdate = false, updateDownloadProgress = 1f, isUpdateDownloaded = true) }
            log("Update downloaded — tap Install to apply")
        }
    }

    /** Re-downloads the update after a failed install. Resets the downloaded state first. */
    fun reDownloadUpdate() {
        if (_state.value.isDownloadingUpdate) return
        downloadedApk = null
        update { copy(isUpdateDownloaded = false) }
        downloadUpdate()
    }

    fun installUpdate() {
        val file = downloadedApk ?: run {
            log("No downloaded APK found — download first")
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
                if (android.os.Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
                    log("Install blocked — FreeFCC needs 'Install unknown apps' permission.")
                    log("Opening Settings to grant it. If the Settings page doesn't appear,")
                    log("install the update via SD card + FileManager instead.")
                    val settingsIntent = android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
                    ).apply {
                        data = android.net.Uri.parse("package:${app.packageName}")
                        flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    try {
                        app.startActivity(settingsIntent)
                    } catch (_: Exception) {
                        log("Settings page unavailable — install via SD card + FileManager.")
                    }
                    update { copy(isBusy = false, message = "Grant install permission in Settings, then tap Install again. Or install via SD card.") }
                    return@runOnIO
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
     * Resolves the aircraft serial for 4G, in priority order:
     *   1. A manually-entered serial (always wins).
     *   2. The serial from this session / a previous session (cache).
     *   3. An active version/serial query to the aircraft.
     *   4. A longer passive telemetry listen.
     * The first non-empty result is cached in SharedPreferences.
     */
    private fun getOrProbeSerial(): String {
        // 1. Manual serial takes priority — trust exactly what the user typed,
        //    whatever the format (do NOT re-validate; they entered it on purpose).
        val manual = prefs.getString("manual_aircraft_sn", "").orEmpty()
        if (manual.isNotEmpty()) {
            update { copy(aircraftSerial = manual) }
            return manual
        }

        // 2. Cached from this or a previous session.
        var serial = _state.value.aircraftSerial
        if (serial.isEmpty()) serial = prefs.getString("aircraft_serial", "").orEmpty()
        if (serial.isNotEmpty()) {
            update { copy(aircraftSerial = serial) }
            return serial
        }

        // 3. Active query, then 4. longer passive listen.
        log("Reading aircraft serial...")
        serial = transport.probeSerialActive(800)
        if (serial.isEmpty()) serial = transport.probeSerial(5000)
        if (serial.isNotEmpty()) {
            update { copy(aircraftSerial = serial) }
            prefs.edit().putString("aircraft_serial", serial).apply()
            log("Aircraft serial: $serial (cached)")
        }
        return serial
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

    /** Formats a DJI firmware version uint32 as major.minor.patch.build. */
    private fun formatVersion(version: Long): String {
        val major = (version shr 24) and 0xFF
        val minor = (version shr 16) and 0xFF
        val patch = (version shr 8) and 0xFF
        val build = version and 0xFF
        return "$major.$minor.$patch.$build"
    }

    /** Extracts the normalized firmware version from a VersionInquiry payload. */
    private fun firmwareVersionFrom(payload: ByteArray): String? =
        if (payload.size >= 26) formatVersion(readUInt32LE(payload, 22)) else null

    /** Queries one destination and returns its normalized firmware, if answered. */
    private fun queryFirmware(dst: Int, readWindowMs: Int = 500): String? {
        val frame = try {
            DumlBuilder().buildFrame(
                DumlFrame(sender = 130, cmdType = 32, cmdSet = 0, cmdId = 1, dst = dst, payload = ByteArray(0))
            )
        } catch (_: IllegalArgumentException) {
            return null
        }
        val payload = transport.sendAndReceive(frame, readWindowMs) ?: return null
        return firmwareVersionFrom(payload)
    }

    /** Best-effort aircraft model hint from the cached/probed serial or firmware text. */
    private fun currentAircraftHint(): String {
        val serial = _state.value.aircraftSerial
        val modelCode = Regex("[Ww][AaMm][0-9]{3}").find(serial)?.value
        return listOfNotNull(modelCode, serial).joinToString(" ")
    }

    /** Atomically updates the state via a copy() block. */
    private fun update(block: AppState.() -> AppState) {
        _state.update { it.block() }
    }

    /** Adds a timestamped entry to the activity log (most recent first, max 50). */
    private fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = "[$time] $message"
        update { copy(logMessages = (listOf(entry) + logMessages).take(50)) }
    }

    /** Launches a coroutine on Dispatchers.IO for network operations. */
    private fun runOnIO(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block() }
    }
}
package com.freefcc.app

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ═══════════════════════════════════════════════════════════════════════
// Colors
// ═══════════════════════════════════════════════════════════════════════

private val BgDark = Color(0xFF090F16)
private val BgLight = Color(0xFF1D2B39)
private val CardBg = Color(0xFF121D28)
private val CardBorder = Color(0xFF293A4A)
private val Cyan = Color(0xFF67DAFA)
private val Green = Color(0xFF60E2B2)
private val Amber = Color(0xFFFFC265)
private val Red = Color(0xFFFF8989)
private val TextWhite = Color(0xFFF4F8FC)
private val TextGray = Color(0xFFB7C7D7)
private val TextDim = Color(0xFF95AABF)

private val BottomNavHeight = 64.dp

// ═══════════════════════════════════════════════════════════════════════
// Activity
// ═══════════════════════════════════════════════════════════════════════

class MainActivity : ComponentActivity() {

    private val viewModel: FccViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The keepalive runs as a foreground service; Android 13+ hides its
        // notification unless this is granted. The service still runs without
        // it, so this is a transparency prompt, not a functional gate.
        if (!BuildConfig.CELLULAR_BENCH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        viewModel.init()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Cyan, onPrimary = BgDark,
                    background = BgDark, onBackground = TextWhite,
                    surface = CardBg, onSurface = TextWhite,
                    error = Red, secondary = Green, tertiary = Amber
                )
            ) {
                AppRoot(viewModel)
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Root layout
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun AppRoot(viewModel: FccViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (BuildConfig.CELLULAR_BENCH) {
        CellularBench(state, viewModel)
        return
    }
    val pagerState = rememberPagerState(initialPage = 0) { 5 }
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxSize().background(BgDark).safeDrawingPadding()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize().padding(bottom = BottomNavHeight),
            userScrollEnabled = true
        ) { page ->
            when (page) {
                0 -> FccPage(state, viewModel)
                1 -> InfoPage(state, viewModel)
                2 -> LogPage(state)
                3 -> UpdatePage(state, viewModel)
                4 -> SupportPage()
            }
        }

        // Bottom nav — fixed at the bottom, on top of everything
        BottomNavBar(
            currentPage = pagerState.currentPage,
            onPageSelected = { index ->
                scope.launch { pagerState.animateScrollToPage(index) }
            },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Page 1: FCC
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun FccPage(state: AppState, viewModel: FccViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))
        AppHeader(state)

        // Update-available banner — shows on the FCC page so the user
        // doesn't have to manually check the Update tab.
        val availableUpdate = state.updateInfo
        if (state.updateAvailable && availableUpdate != null && !state.isCheckingUpdate) {
            GlowCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Update available — v${availableUpdate.version}",
                            color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Tap Update to install",
                            color = TextDim, fontSize = 12.sp
                        )
                    }
                    Icon(
                        Icons.Filled.NewReleases,
                        contentDescription = "Update available",
                        tint = Green,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        GlowCard {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 580.dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(Modifier.weight(1f)) { RadioStatus(state) }
                        Column(Modifier.weight(1f)) { RadioActions(state, viewModel) }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        RadioStatus(state)
                        RadioActions(state, viewModel)
                    }
                }
            }
        }
        if (state.aircraftSerial.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SerialRow(state.aircraftSerial, enabled = !state.isHardwareBusy) { viewModel.probeSerial() }
        }

        Spacer(Modifier.height(16.dp))

        AnimatedVisibility(
            visible = state.isConnected,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200))
        ) {
            Column {
                GlowCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.SignalCellularAlt, null, tint = Cyan, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "4G Link",
                            color = TextWhite,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    BodyText("Use only on the ground with motors off. Monitoring reads link status without activating 4G.")
                    if (state.fourGLinkMode.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            state.fourGLinkMode,
                            color = if (state.fourGLinkMode.contains("active")) Green else TextGray,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    var serialField by remember(state.aircraftSerial, state.manualSerial) {
                        mutableStateOf(state.manualSerial.ifEmpty { state.aircraftSerial })
                    }
                    OutlinedTextField(
                        value = serialField,
                        onValueChange = { serialField = it.trim().uppercase() },
                        label = { Text("Aircraft serial") },
                        placeholder = { Text("auto-detected, or type it") },
                        singleLine = true,
                        enabled = !state.isHardwareBusy,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextWhite,
                            unfocusedTextColor = TextWhite,
                            focusedBorderColor = Amber,
                            unfocusedBorderColor = TextGray,
                            focusedLabelColor = Amber,
                            unfocusedLabelColor = TextGray,
                            focusedPlaceholderColor = TextGray,
                            unfocusedPlaceholderColor = TextGray,
                            cursorColor = Amber
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    GlowButton(
                        if (state.isProbingSerial) "Reading serial…" else "Read serial from aircraft",
                        Cyan, filled = false, enabled = !state.isHardwareBusy
                    ) { viewModel.probeSerial() }
                    if (serialField.isNotBlank() && serialField != state.manualSerial) {
                        Spacer(Modifier.height(8.dp))
                        GlowButton("Save this serial", Cyan, filled = false, enabled = !state.isHardwareBusy) {
                            viewModel.setManualSerial(serialField)
                        }
                    }

                    Spacer(Modifier.height(20.dp))

                    GlowButton(
                        if (state.is4gBusy) "Checking 4G link…" else "Check 4G link",
                        Amber, filled = false, enabled = !state.isHardwareBusy && !state.is4gBusy
                    ) { viewModel.check4gLink() }
                    CellularControls(state, viewModel, serialField)
                }
                Spacer(Modifier.height(16.dp))
            }
        }

        // LED control card
        Spacer(Modifier.height(16.dp))
        GlowCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("External LED", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Turn aircraft arm LEDs on or off. Requires DJI Fly running with aircraft connected.",
                        color = TextGray,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    if (state.ledStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Status: ${state.ledStatus}",
                            color = if (state.ledStatus == "ON") Green else if (state.ledStatus == "OFF") TextGray else Amber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
            if (state.controllerModel.equals("rm700", ignoreCase = true)) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "LED control is not available on this controller.",
                    color = Amber,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
            Spacer(Modifier.height(16.dp))
            if (!state.controllerModel.equals("rm700", ignoreCase = true)) Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { viewModel.setLed(true) },
                    enabled = state.isConnected && !state.isLedBusy && !state.isHardwareBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Green,
                        contentColor = BgDark,
                        disabledContainerColor = Green.copy(0.2f),
                        disabledContentColor = Green.copy(0.4f)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Green.copy(0.3f)),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("LED ON", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Button(
                    onClick = { viewModel.setLed(false) },
                    enabled = state.isConnected && !state.isLedBusy && !state.isHardwareBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = TextGray,
                        disabledContainerColor = TextGray.copy(0.1f),
                        disabledContentColor = TextGray.copy(0.3f)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.5.dp, TextGray.copy(0.5f)),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("LED OFF", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }

        // Auto-FCC toggle card
        Spacer(Modifier.height(16.dp))
        GlowCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-FCC", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Auto-connect, apply FCC, and launch DJI Fly. Keepalive runs on legacy links only.",
                        color = TextGray,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                Spacer(Modifier.width(16.dp))
                Switch(
                    checked = state.autoFcc,
                    enabled = !state.cellularSession && !state.is4gBusy,
                    onCheckedChange = { viewModel.toggleAutoFcc() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Cyan,
                        checkedTrackColor = Cyan.copy(0.3f),
                        uncheckedThumbColor = TextGray,
                        uncheckedTrackColor = BgLight
                    )
                )
            }
        }
    }
}
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun InfoPage(state: AppState, viewModel: FccViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))
        PageTitle("Device Info", Icons.Outlined.Info)
        Spacer(Modifier.height(28.dp))

        GlowCard {
            Text("Connection", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            InfoRow("Controller", state.controllerModel.ifEmpty { "Unknown" })
            Spacer(Modifier.height(10.dp))
            DividerLine()
            Spacer(Modifier.height(10.dp))
            InfoRow(
                "Status",
                if (state.isConnected) "Connected" else "Disconnected",
                valueColor = if (state.isConnected) Green else TextGray
            )
            Spacer(Modifier.height(10.dp))
            DividerLine()
            Spacer(Modifier.height(10.dp))
            InfoRow("Aircraft S/N", state.aircraftSerial.ifEmpty { "Not detected" })
        }

        Spacer(Modifier.height(16.dp))

        GlowCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Version Info", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                IconButton(
                    onClick = { viewModel.queryDeviceInfo() },
                    enabled = state.isConnected && !state.isQueryingInfo && !state.isHardwareBusy,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (state.isQueryingInfo) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = Cyan,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        Icon(Icons.Default.Refresh, "Query", tint = Cyan, modifier = Modifier.size(24.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))

            if (state.deviceInfo.isNotEmpty()) {
                Text(
                    state.deviceInfo,
                    color = TextGray,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 20.sp,
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (!state.isConnected) {
                BodyText("Connect to the controller first.", TextDim)
            } else {
                BodyText("Tap the refresh button to query version info.")
            }
        }

        Spacer(Modifier.height(16.dp))
        DiagnosticCard(state, viewModel)
    }
}

/**
 * FCC diagnostic: sends one round of the FCC profile, waits for each ACK,
 * and shows a per-frame table that users can copy into a GitHub issue.
 */
@Composable
private fun DiagnosticCard(state: AppState, viewModel: FccViewModel) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current

    GlowCard {
        Text("FCC Diagnostic", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        BodyText(
            "Sends the FCC frames once and records what the drone replies to each one. " +
            "Copy the result into your GitHub issue — it shows which commands your firmware accepts or rejects."
        )
        Spacer(Modifier.height(16.dp))

        when {
            !state.isConnected -> BodyText("Connect to the controller first.", TextDim)
            state.isRunningDiagnostic -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(strokeWidth = 2.dp, color = Cyan, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                BodyText("Running diagnostic...")
            }
            else -> GlowButton(
                "Run FCC Diagnostic", Cyan, filled = false,
                enabled = !state.isHardwareBusy && !state.cellularSession
            ) { viewModel.runFccDiagnostic() }
        }

        if (state.isKeepaliveRunning && !state.isRunningDiagnostic) {
            Spacer(Modifier.height(8.dp))
            BodyText("Tip: stop the keepalive first so it does not interleave with the diagnostic.", Amber)
        }

        if (state.diagnosticReport.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .horizontalScroll(rememberScrollState())
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    state.diagnosticReport,
                    color = TextGray,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 14.sp,
                    softWrap = false
                )
            }
            Spacer(Modifier.height(12.dp))
            GlowButton("Copy Report", Green, filled = false) {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(state.diagnosticReport))
                android.widget.Toast.makeText(context, "Report copied", android.widget.Toast.LENGTH_SHORT).show()
            }
            Spacer(Modifier.height(12.dp))
            GlowButton("Share Report", Cyan, filled = false) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "FreeFCC FCC diagnostic")
                    putExtra(Intent.EXTRA_TEXT, state.diagnosticReport)
                }
                try {
                    context.startActivity(Intent.createChooser(send, "Share diagnostic"))
                } catch (_: Exception) {
                    android.widget.Toast.makeText(context, "No app to share with — use Copy instead", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Page 3: Log
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun LogPage(state: AppState) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Activity log", color = TextWhite, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            TextButton(enabled = state.logMessages.isNotEmpty(), onClick = {
                val log = buildString {
                    appendLine("FreeFCC ${BuildConfig.VERSION_NAME} · ${state.controllerModel} · Android ${Build.VERSION.RELEASE}")
                    state.logMessages.asReversed().forEach { appendLine(it) }
                }
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(log))
                android.widget.Toast.makeText(context, "Activity log copied", android.widget.Toast.LENGTH_SHORT).show()
            }) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Copy log")
            }
        }
        Text("Newest first  ·  ${state.logMessages.size} events  ·  Serial numbers masked", color = TextDim, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        if (state.logMessages.isEmpty()) BodyText("Connect to start a session.")
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(state.logMessages) { entry ->
                DividerLine()
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(entry.substringBefore(']').removePrefix("["), color = Cyan, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    Text(entry.substringAfter("] "), color = TextWhite, fontSize = 14.sp, lineHeight = 20.sp)
                }
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Page 4: Update
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun UpdatePage(state: AppState, viewModel: FccViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))
        PageTitle("Updates", Icons.Outlined.SystemUpdate)

        if (state.isCheckingUpdate) {
            Spacer(Modifier.height(28.dp))
            GlowCard {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(strokeWidth = 2.5.dp, color = Cyan, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(16.dp))
                    BodyText("Checking GitHub for latest release...", Cyan)
                }
            }
            return@Column
        }

        val info = state.updateInfo
        if (info == null && state.updateChecked) {
            Spacer(Modifier.height(28.dp))
            GlowCard {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Outlined.CloudOff, null, tint = TextDim, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(14.dp))
                    BodyText("Could not check for updates.", TextGray)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Make sure you're connected to Wi-Fi and try again.",
                        color = TextDim, fontSize = 12.sp, lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    GlowButton("Retry", Cyan) { viewModel.checkForUpdates(force = true) }
                }
            }
            return@Column
        }

        if (info == null) return@Column

        Spacer(Modifier.height(28.dp))

        GlowCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (state.updateAvailable) "Update Available" else "Up to Date",
                        color = if (state.updateAvailable) Green else TextGray,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Current: v${FccViewModel.APP_VERSION}",
                        color = TextDim, fontSize = 12.sp
                    )
                }
                Icon(
                    if (state.updateAvailable) Icons.Filled.NewReleases else Icons.Filled.CheckCircle,
                    null,
                    tint = if (state.updateAvailable) Green else TextDim,
                    modifier = Modifier.size(36.dp)
                )
            }

            if (state.updateAvailable) {
                Spacer(Modifier.height(16.dp))
                DividerLine()
                Spacer(Modifier.height(16.dp))
            }

            if (state.updateAvailable) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Latest:", color = TextGray, fontSize = 13.sp)
                    Text("v${info.version}", color = Green, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Released:", color = TextGray, fontSize = 13.sp)
                    Text(
                        info.publishedAt.split("T").firstOrNull() ?: "",
                        color = TextWhite, fontSize = 13.sp
                    )
                }
                if (info.apkSize > 0) {
                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Size:", color = TextGray, fontSize = 13.sp)
                        Text(
                            "%.1f MB".format(info.apkSize / 1048576.0),
                            color = TextWhite, fontSize = 13.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            DividerLine()
            Spacer(Modifier.height(20.dp))

            Text("Changelog", color = Cyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            if (info.changelog.isNotEmpty()) {
                Text(
                    info.changelog,
                    color = TextGray,
                    fontSize = 12.sp,
                    lineHeight = 19.sp
                )
            } else {
                BodyText("No changelog provided.", TextDim)
            }

            if (state.updateAvailable) {
                Spacer(Modifier.height(24.dp))
                when {
                    state.isDownloadingUpdate -> {
                        ProgressDisplay(
                            state.updateDownloadProgress,
                            "Downloading... (${(state.updateDownloadProgress * 100).toInt()}%)"
                        )
                    }
                    state.isUpdateDownloaded -> {
                        GlowButton("Install Update", Green) {
                            viewModel.installUpdate()
                        }
                        Spacer(Modifier.height(12.dp))
                        GlowButton("Download Again", Cyan, filled = false) {
                            viewModel.reDownloadUpdate()
                        }
                    }
                    else -> {
                        GlowButton("Download", Green) {
                            viewModel.downloadUpdate()
                        }
                    }
                }
            }

            // "Check Again" button — always visible at the bottom of the
            // update card, whether up-to-date or an update is available.
            // Uses force=true to bypass the rate-limit so the user can
            // recheck immediately at any time.
            Spacer(Modifier.height(20.dp))
            DividerLine()
            Spacer(Modifier.height(16.dp))
            GlowButton("Check Again", Cyan, filled = false) {
                viewModel.checkForUpdates(force = true)
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Page 5: Support
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun SupportPage() {
    val context = androidx.compose.ui.platform.LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))
        PageTitle("Support FreeFCC", Icons.Outlined.FavoriteBorder)
        Spacer(Modifier.height(36.dp))

        // Pulsing heart with glow
        val heartPulse = rememberInfiniteTransition(label = "heart")
        val heartScale = heartPulse.animateFloat(
            1f, 1.15f,
            infiniteRepeatable(tween(900, easing = EaseInOutSine), RepeatMode.Reverse),
            label = "heartScale"
        )
        val heartGlow = heartPulse.animateFloat(
            0.04f, 0.10f,
            infiniteRepeatable(tween(900, easing = EaseInOutSine), RepeatMode.Reverse),
            label = "heartGlow"
        )

        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(140.dp)) {
            Box(
                Modifier
                    .size(110.dp)
                    .drawBehind {
                        drawRect(
                            Brush.radialGradient(
                                listOf(Red.copy(heartGlow.value), Color.Transparent),
                                center = center,
                                radius = 120f
                            )
                        )
                    }
            )
            Icon(
                Icons.Filled.Favorite,
                null,
                tint = Red.copy(0.7f),
                modifier = Modifier.size(56.dp).graphicsLayer {
                    scaleX = heartScale.value
                    scaleY = heartScale.value
                }
            )
        }

        Spacer(Modifier.height(28.dp))
        Text(
            "FreeFCC is free and open source.",
            color = TextWhite,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "If it helped you out, consider buying me a coffee.\nIt helps cover server costs and keeps the project going.",
            color = TextGray,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(32.dp))

        // Big Ko-fi button
        Button(
            onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://ko-fi.com/freefcc")))
                } catch (_: Exception) {
                    // No browser installed (RC2 has no web browser)
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFFF5E5B),
                contentColor = Color.White
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
        ) {
            Icon(Icons.Filled.Coffee, null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("Buy me a coffee", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }

        Spacer(Modifier.height(14.dp))

        // GitHub button
        Button(
            onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/doesthings/FreeFCC")))
                } catch (_: Exception) {
                    // No browser installed (RC2 has no web browser)
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.Transparent,
                contentColor = TextWhite
            ),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Icon(Icons.Filled.Code, null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text("Source on GitHub", fontWeight = FontWeight.Medium, fontSize = 14.sp)
        }

        Spacer(Modifier.height(40.dp))

        // About card
        GlowCard {
            Text("About", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            BodyText(
                "FreeFCC sends DUML commands to your DJI controller to switch the radio to FCC mode. " +
                "It works fully offline with no server or license. " +
                "The protocol is publicly documented in the dji-firmware-tools project.",
                TextGray
            )
            Spacer(Modifier.height(16.dp))
            DividerLine()
            Spacer(Modifier.height(16.dp))
            InfoRow("Version", FccViewModel.APP_VERSION)
            Spacer(Modifier.height(12.dp))
            InfoRow("License", "AGPL-3.0")
            Spacer(Modifier.height(12.dp))
            InfoRow("Protocol", "DUML")
            Spacer(Modifier.height(12.dp))
            InfoRow("Source", "github.com/doesthings/FreeFCC")
            Spacer(Modifier.height(16.dp))
            DividerLine()
            Spacer(Modifier.height(16.dp))
            BodyText("Not affiliated with DJI. Use at your own risk.", TextDim)
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Shared components
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun AppHeader(state: AppState) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Wifi, null, tint = Cyan, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("FreeFCC", color = TextWhite, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("v${FccViewModel.APP_VERSION}  ·  ${state.controllerModel}", color = TextDim, fontSize = 12.sp)
        }
        ConnectionPill(state)
    }
}

@Composable
private fun PageTitle(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Cyan, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(12.dp))
        Text(title, color = TextWhite, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ConnectionPill(state: AppState) {
    val (label, color) = when {
        state.status == "connecting" -> "Connecting..." to Amber
        state.isConnected -> "Connected" to Green
        state.status == "error" -> "Error" to Red
        else -> "Disconnected" to TextGray
    }

    Surface(color = color.copy(0.1f), shape = CircleShape) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, CircleShape)
            )
            Spacer(Modifier.width(10.dp))
            Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}


@Composable
private fun CellularBench(state: AppState, viewModel: FccViewModel) {
    var showLog by remember { mutableStateOf(false) }
    var serial by remember(state.aircraftSerial) { mutableStateOf(state.aircraftSerial) }
    val enable = !state.cellularSession
    var confirming by remember(serial, enable) { mutableStateOf(false) }
    val idle = !state.isHardwareBusy && !state.is4gBusy
    val valid = CellularSession.validSerial(serial)
    val allowed = idle && valid && state.isConnected && !state.autoFcc && !state.isKeepaliveRunning
    Column(Modifier.fillMaxSize().background(BgDark).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("FreeFCC 4G Bench", color = TextWhite, fontSize = 20.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Back to bench" else "Log") }
        }
        if (showLog) {
            LogPage(state)
            return@Column
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) benchPanel@{
            BodyText("Experimental 4G test · Ground only, motors off. Turn off Auto-FCC and Keepalive in the regular app and close it first.", Amber)
            if (!state.isConnected) {
                BodyText(if (state.status == "disconnected" && state.message.isNotBlank()) state.message
                    else "Link the controller and aircraft before connecting.")
                GlowButton(if (idle) "Connect" else "Connecting…", Cyan, enabled = idle) { viewModel.connect() }
                return@benchPanel
            }
            if (state.fourGLinkMode.isNotBlank()) BodyText(state.fourGLinkMode, Cyan)
            if (state.fourGMessage.isNotBlank()) BodyText(state.fourGMessage, TextWhite)
            GlowButton("Check 4G link", Cyan, filled = false, enabled = idle) { viewModel.check4gLink() }
            DividerLine()
            Text("Advanced · Single request", color = Amber, fontWeight = FontWeight.Bold)
            BodyText(if (enable) "Unverified on Mini 5 Pro. No region setup, controller setting changes or automatic retries."
                else "Session pending. Use the same aircraft to stop it, even if activation was not confirmed.")
            OutlinedTextField(value = serial, onValueChange = { serial = it.trim().uppercase() },
                label = { Text("20-character aircraft serial") }, singleLine = true,
                enabled = idle && !CellularSession.validSerial(state.aircraftSerial),
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = TextWhite, unfocusedTextColor = TextWhite,
                    disabledTextColor = TextWhite, unfocusedLabelColor = TextGray, disabledLabelColor = TextGray))
            GlowButton(if (enable) "Send 4G Activation Frames" else "Stop 4G session",
                if (enable) Amber else Red, enabled = allowed) { confirming = true }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(if (enable) "Send one 4G request?" else "Send one stop request?") },
            text = { Text("Confirm the aircraft serial ends in ${serial.takeLast(4)}, the aircraft is grounded with motors off, and other radio controls are stopped. This can interrupt the link. Only where permitted. Do not fly during testing.") },
            confirmButton = {
                TextButton(enabled = allowed, onClick = {
                    confirming = false
                    viewModel.change4g(serial, enable)
                }) { Text("Confirm ground test") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun CellularControls(state: AppState, viewModel: FccViewModel, serial: String) {
    var monitoring by remember { mutableStateOf(false) }
    var setup by remember { mutableStateOf(false) }
    var confirm by remember(serial) { mutableStateOf<Boolean?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(monitoring, lifecycle) {
        if (monitoring) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.check4gLink(monitor = true)
                delay(10_000)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Monitor while open", color = TextWhite, modifier = Modifier.weight(1f))
        Switch(checked = monitoring, onCheckedChange = { monitoring = it })
    }
    TextButton(onClick = { setup = !setup }) { Text(if (setup) "Hide setup" else "SIM and APN setup") }
    if (setup) {
        BodyText("Fit a supported dongle and active data SIM. In the flight app, open Enhanced Transmission and check the dongle status. If APN settings are available, use the APN and credentials from your carrier. Recheck the link here. Never post SIM or APN credentials.")
        Spacer(Modifier.height(8.dp))
        GlowButton("Open flight app", Cyan, filled = false) { viewModel.launchDjiFly() }
    }
    Spacer(Modifier.height(12.dp))
    DividerLine()
    Spacer(Modifier.height(12.dp))
    Text("Experimental · WA341 only", color = Amber, fontWeight = FontWeight.Bold)
    if (state.fourGMessage.isNotBlank()) {
        BodyText(state.fourGMessage, if (state.is4gBusy) Cyan else TextWhite)
        Spacer(Modifier.height(6.dp))
    }
    val valid = CellularSession.validSerial(serial)
    val conflict = state.autoFcc || state.isKeepaliveRunning
    BodyText(when {
        conflict -> "Turn off Keepalive and Auto-FCC before changing 4G."
        !valid -> "Enter the aircraft’s 20-character serial above. A model code is not enough."
        state.cellularSession -> "FCC paused. Use the same aircraft to stop this session. Check the region before flight."
        else -> "Activation changes the radio region to CN. Stopping 4G does not restore the previous region."
    })
    val enabled = valid && !conflict && !state.isHardwareBusy && !state.is4gBusy
    Spacer(Modifier.height(10.dp))
    GlowButton(when {
        state.is4gBusy -> "Working…"
        state.cellularSession -> "Retry 4G"
        else -> "Turn 4G on"
    }, Amber,
        filled = false, enabled = enabled) { confirm = true }
    if (state.cellularSession) {
        Spacer(Modifier.height(8.dp))
        GlowButton("Turn 4G off", Red, filled = false, enabled = enabled) { confirm = false }
    }
    confirm?.let { turnOn ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (turnOn) "Test 4G on WA341?" else "Stop 4G on WA341?") },
            text = {
                Text("Confirm this is a WA341 with an active dongle, serial ending ${serial.takeLast(4)}, on the ground with motors off. " +
                    (if (turnOn) "This changes the radio region to CN and can interrupt the link. Use only where permitted."
                    else "This can interrupt the link. It does not restore the earlier region.") +
                    " Check the radio before flight.")
            },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    confirm = null
                    viewModel.change4g(serial, turnOn)
                }) { Text(if (turnOn) "Confirm 4G on" else "Confirm 4G off") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

/** Keepalive toggle. Shown whenever connected so it can always be stopped. */
@Composable
private fun KeepaliveRow(state: AppState, viewModel: FccViewModel) {
    if (!state.isKeepaliveRunning && (state.wirelessOnly || state.cellularSession ||
            state.fccPath != FccPath.LEGACY || state.fccMode != FccMode.AUTO)) {
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Keepalive", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                if (state.isKeepaliveRunning) "Re-applying FCC every 2 s so DJI Fly cannot reset it to CE"
                else "Re-apply while DJI Fly runs, in case it resets the region",
                color = if (state.isKeepaliveRunning) Green else TextGray,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = state.isKeepaliveRunning,
            enabled = !state.isHardwareBusy,
            onCheckedChange = { enabled ->
                if (enabled) viewModel.startKeepalive() else viewModel.stopKeepalive()
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Green,
                checkedTrackColor = Green.copy(0.3f),
                uncheckedThumbColor = TextGray,
                uncheckedTrackColor = BgLight
            )
        )
    }
}

@Composable
private fun RadioStatus(state: AppState) {
    val busy = state.isBusy || state.isRunningDiagnostic
    val verified = !busy && state.isConnected && state.fccOutcome == "verified"
    val color = when {
        busy -> Cyan
        !state.isConnected -> TextDim
        verified -> Green
        state.fccOutcome == "failed" -> Red
        state.fccOutcome.isNotEmpty() -> Amber
        else -> Cyan
    }
    val title = when {
        state.status == "connecting" -> "Connecting…"
        state.isRunningDiagnostic -> "Diagnosing…"
        busy -> "Working…"
        !state.isConnected -> "Not connected"
        state.cellularSession -> "FCC paused"
        verified -> if (state.isFccEnabled) "FCC" else "CE"
        state.fccOutcome == "failed" -> "Switch failed"
        state.fccOutcome.isNotEmpty() -> "Unverified"
        else -> "Ready"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("RADIO REGION", color = TextDim, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (verified) Icons.Filled.CheckCircle else Icons.Outlined.Radio, null, tint = color, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Text(title, color = color, fontSize = 27.sp, fontWeight = FontWeight.Bold)
        }
        when {
            busy -> BodyText(if (state.isRunningDiagnostic) "Waiting for individual replies." else state.message)
            !state.isConnected -> BodyText(state.message.ifEmpty { "Power on the aircraft and link it to this controller." })
            state.cellularSession -> BodyText("Check the 4G panel below. Stop that session before applying FCC.", Amber)
            verified -> BodyText("Radio reports ${state.regionReadback}. Check the transmission graph before flight.")
            state.fccOutcome == "failed" -> BodyText(state.message)
            state.fccOutcome.isNotEmpty() -> BodyText(state.fccDetail)
            else -> BodyText("FreeFCC will check for firmware routes before sending.")
        }
        if (state.isConnected && !busy && !state.cellularSession) {
            BodyText(when (state.fccMode) {
                FccMode.AUTO -> "Auto uses detected routes or the original TCP sequence."
                FccMode.NEW_FW -> "New FW uses 21 frames per round, even without a route reply. No CE reset or hold."
                FccMode.COMPACT -> "Compact uses 5 frames per round without a background hold."
            })
        }
        if (!busy && state.isConnected && state.appliedVia.isNotEmpty()) {
            DividerLine()
            Text("Last: ${state.appliedVia}", color = TextGray, fontSize = 13.sp, lineHeight = 18.sp)
            if (state.lastAckSummary.isNotEmpty()) {
                Text(state.lastAckSummary, fontSize = 12.sp, color = TextDim, lineHeight = 17.sp)
            }
        }
    }
}

@Composable
private fun RadioActions(state: AppState, viewModel: FccViewModel) {
    val enabled = !state.isHardwareBusy
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.isConnected && !state.isBusy && !state.cellularSession) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(BgDark).padding(3.dp)) {
                for (mode in FccMode.entries) {
                    val selected = state.fccMode == mode
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (selected) BgLight else Color.Transparent)
                            .selectable(selected, enabled = enabled, role = androidx.compose.ui.semantics.Role.RadioButton) {
                                viewModel.selectFccMode(mode)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(mode.label, color = if (selected) Cyan else TextGray, fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }
        when {
            state.isBusy -> ProgressDisplay(state.busyProgress, "")
            !state.isConnected -> GlowButton("Connect", Cyan, enabled = enabled) { viewModel.connect() }
            state.cellularSession -> BodyText(state.fourGMessage.ifEmpty { "Check the radio region before flight." })
            state.isFccEnabled -> {
                GlowButton("Re-Apply FCC", Cyan, enabled = enabled) { viewModel.enableFcc() }
                if (state.fccPath == FccPath.ROUTED) {
                    BodyText("New firmware: no CE reset. Power down after testing and check the region on restart.", Amber)
                } else {
                    GlowButton("Stop FCC Mode", Red, filled = false, enabled = enabled) { viewModel.disableFcc() }
                }
                GlowButton("Launch DJI Fly", Green, filled = false, enabled = enabled) { viewModel.launchDjiFly() }
                KeepaliveRow(state, viewModel)
            }
            else -> {
                GlowButton("Enable FCC Mode", Cyan, enabled = enabled) { viewModel.enableFcc() }
                BodyText("Use only where permitted, on the ground with motors off.", Amber)
                KeepaliveRow(state, viewModel)
            }
        }
    }
}

@Composable
private fun ProgressDisplay(progress: Float, label: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (label.isNotEmpty()) Text(label, color = Cyan, fontSize = 14.sp)
        if (progress == 0f) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Cyan, trackColor = CardBorder)
            return@Column
        }
        Spacer(Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(BgLight)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Brush.horizontalGradient(listOf(Cyan, Green)))
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "${(progress * 100).toInt()}%",
            color = TextGray,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun BodyText(text: String, color: Color = TextGray) {
    Text(
        text,
        color = color,
        fontSize = 13.sp,
        lineHeight = 20.sp
    )
}

@Composable
private fun SerialRow(serial: String, enabled: Boolean = true, onRefresh: () -> Unit) {
    Surface(
        color = BgLight.copy(0.4f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Icon(Icons.Filled.Flight, null, tint = Cyan.copy(0.6f), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text("S/N: ", color = TextGray, fontSize = 12.sp)
            Text(serial, color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onRefresh, enabled = enabled, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Default.Refresh, "Refresh", tint = TextGray, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = TextWhite) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TextGray, fontSize = 13.sp)
        Text(
            value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun DividerLine(alpha: Float = 0.5f) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(CardBorder.copy(alpha))
    )
}

@Composable
private fun GlowCard(content: @Composable () -> Unit) {
    Surface(
        color = CardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, CardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth()
        ) {
            content()
        }
    }
}

@Composable
private fun GlowButton(
    text: String,
    color: Color,
    filled: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (filled) color else Color.Transparent,
            contentColor = if (filled) BgDark else color,
            disabledContainerColor = color.copy(0.2f),
            disabledContentColor = color.copy(0.4f)
        ),
        shape = RoundedCornerShape(12.dp),
        border = when {
            !filled && enabled -> BorderStroke(1.5.dp, color.copy(0.6f))
            filled && enabled -> BorderStroke(1.dp, color.copy(0.3f))
            else -> null
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        Text(text, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 0.5.sp)
    }
}

// ═══════════════════════════════════════════════════════════════════════
// Bottom navigation bar
// ═══════════════════════════════════════════════════════════════════════

@Composable
private fun BottomNavBar(
    currentPage: Int,
    onPageSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val tabs = listOf(
        Triple("FCC", Icons.Filled.Wifi, Cyan),
        Triple("Info", Icons.Filled.Info, Green),
        Triple("Log", Icons.Filled.History, Amber),
        Triple("Update", Icons.Filled.SystemUpdate, Color(0xFFB39DDB)),
        Triple("Support", Icons.Filled.Favorite, Red)
    )

    Surface(
        color = BgDark.copy(0.98f),
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(BottomNavHeight)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEachIndexed { index, (label, icon, color) ->
                val selected = currentPage == index

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) color.copy(0.10f) else Color.Transparent)
                        .clickable { onPageSelected(index) }
                        .padding(vertical = 5.dp)
                ) {
                    Icon(
                        icon, label,
                        tint = if (selected) color else TextDim,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        label,
                        color = if (selected) color else TextDim,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
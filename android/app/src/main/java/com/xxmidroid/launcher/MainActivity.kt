package com.xxmidroid.launcher

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.Locale

private val BgCanvas = Color(0xFF0D1017)
private val BgCard = Color(0xFF131822)
private val BgElevated = Color(0xFF1B2230)
private val BorderSubtle = Color(0xFF252E3F)
private val CobaltPrimary = Color(0xFF2563EB)
private val EmeraldSafe = Color(0xFF34D399)
private val AmberWarn = Color(0xFFF59E0B)
private val RedError = Color(0xFFEF4444)
private val RedText = Color(0xFFFCA5A5)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextSecondary = Color(0xFF94A3B8)

private val XxmiColorScheme = darkColorScheme(
    primary = CobaltPrimary,
    background = BgCanvas,
    surface = BgCard,
    surfaceVariant = BgElevated,
    onPrimary = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    outline = BorderSubtle,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = XxmiColorScheme) {
                LauncherScreen()
            }
        }
    }
}

@Composable
private fun LauncherScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf("Mods") }
    var selectedGame by remember { mutableStateOf(ModStorage.supportedGames.first()) }
    var mods by remember(selectedGame) {
        mutableStateOf(ModStorage.listMods(context, selectedGame.packageName))
    }
    var containerStatus by remember { mutableStateOf("Ready") }
    var convertingStatus by remember { mutableStateOf<String?>(null) }
    var envStatus by remember { mutableStateOf(EnvStatus(isRooted = false, zygiskActive = false)) }
    var showShizukuDialog by remember { mutableStateOf(false) }
    var techDetailsExpanded by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val shizukuState by ShizukuBlkClient.state.collectAsState()
    var lowRamAstc by remember { mutableStateOf(ModStorage.isLowRamAstcEnabled(context)) }
    var keysPresent by remember(selectedGame) {
        mutableStateOf(Mhy1KeyExtractor.loadKeys(context, selectedGame.packageName) != null)
    }
    var guardStatus by remember(selectedGame) {
        mutableStateOf<StockGuardStatus?>(null)
    }
    var lastDiagResult by remember { mutableStateOf<BlockDiagnosticResult?>(null) }
    val logs = remember { mutableStateListOf("XXMI-Droid ${BuildConfig.VERSION_NAME} ready") }

    fun appendLog(msg: String) {
        logs.add(0, msg)
        if (logs.size > 40) logs.removeAt(logs.lastIndex)
    }

    fun showFeedback(msg: String) {
        appendLog(msg)
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    suspend fun refreshBlkEngineState(pkg: String) {
        withContext(Dispatchers.IO) {
            ShizukuBlkClient.refreshState()
            val svc = if (ShizukuBlkClient.hasShizukuPermission()) {
                ShizukuBlkClient.getService(timeoutMs = 3000L)
            } else null
            if (svc != null && pkg == "com.HoYoverse.Nap") {
                StockBlkGuard.ensureCleanStockBackup(context, svc, pkg)
                    .onFailure { err ->
                        withContext(Dispatchers.Main) { appendLog("StockGuard: ${err.message}") }
                    }
            }
            val guard = StockBlkGuard.inspectGuardState(context, svc, pkg)
            val hasKeys = Mhy1KeyExtractor.loadKeys(context, pkg) != null
            withContext(Dispatchers.Main) {
                guardStatus = guard
                keysPresent = hasKeys
                if (guard.state == StockState.HALF_WIPED) {
                    appendLog("WARNING: ${guard.message}")
                }
            }
        }
    }

    LaunchedEffect(selectedGame) {
        withContext(Dispatchers.IO) {
            val detected = RuntimeEnvironment.detect()
            withContext(Dispatchers.Main) {
                envStatus = detected
                containerStatus = when {
                    detected.isRooted && detected.zygiskActive -> "Zygisk Mode"
                    else -> "Shizuku Static"
                }
                if (detected.isRooted) {
                    appendLog(
                        if (detected.zygiskActive) "Environment: Root + Zygisk active"
                        else "Environment: Rooted (Zygisk module not active)",
                    )
                }
            }
        }
        refreshBlkEngineState(selectedGame.packageName)
    }

    LaunchedEffect(shizukuState, selectedGame) {
        if (shizukuState is ShizukuServiceState.Connected) {
            refreshBlkEngineState(selectedGame.packageName)
        }
    }

    DisposableEffect(selectedGame) {
        val permListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 4040) {
                ShizukuBlkClient.refreshState()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    appendLog("Connecting to Shizuku...")
                    scope.launch { refreshBlkEngineState(selectedGame.packageName) }
                } else {
                    appendLog("Shizuku permission denied")
                }
            }
        }
        val binderListener = Shizuku.OnBinderReceivedListener {
            ShizukuBlkClient.refreshState()
            scope.launch(Dispatchers.Main) {
                appendLog("Shizuku binder connected")
            }
            scope.launch { refreshBlkEngineState(selectedGame.packageName) }
        }
        runCatching { Shizuku.addRequestPermissionResultListener(permListener) }
        runCatching { Shizuku.addBinderReceivedListenerSticky(binderListener) }
        onDispose {
            runCatching { Shizuku.removeRequestPermissionResultListener(permListener) }
            runCatching { Shizuku.removeBinderReceivedListener(binderListener) }
        }
    }

    val exportZygiskLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val bytes = RuntimeEnvironment.exportZygiskModule(context, uri)
                    withContext(Dispatchers.Main) {
                        appendLog("Exported xxmi-droid-zygisk.zip ($bytes B) — flash in Magisk/KSU/APatch and reboot")
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        appendLog("Zygisk export failed: ${err.message}")
                    }
                }
            }
        }
    }

    val saveReportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val bytes = ReportExporter.writeReportToUri(context, uri)
                    withContext(Dispatchers.Main) {
                        appendLog("Saved xxmi_report.txt ($bytes B)")
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        appendLog("Report export failed: ${err.message}")
                    }
                }
            }
        }
    }

    val isInstalled = remember(selectedGame) {
        runCatching {
            context.packageManager.getPackageInfo(
                selectedGame.packageName,
                PackageManager.PackageInfoFlags.of(0),
            )
            true
        }.getOrDefault(false)
    }

    val importKeysLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val targetPkg = selectedGame.packageName
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val jsonText = context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    } ?: error("Unable to read selected mhy1_keys.json")
                    val imported = Mhy1KeyExtractor.importKeysJson(context, targetPkg, jsonText)
                    withContext(Dispatchers.Main) {
                        keysPresent = true
                        appendLog("Imported mhy1_keys.json (source=${imported.source})")
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        appendLog("Key import failed: ${err.message}")
                    }
                }
            }
        }
    }

    val saveBlkDiagLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val diag = lastDiagResult
        if (uri != null && diag != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val bytes = diag.textReport.toByteArray(Charsets.UTF_8)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("Unable to open SAF output stream")
                    withContext(Dispatchers.Main) {
                        appendLog("Saved Block Engine Diagnostic (${bytes.size} B)")
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        appendLog("Diag export failed: ${err.message}")
                    }
                }
            }
        }
    }

    fun launchStockDirect(target: GameTarget, withShizukuPrep: Boolean) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                if (withShizukuPrep) {
                    withContext(Dispatchers.Main) {
                        convertingStatus = "Preparing ${target.shortName} via Shizuku Static .blk..."
                    }
                    val svc = ShizukuBlkClient.getService(timeoutMs = 5000L)
                        ?: error("Shizuku BlkFileService (UID 2000) failed to bind")
                    if (target.packageName == "com.HoYoverse.Nap") {
                        StockBlkGuard.ensureCleanStockBackup(context, svc, target.packageName)
                            .onFailure { err ->
                                withContext(Dispatchers.Main) { appendLog("StockGuard: ${err.message}") }
                            }
                        val guard = StockBlkGuard.inspectGuardState(context, svc, target.packageName)
                        withContext(Dispatchers.Main) {
                            guardStatus = guard
                            if (guard.state == StockState.HALF_WIPED || guard.state == StockState.GAME_UPDATED) {
                                appendLog("StockGuard: ${guard.message}")
                            }
                        }
                    }
                }

                val hostLaunch = context.packageManager.getLaunchIntentForPackage(target.packageName)
                    ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    ?: error("No launch intent for ${target.packageName}")

                withContext(Dispatchers.Main) {
                    convertingStatus = null
                    containerStatus = if (withShizukuPrep) "Shizuku Static" else "Stock Direct"
                    appendLog("Launching stock ${target.packageName} directly (no BlackBox / no data swap)")
                    context.startActivity(hostLaunch)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    convertingStatus = null
                    containerStatus = "Error"
                    appendLog("Launch failed: ${err.message}")
                }
            }
        }
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val targetGame = selectedGame
            convertingStatus = "Preparing import..."
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val imported = ModStorage.importUri(
                        context = context,
                        packageName = targetGame.packageName,
                        gameShortName = targetGame.shortName,
                        uri = uri,
                        onProgress = { msg ->
                            scope.launch(Dispatchers.Main) {
                                convertingStatus = msg
                            }
                        },
                    )
                    val refreshed = ModStorage.listMods(context, targetGame.packageName)
                    withContext(Dispatchers.Main) {
                        convertingStatus = null
                        mods = refreshed
                        appendLog(
                            "Imported ${imported.displayName} (${imported.fileSizeBytes / 1024} KB, " +
                                "${imported.assetCount} assets, ${imported.ruleCount} rules, ${imported.varCount} vars)"
                        )
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        convertingStatus = null
                        containerStatus = "Error"
                        appendLog("Import failed: ${err.message}")
                    }
                }
            }
        }
    }

    if (showShizukuDialog) {
        AlertDialog(
            onDismissRequest = { showShizukuDialog = false },
            containerColor = BgCard,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("Shizuku Required for Static .blk") },
            text = {
                Text(
                    "Shizuku is not running. Start Shizuku (UID 2000) to enable Static .blk patching " +
                        "and Stock Backup/Restore, or launch stock ${selectedGame.shortName} directly.",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showShizukuDialog = false
                        val shizukuIntent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                        if (shizukuIntent != null) {
                            context.startActivity(shizukuIntent)
                        } else {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/")),
                            )
                        }
                    },
                ) {
                    Text("Open Shizuku", color = CobaltPrimary)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showShizukuDialog = false
                        launchStockDirect(selectedGame, withShizukuPrep = false)
                    },
                ) {
                    Text("Launch Stock", color = AmberWarn)
                }
            },
        )
    }

    Scaffold(
        containerColor = BgCanvas,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = BgElevated,
                    contentColor = TextPrimary,
                )
            }
        },
        topBar = {
            PersistentTopBar(
                selectedGame = selectedGame,
                onSelectGame = { game ->
                    selectedGame = game
                    showFeedback("Switched to ${game.displayName}")
                },
                onImportClick = {
                    if (convertingStatus == null) {
                        safLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    }
                },
                onPlayClick = {
                    val target = selectedGame
                    val enabledMods = mods
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            val manifest = ModStorage.writeActiveManifestAtomic(
                                context,
                                target.packageName,
                                enabledMods,
                            )
                            withContext(Dispatchers.Main) {
                                appendLog("Prepared ${enabledMods.count { it.enabled }} active mod(s)")
                            }
                            if (!isInstalled) {
                                withContext(Dispatchers.Main) {
                                    containerStatus = "Ready"
                                    appendLog("${target.shortName} not installed; opening Test Probe")
                                    val intent = Intent(context, GameContainerActivity::class.java).apply {
                                        putExtra("target_package", target.packageName)
                                        putExtra("target_short", target.shortName)
                                        putExtra("manifest_path", manifest.absolutePath)
                                    }
                                    context.startActivity(intent)
                                }
                                return@runCatching
                            }

                            val currentEnv = RuntimeEnvironment.detect()
                            withContext(Dispatchers.Main) { envStatus = currentEnv }

                            if (currentEnv.isRooted && currentEnv.zygiskActive) {
                                withContext(Dispatchers.Main) {
                                    convertingStatus = "Preparing ${target.shortName}..."
                                }
                                RuntimeEnvironment.stageForZygisk(
                                    context = context,
                                    packageName = target.packageName,
                                    manifestFile = manifest,
                                    enabledMods = enabledMods,
                                ).getOrThrow()

                                val hostLaunch = context.packageManager.getLaunchIntentForPackage(target.packageName)
                                    ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                                    ?: error("No launch intent for ${target.packageName}")

                                withContext(Dispatchers.Main) {
                                    convertingStatus = null
                                    containerStatus = "Ready"
                                    appendLog("Launching ${target.displayName} with mods")
                                    context.startActivity(hostLaunch)
                                }
                                return@runCatching
                            }

                            if (ShizukuBlkClient.hasShizukuPermission()) {
                                launchStockDirect(target, withShizukuPrep = true)
                            } else if (ShizukuBlkClient.isShizukuAvailable()) {
                                withContext(Dispatchers.Main) {
                                    showFeedback("Requesting Shizuku permission...")
                                    Shizuku.requestPermission(4040)
                                }
                            } else {
                                withContext(Dispatchers.Main) {
                                    showShizukuDialog = true
                                }
                            }
                        }.onFailure { err ->
                            withContext(Dispatchers.Main) {
                                convertingStatus = null
                                containerStatus = "Error"
                                showFeedback("Launch failed: ${err.message}")
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        val activeGuard = guardStatus
        val isZygiskReady = envStatus.isRooted && envStatus.zygiskActive
        val isHalfWiped = activeGuard?.state == StockState.HALF_WIPED
        val isGameUpdated = activeGuard?.state == StockState.GAME_UPDATED
        val needsShizuku = !isZygiskReady && shizukuState !is ShizukuServiceState.Connected

        val (pillLabel, pillColor) = when {
            isHalfWiped || containerStatus == "Error" -> "Needs Repair" to RedError
            isGameUpdated || needsShizuku -> "Action Needed" to AmberWarn
            else -> "Ready" to EmeraldSafe
        }

        val friendlyGuardText = when (activeGuard?.state) {
            StockState.CLEAN_STOCK -> "Original Game Files Safe"
            StockState.MODDED_ACTIVE -> "Mods Active"
            StockState.HALF_WIPED -> "Game Updated — Tap to Repair"
            StockState.GAME_UPDATED -> "New Game Update Detected"
            StockState.NO_BACKUP -> "Backup Not Created Yet"
            null -> if (isZygiskReady) "Root Mode Ready" else "Waiting for Shizuku"
        }

        val friendlyShizukuText = when (shizukuState) {
            is ShizukuServiceState.Connected -> "Connected"
            ShizukuServiceState.Binding -> "Connecting to Shizuku..."
            ShizukuServiceState.PermissionNeeded -> "Shizuku needs permission"
            ShizukuServiceState.Offline -> "Shizuku not active"
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Game Status & Guided Action Card
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(
                    1.dp,
                    when {
                        isHalfWiped -> RedError.copy(alpha = 0.7f)
                        isGameUpdated || needsShizuku -> AmberWarn.copy(alpha = 0.55f)
                        else -> BorderSubtle
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedGame.displayName,
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (isInstalled) friendlyGuardText else "Game not installed (Test Mode available)",
                                color = if (isHalfWiped) RedText else TextSecondary,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            label = pillLabel,
                            color = pillColor,
                        )
                    }

                    // Guided 1-tap primary action button when action is needed
                    if (isHalfWiped) {
                        Button(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val svc = ShizukuBlkClient.getService(5000L)
                                    if (svc == null) {
                                        withContext(Dispatchers.Main) {
                                            showFeedback("Please connect Shizuku first")
                                        }
                                        return@launch
                                    }
                                    val res = StockBlkGuard.restoreCleanStock(context, svc, selectedGame.packageName)
                                    val updated = StockBlkGuard.inspectGuardState(context, svc, selectedGame.packageName)
                                    withContext(Dispatchers.Main) {
                                        guardStatus = updated
                                        res.onSuccess { showFeedback("Original game files restored") }
                                            .onFailure { showFeedback("Repair failed: ${it.message}") }
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RedError),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp),
                        ) {
                            Text("Restore Original Files", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else if (isGameUpdated) {
                        Button(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val svc = ShizukuBlkClient.getService(5000L)
                                    if (svc == null) {
                                        withContext(Dispatchers.Main) {
                                            showFeedback("Please connect Shizuku first")
                                        }
                                        return@launch
                                    }
                                    val res = StockBlkGuard.ensureCleanStockBackup(
                                        context,
                                        svc,
                                        selectedGame.packageName,
                                        forceRecapture = true,
                                    )
                                    withContext(Dispatchers.Main) {
                                        res.onSuccess { updated ->
                                            guardStatus = updated
                                            showFeedback("Game backup updated")
                                        }.onFailure { err ->
                                            showFeedback("Backup update failed: ${err.message}")
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AmberWarn),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp),
                        ) {
                            Text("Update Backup for New Version", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else if (needsShizuku) {
                        Button(
                            onClick = {
                                if (shizukuState == ShizukuServiceState.PermissionNeeded) {
                                    Shizuku.requestPermission(4040)
                                } else if (ShizukuBlkClient.isShizukuAvailable()) {
                                    scope.launch { refreshBlkEngineState(selectedGame.packageName) }
                                } else {
                                    showShizukuDialog = true
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp),
                        ) {
                            Text("Connect Shizuku", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (envStatus.isRooted && !envStatus.zygiskActive) {
                Surface(
                    color = BgElevated,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Root detected — optional Zygisk module available",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Flash xxmi-droid-zygisk.zip in Magisk / KernelSU / APatch",
                                color = TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                        TextButton(
                            onClick = { exportZygiskLauncher.launch("xxmi-droid-zygisk.zip") },
                        ) {
                            Text("Export Zip", color = EmeraldSafe, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Mods | Health Tab Switcher (compact pill width on tablets/landscape)
            val isTablet = LocalConfiguration.current.screenWidthDp >= 600
            Row(
                modifier = if (isTablet) {
                    Modifier.widthIn(max = 360.dp).fillMaxWidth()
                } else {
                    Modifier.fillMaxWidth()
                },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("Mods", "Health").forEach { tab ->
                    val selected = activeTab == tab
                    Surface(
                        color = if (selected) CobaltPrimary else BgElevated,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, if (selected) CobaltPrimary else BorderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp)
                            .clickable { activeTab = tab },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
                        ) {
                            Text(
                                text = tab,
                                color = if (selected) Color.White else TextSecondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            if (activeTab == "Health") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 1. Mod Setup & Connection Card
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Mod Setup & Connection",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Shizuku: $friendlyShizukuText • Game keys: ${if (keysPresent) "Ready" else "Not extracted yet"}",
                                color = TextSecondary,
                                fontSize = 13.sp,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp),
                                ) {
                                    Text(
                                        text = "Low-Memory Mode (Recommended for 4–6 GB RAM)",
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "Shrinks large textures so mods run smoothly without crashing",
                                        color = TextSecondary,
                                        fontSize = 12.sp,
                                    )
                                }
                                Switch(
                                    checked = lowRamAstc,
                                    onCheckedChange = { checked ->
                                        lowRamAstc = checked
                                        ModStorage.setLowRamAstcEnabled(context, checked)
                                        showFeedback(
                                            if (checked) "Low-Memory Mode enabled" else "Low-Memory Mode disabled",
                                        )
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = CobaltPrimary,
                                        uncheckedTrackColor = BgElevated,
                                    ),
                                )
                            }
                            Button(
                                onClick = {
                                    if (shizukuState == ShizukuServiceState.PermissionNeeded) {
                                        Shizuku.requestPermission(4040)
                                    } else if (ShizukuBlkClient.isShizukuAvailable()) {
                                        scope.launch { refreshBlkEngineState(selectedGame.packageName) }
                                        showFeedback("Checking Shizuku connection...")
                                    } else {
                                        showShizukuDialog = true
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text(
                                    text = if (shizukuState is ShizukuServiceState.Connected) "Refresh Connection" else "Connect Shizuku",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    // 2. Game Files Safety & Backup Card
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isHalfWiped) RedError else BorderSubtle,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Game Files Safety & Backup",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = friendlyGuardText,
                                color = if (isHalfWiped) RedText else TextSecondary,
                                fontSize = 13.sp,
                            )
                            Button(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        val svc = ShizukuBlkClient.getService(5000L)
                                        if (svc == null) {
                                            withContext(Dispatchers.Main) {
                                                showFeedback("Please connect Shizuku first")
                                            }
                                            return@launch
                                        }
                                        val res = StockBlkGuard.restoreCleanStock(context, svc, selectedGame.packageName)
                                        val updated = StockBlkGuard.inspectGuardState(context, svc, selectedGame.packageName)
                                        withContext(Dispatchers.Main) {
                                            guardStatus = updated
                                            res.onSuccess { showFeedback("Original game files restored") }
                                                .onFailure { err -> showFeedback("Restore failed: ${err.message}") }
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AmberWarn),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text(
                                    text = "Restore Original Files",
                                    color = Color.Black,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    // 3. Diagnostics & Reports Card
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Diagnostics & Reports",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Button(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        withContext(Dispatchers.Main) {
                                            convertingStatus = "Running Health Check..."
                                        }
                                        val res = BlockEngineDiagnostic.runAll(context, selectedGame.packageName)
                                        withContext(Dispatchers.Main) {
                                            convertingStatus = null
                                            lastDiagResult = res
                                            showFeedback("Health check complete")
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text(
                                    text = "Run Health Check",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            if (lastDiagResult != null) {
                                Text(
                                    text = lastDiagResult!!.summaryLine,
                                    color = EmeraldSafe,
                                    fontSize = 12.sp,
                                )
                                Button(
                                    onClick = { saveBlkDiagLauncher.launch("xxmi_blk_diag.txt") },
                                    colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 44.dp),
                                ) {
                                    Text("Export Diagnostic Report", color = TextPrimary, fontSize = 13.sp)
                                }
                            }
                            Button(
                                onClick = { saveReportLauncher.launch("xxmi_report.txt") },
                                colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text("Save Hook Report", color = TextPrimary, fontSize = 13.sp)
                            }
                        }
                    }

                    // 4. Expandable Advanced / Technical Details Accordion
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { techDetailsExpanded = !techDetailsExpanded }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Advanced / Technical Details",
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (techDetailsExpanded) "Collapse" else "Expand",
                                    tint = TextSecondary,
                                    modifier = Modifier.rotate(if (techDetailsExpanded) 180f else 0f),
                                )
                            }
                            AnimatedVisibility(visible = techDetailsExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    HorizontalDivider(color = BorderSubtle)
                                    val uidStr = (shizukuState as? ShizukuServiceState.Connected)?.uid?.toString() ?: "n/a"
                                    Text(
                                        text = "Version: ${BuildConfig.VERSION_NAME} • Package: ${selectedGame.packageName} • Shizuku UID: $uidStr",
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        text = "Index: Blocks/2837526243.blk • Custom: 4294967281.blk",
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    if (activeGuard != null) {
                                        Text(
                                            text = "State: ${activeGuard.state.name} • Stock SHA: ${activeGuard.stockSha256.take(12)} • Live SHA: ${activeGuard.liveSha256.take(12)}",
                                            color = TextSecondary,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                        if (activeGuard.resVersionPersist.isNotBlank()) {
                                            Text(
                                                text = "res_version_persist: ${activeGuard.resVersionPersist}",
                                                color = TextSecondary,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Mod Dir: filesDir/xxmi/games/${selectedGame.packageName}/mods",
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            onClick = {
                                                scope.launch(Dispatchers.IO) {
                                                    val svc = ShizukuBlkClient.getService(3000L)
                                                    val hdr = svc?.readBlockSlice(StockBlkGuard.remoteIndexPath(selectedGame.packageName), 0L, 64)
                                                    val res = runCatching {
                                                        Mhy1KeyExtractor.extractFromInstalledGame(context, selectedGame.packageName, hdr)
                                                    }.getOrElse { err ->
                                                        ExtractionResult(null, 0, 0, 0, 0, false, "Error: ${err.message}")
                                                    }
                                                    res.keys?.let { Mhy1KeyExtractor.saveKeys(context, selectedGame.packageName, it) }
                                                    withContext(Dispatchers.Main) {
                                                        keysPresent = res.keys != null || keysPresent
                                                        showFeedback("KeyExtract: ${res.message} (sbox=${res.sboxCandidates}, xrefs=${res.xrefCount})")
                                                    }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Extract Keys", color = TextPrimary, fontSize = 12.sp)
                                        }
                                        Button(
                                            onClick = { importKeysLauncher.launch(arrayOf("application/json", "*/*")) },
                                            colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Import Keys JSON", color = TextPrimary, fontSize = 12.sp)
                                        }
                                    }
                                    Button(
                                        onClick = {
                                            runCatching {
                                                val manifest = ModStorage.writeActiveManifestAtomic(
                                                    context,
                                                    selectedGame.packageName,
                                                    mods,
                                                )
                                                val intent = Intent(context, GameContainerActivity::class.java).apply {
                                                    putExtra("target_package", selectedGame.packageName)
                                                    putExtra("target_short", selectedGame.shortName)
                                                    putExtra("manifest_path", manifest.absolutePath)
                                                }
                                                context.startActivity(intent)
                                            }.onFailure { err ->
                                                showFeedback("Probe failed: ${err.message}")
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Open Vulkan Test Probe", color = TextPrimary, fontSize = 12.sp)
                                    }
                                    if (lastDiagResult != null) {
                                        Surface(
                                            color = BgCanvas,
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, BorderSubtle),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = lastDiagResult!!.jsonReport.toString(2),
                                                color = TextSecondary,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                modifier = Modifier.padding(8.dp),
                                            )
                                        }
                                    }
                                    Surface(
                                        color = BgCanvas,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, BorderSubtle),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = "Recent Logs",
                                                color = TextPrimary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            logs.take(12).forEach { line ->
                                                Text(
                                                    text = line,
                                                    color = TextSecondary,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Mods Tab Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Your Mods (${mods.size})",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(
                        onClick = {
                            if (convertingStatus == null) {
                                safLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                            }
                        },
                    ) {
                        Text("+ Import Mod", color = CobaltPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                if (convertingStatus != null) {
                    Surface(
                        color = BgElevated,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, CobaltPrimary.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = convertingStatus ?: "Importing...",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = CobaltPrimary,
                                trackColor = BgCard,
                            )
                        }
                    }
                }

                // Detect enabled mods targeting the same character slot / bundle tag
                val slotConflictsByModId = remember(mods) {
                    val enabledMods = mods.filter { it.enabled && it.targetBundleTags.isNotEmpty() }
                    val tagToMods = mutableMapOf<String, MutableList<ImportedMod>>()
                    enabledMods.forEach { m ->
                        m.targetBundleTags.forEach { tag ->
                            tagToMods.getOrPut(tag.lowercase()) { mutableListOf() }.add(m)
                        }
                    }
                    val result = mutableMapOf<String, List<String>>()
                    enabledMods.forEach { m ->
                        val overlapping = m.targetBundleTags
                            .flatMap { tag ->
                                tagToMods[tag.lowercase()].orEmpty()
                                    .filter { other -> other.modId != m.modId }
                                    .map { other -> other.displayName }
                            }
                            .distinct()
                        if (overlapping.isNotEmpty()) {
                            result[m.modId] = overlapping
                        }
                    }
                    result
                }

                // Mods Grid (2 columns on tablets >= 600dp, 1 column on phones)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (isTablet) 2 else 1),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (mods.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Surface(
                                color = BgCard,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, BorderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        text = "No mods added yet for ${selectedGame.displayName}.",
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "Import a PC mod .zip or converted .xxmivk file to get started.",
                                        color = TextSecondary,
                                        fontSize = 13.sp,
                                    )
                                    Button(
                                        onClick = {
                                            if (convertingStatus == null) {
                                                safLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 44.dp),
                                    ) {
                                        Text("Import Mod", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    } else {
                        items(mods, key = { it.modId }) { mod ->
                            val conflictingMods = slotConflictsByModId[mod.modId].orEmpty()
                            val hasConflict = conflictingMods.isNotEmpty()
                            val previewBitmap = remember(mod.previewFile?.absolutePath) {
                                mod.previewFile?.let { file ->
                                    runCatching {
                                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                                        BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
                                    }.getOrNull()
                                }
                            }
                            Surface(
                                color = BgCard,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    when {
                                        hasConflict -> AmberWarn.copy(alpha = 0.8f)
                                        mod.enabled -> CobaltPrimary.copy(alpha = 0.45f)
                                        else -> BorderSubtle
                                    },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (previewBitmap != null) {
                                            Image(
                                                bitmap = previewBitmap,
                                                contentDescription = "${mod.displayName} preview",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp)),
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = mod.displayName,
                                                    color = TextPrimary,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (hasConflict) {
                                                    Text(
                                                        text = "Conflict",
                                                        color = AmberWarn,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(AmberWarn.copy(alpha = 0.16f))
                                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                                if (mod.warningCount > 0) {
                                                    Text(
                                                        text = "${mod.warningCount} warn",
                                                        color = AmberWarn,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(AmberWarn.copy(alpha = 0.15f))
                                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                            val sizeLabel = formatModSize(mod.fileSizeBytes)
                                            val statusSubtitle = if (mod.enabled) {
                                                "Active • Preset: ${mod.selectedVariant} • $sizeLabel"
                                            } else {
                                                "Paused • Tap to enable • $sizeLabel"
                                            }
                                            Text(
                                                text = statusSubtitle,
                                                color = if (mod.enabled) EmeraldSafe else TextSecondary,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        val next = !mod.enabled
                                                        ModStorage.setModEnabled(
                                                            context,
                                                            selectedGame.packageName,
                                                            mod.modId,
                                                            next,
                                                        )
                                                        mods = ModStorage.listMods(context, selectedGame.packageName)
                                                        showFeedback(
                                                            if (next) "Enabled ${mod.displayName}" else "Paused ${mod.displayName}",
                                                        )
                                                    }
                                                    .padding(vertical = 2.dp),
                                            )
                                        }
                                        Switch(
                                            checked = mod.enabled,
                                            onCheckedChange = { checked ->
                                                ModStorage.setModEnabled(
                                                    context,
                                                    selectedGame.packageName,
                                                    mod.modId,
                                                    checked,
                                                )
                                                mods = ModStorage.listMods(context, selectedGame.packageName)
                                                showFeedback(
                                                    if (checked) "Enabled ${mod.displayName}" else "Paused ${mod.displayName}",
                                                )
                                            },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Color.White,
                                                checkedTrackColor = CobaltPrimary,
                                                uncheckedTrackColor = BgElevated,
                                            ),
                                        )
                                    }

                                    if (hasConflict) {
                                        Text(
                                            text = "Same character slot as ${conflictingMods.joinToString(", ")} — pause one to avoid overlap",
                                            color = AmberWarn,
                                            fontSize = 11.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    if (mod.availableVariants.isNotEmpty()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            mod.availableVariants.forEach { variant ->
                                                val isSelected = mod.selectedVariant.equals(variant, ignoreCase = true)
                                                Surface(
                                                    color = if (isSelected) CobaltPrimary else BgElevated,
                                                    shape = RoundedCornerShape(999.dp),
                                                    border = BorderStroke(
                                                        1.dp,
                                                        if (isSelected) CobaltPrimary else BorderSubtle,
                                                    ),
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 36.dp)
                                                        .clickable {
                                                            ModStorage.setStaticModMetadata(
                                                                context,
                                                                selectedGame.packageName,
                                                                mod.modId,
                                                                selectedVariant = variant,
                                                            )
                                                            mods = ModStorage.listMods(context, selectedGame.packageName)
                                                            showFeedback("Preset '$variant' selected for ${mod.displayName}")
                                                        },
                                                ) {
                                                    Box(
                                                        contentAlignment = Alignment.Center,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                    ) {
                                                        Text(
                                                            text = variant,
                                                            color = if (isSelected) Color.White else TextSecondary,
                                                            fontSize = 12.sp,
                                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersistentTopBar(
    selectedGame: GameTarget,
    onSelectGame: (GameTarget) -> Unit,
    onImportClick: () -> Unit,
    onPlayClick: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.background(BgCanvas)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Game Switcher Dropdown
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(BgElevated)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                        .clickable { menuExpanded = true }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = selectedGame.shortName,
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Select game",
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(BgElevated),
                ) {
                    ModStorage.supportedGames.forEach { game ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "${game.shortName} — ${game.displayName}",
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onSelectGame(game)
                            },
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // SAF Import (+)
                IconButton(
                    onClick = onImportClick,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BgElevated)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp)),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Import Mod",
                        tint = TextPrimary,
                    )
                }

                // ▶ Play CTA
                Button(
                    onClick = onPlayClick,
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Play",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        HorizontalDivider(color = BorderSubtle, thickness = 1.dp)
    }
}

@Composable
private fun StatusPill(label: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun formatModSize(bytes: Long): String {
    val kb = bytes / 1024.0
    return if (kb >= 1024.0) {
        String.format(Locale.US, "%.1f MB", kb / 1024.0)
    } else {
        "${kb.toLong().coerceAtLeast(1L)} KB"
    }
}

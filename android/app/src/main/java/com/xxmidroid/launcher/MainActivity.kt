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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

private val BgCanvas = Color(0xFF0D1017)
private val BgCard = Color(0xFF131822)
private val BgElevated = Color(0xFF1B2230)
private val BorderSubtle = Color(0xFF252E3F)
private val CobaltPrimary = Color(0xFF3B82F6)
private val EmeraldSafe = Color(0xFF10B981)
private val AmberWarn = Color(0xFFF59E0B)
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
    var containerStatus by remember { mutableStateOf("Shizuku Static") }
    var convertingStatus by remember { mutableStateOf<String?>(null) }
    var envStatus by remember { mutableStateOf(EnvStatus(isRooted = false, zygiskActive = false)) }
    var showShizukuDialog by remember { mutableStateOf(false) }
    val shizukuState by ShizukuBlkClient.state.collectAsState()
    var lowRamAstc by remember { mutableStateOf(ModStorage.isLowRamAstcEnabled(context)) }
    var keysPresent by remember(selectedGame) {
        mutableStateOf(Mhy1KeyExtractor.loadKeys(context, selectedGame.packageName) != null)
    }
    var guardStatus by remember(selectedGame) {
        mutableStateOf<StockGuardStatus?>(null)
    }
    var lastDiagResult by remember { mutableStateOf<BlockDiagnosticResult?>(null) }
    val logs = remember { mutableStateListOf("XXMI-Droid ${BuildConfig.VERSION_NAME} ready (Shizuku Static .blk + Zygisk Dual-Mode)") }

    fun appendLog(msg: String) {
        logs.add(0, msg)
        if (logs.size > 40) logs.removeAt(logs.lastIndex)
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
                    appendLog("Shizuku permission granted; binding BlkFileService (UID 2000)...")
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
        topBar = {
            PersistentTopBar(
                selectedGame = selectedGame,
                onSelectGame = { game ->
                    selectedGame = game
                    appendLog("Switched target -> ${game.shortName} (${game.packageName})")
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
                                appendLog("Wrote ${manifest.name} (${enabledMods.count { it.enabled }} enabled)")
                            }
                            if (!isInstalled) {
                                withContext(Dispatchers.Main) {
                                    containerStatus = "Hook Ready"
                                    appendLog("${target.packageName} not installed on host; opening :game Probe")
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
                                    convertingStatus = "Staging ${target.shortName} for Zygisk..."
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
                                    containerStatus = "Hook Ready"
                                    appendLog("Launched host ${target.packageName} via Zygisk (zero container)")
                                    context.startActivity(hostLaunch)
                                }
                                return@runCatching
                            }

                            if (ShizukuBlkClient.hasShizukuPermission()) {
                                launchStockDirect(target, withShizukuPrep = true)
                            } else if (ShizukuBlkClient.isShizukuAvailable()) {
                                withContext(Dispatchers.Main) {
                                    appendLog("Requesting Shizuku permission for Static .blk Engine...")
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
                                appendLog("Launch failed: ${err.message}")
                            }
                        }
                    }
                },
                onProbeClick = {
                    runCatching {
                        val manifest = ModStorage.writeActiveManifestAtomic(
                            context,
                            selectedGame.packageName,
                            mods,
                        )
                        containerStatus = "Hook Ready"
                        appendLog("Opening :game Probe (${mods.count { it.enabled }} enabled)")
                        val intent = Intent(context, GameContainerActivity::class.java).apply {
                            putExtra("target_package", selectedGame.packageName)
                            putExtra("target_short", selectedGame.shortName)
                            putExtra("manifest_path", manifest.absolutePath)
                        }
                        context.startActivity(intent)
                    }.onFailure { err ->
                        containerStatus = "Error"
                        appendLog("Probe failed: ${err.message}")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Target & Container Status Card
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedGame.displayName,
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${selectedGame.packageName} • ${if (isInstalled) "Detected" else "Not Installed"}",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    StatusPill(
                        label = containerStatus,
                        color = when (containerStatus) {
                            "Hook Ready", "IPC Connected" -> EmeraldSafe
                            "Error" -> Color(0xFFEF4444)
                            else -> AmberWarn
                        },
                    )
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
                                text = "Root detected — install Zygisk module for zero-container launch",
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
                            Text("Export Zip", color = CobaltPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            val activeGuard = guardStatus
            if (activeGuard != null && (activeGuard.state == StockState.HALF_WIPED || activeGuard.state == StockState.GAME_UPDATED)) {
                val isHalfWiped = activeGuard.state == StockState.HALF_WIPED
                Surface(
                    color = BgElevated,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, if (isHalfWiped) Color(0xFFEF4444) else AmberWarn),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isHalfWiped) "Half-Wiped State Detected" else "Game Update Detected",
                                color = if (isHalfWiped) Color(0xFFFCA5A5) else AmberWarn,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = activeGuard.message,
                                color = TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val svc = ShizukuBlkClient.getService(5000L)
                                    if (svc == null) {
                                        withContext(Dispatchers.Main) {
                                            appendLog("Action failed: Shizuku UID 2000 not connected")
                                        }
                                        return@launch
                                    }
                                    if (isHalfWiped) {
                                        val res = StockBlkGuard.restoreCleanStock(context, svc, selectedGame.packageName)
                                        val updated = StockBlkGuard.inspectGuardState(context, svc, selectedGame.packageName)
                                        withContext(Dispatchers.Main) {
                                            guardStatus = updated
                                            res.onSuccess { appendLog(it) }
                                                .onFailure { appendLog("Restore failed: ${it.message}") }
                                        }
                                    } else {
                                        val res = StockBlkGuard.ensureCleanStockBackup(
                                            context,
                                            svc,
                                            selectedGame.packageName,
                                            forceRecapture = true,
                                        )
                                        withContext(Dispatchers.Main) {
                                            res.onSuccess { updated ->
                                                guardStatus = updated
                                                appendLog("Recaptured clean stock backup (${updated.stockSha256.take(12)}…)")
                                            }.onFailure { err ->
                                                appendLog("Recapture failed: ${err.message}")
                                            }
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(
                                text = if (isHalfWiped) "Restore Clean Stock" else "Recapture Stock Backup",
                                color = if (isHalfWiped) Color(0xFFFCA5A5) else CobaltPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // Mods | Health Tab Switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("Mods", "Health").forEach { tab ->
                    val selected = activeTab == tab
                    Surface(
                        color = if (selected) CobaltPrimary else BgElevated,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (selected) CobaltPrimary else BorderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { activeTab = tab },
                    ) {
                        Text(
                            text = tab,
                            color = if (selected) Color.White else TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 12.dp),
                        )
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
                    // 1. Shizuku & mhy1 Keys Setup Card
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
                                text = "SHIZUKU STATIC .BLK ENGINE",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val shizukuText = when (val st = shizukuState) {
                                is ShizukuServiceState.Connected -> "Connected (UID ${st.uid})"
                                ShizukuServiceState.Binding -> "Binding blk_svc..."
                                ShizukuServiceState.PermissionNeeded -> "Running (permission needed)"
                                ShizukuServiceState.Offline -> "Not running"
                            }
                            Text(
                                text = "Shizuku: $shizukuText • mhy1_keys.json: ${if (keysPresent) "Ready" else "Missing"}",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Low-RAM (4 GB) ASTC",
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "Prefer ASTC texture transcoding for 4 GB devices",
                                        color = TextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                                Switch(
                                    checked = lowRamAstc,
                                    onCheckedChange = { checked ->
                                        lowRamAstc = checked
                                        ModStorage.setLowRamAstcEnabled(context, checked)
                                        appendLog("Low-RAM (4 GB) ASTC: ${if (checked) "ON" else "OFF"}")
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = CobaltPrimary,
                                        uncheckedTrackColor = BgElevated,
                                    ),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = {
                                        if (shizukuState == ShizukuServiceState.PermissionNeeded) {
                                            Shizuku.requestPermission(4040)
                                        } else {
                                            scope.launch { refreshBlkEngineState(selectedGame.packageName) }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = if (shizukuState == ShizukuServiceState.PermissionNeeded) "Grant Shizuku" else "Refresh Shizuku",
                                        color = TextPrimary,
                                        fontSize = 12.sp,
                                    )
                                }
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
                                                appendLog("KeyExtract: ${res.message} (sbox=${res.sboxCandidates}, xrefs=${res.xrefCount})")
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Extract Keys", color = Color.White, fontSize = 12.sp)
                                }
                            }
                            TextButton(
                                onClick = { importKeysLauncher.launch(arrayOf("application/json", "*/*")) },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            ) {
                                Text(
                                    text = "Import mhy1_keys.json (Manual Fallback)",
                                    color = CobaltPrimary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    // 2. Stock Backup & Recovery Guard Card
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (guardStatus?.state == StockState.HALF_WIPED) Color(0xFFEF4444) else BorderSubtle,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "STOCK BACKUP & RECOVERY GUARD",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = guardStatus?.message ?: "Checking stock guard...",
                                color = if (guardStatus?.state == StockState.HALF_WIPED) AmberWarn else TextPrimary,
                                fontSize = 12.sp,
                            )
                            val ver = guardStatus?.resVersionPersist.orEmpty()
                            if (ver.isNotBlank()) {
                                Text(
                                    text = "res_version_persist: $ver",
                                    color = TextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            Button(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        val svc = ShizukuBlkClient.getService(5000L)
                                        if (svc == null) {
                                            withContext(Dispatchers.Main) {
                                                appendLog("Restore failed: Shizuku UID 2000 not connected")
                                            }
                                            return@launch
                                        }
                                        val res = StockBlkGuard.restoreCleanStock(context, svc, selectedGame.packageName)
                                        val updated = StockBlkGuard.inspectGuardState(context, svc, selectedGame.packageName)
                                        withContext(Dispatchers.Main) {
                                            guardStatus = updated
                                            res.onSuccess { msg -> appendLog(msg) }
                                                .onFailure { err -> appendLog("Restore failed: ${err.message}") }
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AmberWarn),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Restore Clean Stock ZZZ",
                                    color = Color.Black,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    // 3. Block Engine Diagnostic & Reports Card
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
                                text = "DIAGNOSTICS & DEVICE HEALTH",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Button(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        withContext(Dispatchers.Main) {
                                            convertingStatus = "Running Block Engine Diagnostic..."
                                        }
                                        val res = BlockEngineDiagnostic.runAll(context, selectedGame.packageName)
                                        withContext(Dispatchers.Main) {
                                            convertingStatus = null
                                            lastDiagResult = res
                                            appendLog(res.summaryLine)
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Run Block Engine Diagnostic",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            if (lastDiagResult != null) {
                                Text(
                                    text = lastDiagResult!!.summaryLine,
                                    color = EmeraldSafe,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Button(
                                    onClick = { saveBlkDiagLauncher.launch("xxmi_blk_diag.txt") },
                                    colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = "Export Block Diagnostic Report",
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                            Button(
                                onClick = { saveReportLauncher.launch("xxmi_report.txt") },
                                colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Save Hook Report (xxmi_report.txt)",
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            } else {
                // Imported .xxmivk Bundles Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "MOD BUNDLES (${mods.size})",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                    Text(
                        text = "filesDir/xxmi/games/${selectedGame.shortName}",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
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
                                text = convertingStatus ?: "Converting...",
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

                // Mods List
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (mods.isEmpty()) {
                        item {
                            Surface(
                                color = BgCard,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, BorderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "No mods imported for ${selectedGame.shortName}. Tap + above to import a PC mod .zip or .xxmivk bundle.",
                                    color = TextSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    } else {
                        items(mods, key = { it.modId }) { mod ->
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
                                border = BorderStroke(1.dp, BorderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (previewBitmap != null) {
                                        Image(
                                            bitmap = previewBitmap,
                                            contentDescription = "${mod.displayName} preview",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp)),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = mod.displayName,
                                                color = TextPrimary,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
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
                                        val metaLine = if (mod.assetCount > 0 || mod.ruleCount > 0 || mod.varCount > 0) {
                                            "${mod.fileSizeBytes / 1024} KB • ${mod.assetCount} assets • ${mod.ruleCount} rules • ${mod.varCount} \$vars"
                                        } else {
                                            "${mod.fileSizeBytes / 1024} KB • sha256:${mod.sha256Short}"
                                        }
                                        Text(
                                            text = metaLine,
                                            color = TextSecondary,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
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
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = CobaltPrimary,
                                            uncheckedTrackColor = BgElevated,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bounded XXMI-VK Log Strip
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp),
            ) {
                LazyColumn(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(logs) { line ->
                        Text(
                            text = line,
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
    onProbeClick: () -> Unit,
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
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BgElevated)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp)),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Import .zip or .xxmivk",
                        tint = TextPrimary,
                    )
                }

                // Compact Probe CTA
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(BgElevated)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                        .clickable { onProbeClick() }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Probe",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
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

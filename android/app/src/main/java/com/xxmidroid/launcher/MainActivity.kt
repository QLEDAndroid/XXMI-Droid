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
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
    var loadouts by remember(selectedGame) {
        mutableStateOf(ModStorage.listLoadouts(context, selectedGame.packageName))
    }
    var activeLoadoutId by remember(selectedGame) { mutableStateOf<String?>(null) }
    var showSaveLoadoutDialog by remember { mutableStateOf(false) }
    var manageLoadoutTarget by remember { mutableStateOf<ModLoadout?>(null) }
    var searchQuery by remember(selectedGame) { mutableStateOf("") }
    var selectedFilterTag by remember(selectedGame) { mutableStateOf("All") }
    var pendingThumbModId by remember { mutableStateOf<String?>(null) }
    var catalogStatus by remember(selectedGame) {
        mutableStateOf(CatalogUpdater.getStatus(context, selectedGame.packageName))
    }
    var checkingCatalog by remember { mutableStateOf(false) }
    var launchCheckReport by remember { mutableStateOf<LaunchCheckReport?>(null) }
    var warningModalMod by remember { mutableStateOf<ImportedMod?>(null) }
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

    val activeCountsByPkg = remember(selectedGame, mods) {
        ModStorage.supportedGames.associate { game ->
            val count = if (game.packageName == selectedGame.packageName) {
                mods.count { it.enabled }
            } else {
                ModStorage.listMods(context, game.packageName).count { it.enabled }
            }
            game.packageName to count
        }
    }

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
        CatalogUpdater.checkAndUpdate(context, selectedGame.packageName, applyUpdate = false)
            .onSuccess { res ->
                catalogStatus = res.status
            }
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

    val thumbPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val modId = pendingThumbModId
        pendingThumbModId = null
        if (uri != null && modId != null) {
            val targetPkg = selectedGame.packageName
            scope.launch(Dispatchers.IO) {
                runCatching {
                    ModStorage.saveCustomPreviewThumbnail(context, targetPkg, modId, uri)
                    val refreshed = ModStorage.listMods(context, targetPkg)
                    withContext(Dispatchers.Main) {
                        mods = refreshed
                        showFeedback("Thumbnail updated")
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        showFeedback("Could not update thumbnail: ${err.message}")
                    }
                }
            }
        }
    }

    fun executeLaunch(target: GameTarget, currentMods: List<ImportedMod>) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val manifest = ModStorage.writeActiveManifestAtomic(
                    context,
                    target.packageName,
                    currentMods,
                )
                withContext(Dispatchers.Main) {
                    appendLog("Prepared ${currentMods.count { it.enabled }} active mod(s)")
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
                        enabledMods = currentMods,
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
    }

    if (showShizukuDialog) {
        AlertDialog(
            onDismissRequest = { showShizukuDialog = false },
            containerColor = BgCard,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("Shizuku Needed for Mods") },
            text = {
                Text(
                    "Shizuku is not running yet. Open Shizuku to enable mods and file protection, " +
                        "or launch ${selectedGame.displayName} without mods.",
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
                    Text("Connect Shizuku", color = CobaltPrimary)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showShizukuDialog = false
                        launchStockDirect(selectedGame, withShizukuPrep = false)
                    },
                ) {
                    Text("Launch Stock Game", color = AmberWarn)
                }
            },
        )
    }

    if (showSaveLoadoutDialog) {
        var nameInput by remember { mutableStateOf("") }
        val focusRequester = remember { FocusRequester() }
        val activeModsCount = mods.count { it.enabled }
        val activePresetsCount = mods.count { it.enabled && it.selectedVariant != "Default" }
        val canSave = nameInput.trim().isNotEmpty()
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        AlertDialog(
            onDismissRequest = { showSaveLoadoutDialog = false },
            containerColor = BgCard,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("Save Loadout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Saving $activeModsCount active mod(s) • $activePresetsCount preset(s)",
                        color = TextSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        singleLine = true,
                        placeholder = { Text("e.g. Daily Farm, Abyss, Stream Safe", color = TextSecondary) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = CobaltPrimary,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = BgElevated,
                            unfocusedContainerColor = BgElevated,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        val saved = ModStorage.saveLoadout(
                            context = context,
                            packageName = selectedGame.packageName,
                            name = nameInput,
                            mods = mods,
                        )
                        loadouts = ModStorage.listLoadouts(context, selectedGame.packageName)
                        activeLoadoutId = saved.id
                        showSaveLoadoutDialog = false
                        showFeedback("Saved loadout '${saved.name}'")
                    },
                ) {
                    Text(
                        text = "Save",
                        color = if (canSave) CobaltPrimary else TextSecondary.copy(alpha = 0.5f),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveLoadoutDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            },
        )
    }

    val inspectingWarnMod = warningModalMod
    if (inspectingWarnMod != null) {
        AlertDialog(
            onDismissRequest = { warningModalMod = null },
            containerColor = BgCard,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("Mod Warnings — ${inspectingWarnMod.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val items = inspectingWarnMod.warnings
                    if (items.isNotEmpty()) {
                        items.take(8).forEach { w ->
                            Text(
                                text = "• $w",
                                color = AmberWarn,
                                fontSize = 12.sp,
                            )
                        }
                        if (items.size > 8) {
                            Text(
                                text = "…and ${items.size - 8} more warning(s).",
                                color = TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                    } else {
                        Text(
                            text = "${inspectingWarnMod.warningCount} warning(s) were noted during import. This mod can still run normally.",
                            color = TextSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { warningModalMod = null }) {
                    Text("Close", color = CobaltPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }

    val editingLoadout = manageLoadoutTarget
    if (editingLoadout != null) {
        var renameInput by remember(editingLoadout.id) { mutableStateOf(editingLoadout.name) }
        AlertDialog(
            onDismissRequest = { manageLoadoutTarget = null },
            containerColor = BgCard,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text("Edit Loadout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = { renameInput = it },
                        singleLine = true,
                        label = { Text("Loadout Name", color = TextSecondary) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = CobaltPrimary,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = BgElevated,
                            unfocusedContainerColor = BgElevated,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = {
                            ModStorage.deleteLoadout(context, selectedGame.packageName, editingLoadout.id)
                            loadouts = ModStorage.listLoadouts(context, selectedGame.packageName)
                            if (activeLoadoutId == editingLoadout.id) activeLoadoutId = null
                            manageLoadoutTarget = null
                            showFeedback("Deleted loadout '${editingLoadout.name}'")
                        },
                    ) {
                        Text("Delete Loadout", color = RedError, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (ModStorage.renameLoadout(context, selectedGame.packageName, editingLoadout.id, renameInput)) {
                            loadouts = ModStorage.listLoadouts(context, selectedGame.packageName)
                            showFeedback("Renamed loadout to '${renameInput.trim()}'")
                        }
                        manageLoadoutTarget = null
                    },
                ) {
                    Text("Save Name", color = CobaltPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { manageLoadoutTarget = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            },
        )
    }

    val activeReport = launchCheckReport
    if (activeReport != null) {
        AlertDialog(
            onDismissRequest = { launchCheckReport = null },
            containerColor = BgCard,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = { Text(activeReport.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(activeReport.message, fontSize = 13.sp)
                    if (activeReport.conflicts.isNotEmpty()) {
                        activeReport.conflicts.take(3).forEach { conflict ->
                            Text(
                                text = "• ${conflict.slotTag}: ${conflict.modNames.joinToString(" vs ")}",
                                color = AmberWarn,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                when (activeReport.primaryIssue) {
                    LaunchIssueKind.HALF_WIPED -> {
                        TextButton(
                            onClick = {
                                launchCheckReport = null
                                scope.launch(Dispatchers.IO) {
                                    val svc = ShizukuBlkClient.getService(5000L)
                                    if (svc == null) {
                                        withContext(Dispatchers.Main) { showFeedback("Please connect Shizuku first") }
                                        return@launch
                                    }
                                    val res = StockBlkGuard.restoreCleanStock(context, svc, selectedGame.packageName)
                                    val updated = StockBlkGuard.inspectGuardState(context, svc, selectedGame.packageName)
                                    withContext(Dispatchers.Main) {
                                        guardStatus = updated
                                        res.onSuccess { showFeedback("Original game files restored") }
                                            .onFailure { showFeedback("Restore failed: ${it.message}") }
                                    }
                                }
                            },
                        ) {
                            Text("Restore Original Files", color = RedError, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    LaunchIssueKind.GAME_UPDATED -> {
                        TextButton(
                            onClick = {
                                launchCheckReport = null
                                scope.launch(Dispatchers.IO) {
                                    val svc = ShizukuBlkClient.getService(5000L)
                                    if (svc == null) {
                                        withContext(Dispatchers.Main) { showFeedback("Please connect Shizuku first") }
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
                                            showFeedback("Clean backup refreshed")
                                        }.onFailure { err ->
                                            showFeedback("Backup update failed: ${err.message}")
                                        }
                                    }
                                }
                            },
                        ) {
                            Text("Refresh Clean Backup", color = AmberWarn, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    LaunchIssueKind.SHIZUKU_DISCONNECTED -> {
                        TextButton(
                            onClick = {
                                launchCheckReport = null
                                if (shizukuState == ShizukuServiceState.PermissionNeeded) {
                                    Shizuku.requestPermission(4040)
                                } else {
                                    val shizukuIntent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                    if (shizukuIntent != null) {
                                        context.startActivity(shizukuIntent)
                                    } else {
                                        showShizukuDialog = true
                                    }
                                }
                            },
                        ) {
                            Text("Connect Shizuku", color = CobaltPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    LaunchIssueKind.SLOT_CONFLICT -> {
                        TextButton(
                            onClick = {
                                val toDisable = activeReport.conflicts
                                    .flatMap { it.modIds.drop(1) }
                                    .toSet()
                                launchCheckReport = null
                                ModStorage.setModsEnabled(context, selectedGame.packageName, toDisable, false)
                                val refreshed = ModStorage.listMods(context, selectedGame.packageName)
                                mods = refreshed
                                showFeedback("Kept first mod in each slot; launching...")
                                executeLaunch(selectedGame, refreshed)
                            },
                        ) {
                            Text("Keep Only First", color = CobaltPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    else -> Unit
                }
            },
            dismissButton = {
                when (activeReport.primaryIssue) {
                    LaunchIssueKind.SHIZUKU_DISCONNECTED -> {
                        TextButton(
                            onClick = {
                                launchCheckReport = null
                                launchStockDirect(selectedGame, withShizukuPrep = false)
                            },
                        ) {
                            Text("Launch Stock Game", color = AmberWarn)
                        }
                    }

                    LaunchIssueKind.SLOT_CONFLICT -> {
                        TextButton(
                            onClick = {
                                launchCheckReport = null
                                executeLaunch(selectedGame, mods)
                            },
                        ) {
                            Text("Launch Anyway", color = AmberWarn)
                        }
                    }

                    else -> {
                        TextButton(onClick = { launchCheckReport = null }) {
                            Text("Cancel", color = TextSecondary)
                        }
                    }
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
                activeCountsByPkg = activeCountsByPkg,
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
                    val isZygiskReady = envStatus.isRooted && envStatus.zygiskActive
                    val shizukuReady = shizukuState is ShizukuServiceState.Connected ||
                        ShizukuBlkClient.hasShizukuPermission()
                    val report = PreLaunchInspector.inspect(
                        mods = mods,
                        guardStatus = guardStatus,
                        isZygiskReady = isZygiskReady,
                        shizukuReady = shizukuReady,
                        isGameInstalled = isInstalled,
                    )
                    if (report.status == LaunchCheckStatus.READY) {
                        executeLaunch(selectedGame, mods)
                    } else if (report.primaryIssue == LaunchIssueKind.MOD_WARNINGS) {
                        showFeedback(report.message)
                        executeLaunch(selectedGame, mods)
                    } else {
                        launchCheckReport = report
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
                val isCleanStock = activeGuard?.state == StockState.CLEAN_STOCK
                val setupAndCatalogCard: @Composable () -> Unit = {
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
                                    .widthIn(max = 560.dp)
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
                            HorizontalDivider(color = BorderSubtle)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Asset Catalog",
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${catalogStatus.entryCount} entries • ${formatCatalogTimestamp(catalogStatus.updatedAtMs)}",
                                        color = TextSecondary,
                                        fontSize = 12.sp,
                                    )
                                }
                                if (catalogStatus.updateAvailable) {
                                    Text(
                                        text = "Update available",
                                        color = AmberWarn,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(AmberWarn.copy(alpha = 0.16f))
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    if (!checkingCatalog) {
                                        checkingCatalog = true
                                        scope.launch {
                                            val res = CatalogUpdater.checkAndUpdate(
                                                context = context,
                                                packageName = selectedGame.packageName,
                                                applyUpdate = true,
                                            )
                                            checkingCatalog = false
                                            res.onSuccess { updateRes ->
                                                catalogStatus = updateRes.status
                                                showFeedback(updateRes.message)
                                            }.onFailure { err ->
                                                showFeedback("Catalog check failed: ${err.message}")
                                            }
                                        }
                                    }
                                },
                                enabled = !checkingCatalog,
                                colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text(
                                    text = if (checkingCatalog) "Checking Catalog..." else "Check Catalog Update",
                                    color = TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                val safetyCard: @Composable () -> Unit = {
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
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = when {
                                        isHalfWiped -> RedError
                                        isCleanStock -> BgElevated
                                        else -> AmberWarn
                                    },
                                ),
                                border = if (isCleanStock) BorderStroke(1.dp, EmeraldSafe.copy(alpha = 0.45f)) else null,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text(
                                    text = "Restore Original Files",
                                    color = when {
                                        isHalfWiped -> Color.White
                                        isCleanStock -> EmeraldSafe
                                        else -> Color.Black
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                val diagnosticsCard: @Composable () -> Unit = {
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
                                    .widthIn(max = 560.dp)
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
                                        .widthIn(max = 560.dp)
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
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp),
                            ) {
                                Text("Save Hook Report", color = TextPrimary, fontSize = 13.sp)
                            }
                        }
                    }
                }

                val techDetailsCard: @Composable () -> Unit = {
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

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 72.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isTablet) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                setupAndCatalogCard()
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                safetyCard()
                                diagnosticsCard()
                                techDetailsCard()
                            }
                        }
                    } else {
                        setupAndCatalogCard()
                        safetyCard()
                        diagnosticsCard()
                        techDetailsCard()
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

                AnimatedVisibility(
                    visible = convertingStatus != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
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

                // Loadouts Chip Bar (1-tap profile switch + Save Current)
                if (mods.isNotEmpty() || loadouts.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Loadouts",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Surface(
                            color = BgElevated,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, CobaltPrimary.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 38.dp)
                                .clickable { showSaveLoadoutDialog = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Save current loadout",
                                    tint = CobaltPrimary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Save",
                                    color = CobaltPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        loadouts.forEach { loadout ->
                            val isSelected = activeLoadoutId == loadout.id
                            Surface(
                                color = if (isSelected) CobaltPrimary else BgElevated,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, if (isSelected) CobaltPrimary else BorderSubtle),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 38.dp)
                                    .clickable {
                                        val applied = ModStorage.applyLoadout(
                                            context = context,
                                            packageName = selectedGame.packageName,
                                            loadout = loadout,
                                        )
                                        mods = applied
                                        activeLoadoutId = loadout.id
                                        showFeedback("Applied '${loadout.name}'")
                                    },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                ) {
                                    Text(
                                        text = loadout.name,
                                        color = if (isSelected) Color.White else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                    if (!loadout.isBuiltIn) {
                                        Icon(
                                            imageVector = Icons.Default.Edit,
                                            contentDescription = "Edit ${loadout.name}",
                                            tint = if (isSelected) Color.White else TextSecondary,
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clickable { manageLoadoutTarget = loadout },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Search & Character/Slot Filter Bar
                if (mods.isNotEmpty()) {
                    val derivedTags = remember(mods) {
                        listOf("All", "Active") + mods
                            .flatMap { ModStorage.extractModFilterTags(it) }
                            .distinct()
                            .sorted()
                    }
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        placeholder = { Text("Search mods or characters...", color = TextSecondary, fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = CobaltPrimary,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = BgCard,
                            unfocusedContainerColor = BgCard,
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        derivedTags.forEach { tag ->
                            val isSelected = selectedFilterTag == tag
                            Surface(
                                color = if (isSelected) CobaltPrimary else BgElevated,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, if (isSelected) CobaltPrimary else BorderSubtle),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 36.dp)
                                    .clickable { selectedFilterTag = tag },
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = tag,
                                        color = if (isSelected) Color.White else TextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                }
                            }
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

                val filteredMods = remember(mods, searchQuery, selectedFilterTag) {
                    val q = searchQuery.trim().lowercase()
                    mods.filter { mod ->
                        val matchesQuery = q.isEmpty() ||
                            mod.displayName.lowercase().contains(q) ||
                            mod.selectedVariant.lowercase().contains(q) ||
                            mod.targetBundleTags.any { it.lowercase().contains(q) }
                        val matchesTag = when (selectedFilterTag) {
                            "All" -> true
                            "Active" -> mod.enabled
                            else -> ModStorage.extractModFilterTags(mod)
                                .any { it.equals(selectedFilterTag, ignoreCase = true) }
                        }
                        matchesQuery && matchesTag
                    }
                }

                // Mods Grid (2 columns on tablets >= 600dp, 1 column on phones)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (isTablet) 2 else 1),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 72.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (mods.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val step1Done = isZygiskReady || shizukuState is ShizukuServiceState.Connected
                            Surface(
                                color = BgCard,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, BorderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(
                                        text = "Get Started with ${selectedGame.displayName}",
                                        color = TextPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "Follow these 3 quick steps to safely run your first mod.",
                                        color = TextSecondary,
                                        fontSize = 13.sp,
                                    )

                                    // Step 1
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(if (step1Done) EmeraldSafe.copy(alpha = 0.2f) else BgElevated),
                                        ) {
                                            if (step1Done) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = "Done",
                                                    tint = EmeraldSafe,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            } else {
                                                Text("1", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Connect Shizuku", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                            Text(
                                                text = if (step1Done) "Connected and ready" else "Needed so the launcher can back up and protect game files",
                                                color = if (step1Done) EmeraldSafe else TextSecondary,
                                                fontSize = 12.sp,
                                            )
                                        }
                                        if (!step1Done) {
                                            TextButton(
                                                onClick = {
                                                    if (shizukuState == ShizukuServiceState.PermissionNeeded) {
                                                        Shizuku.requestPermission(4040)
                                                    } else if (ShizukuBlkClient.isShizukuAvailable()) {
                                                        scope.launch { refreshBlkEngineState(selectedGame.packageName) }
                                                    } else {
                                                        showShizukuDialog = true
                                                    }
                                                },
                                            ) {
                                                Text("Connect", color = CobaltPrimary, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }

                                    // Step 2
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(BgElevated),
                                        ) {
                                            Text("2", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Import Your First Mod", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                            Text("Pick a PC mod .zip or converted mod file from your device", color = TextSecondary, fontSize = 12.sp)
                                        }
                                    }

                                    // Step 3
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(BgElevated),
                                        ) {
                                            Text("3", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Pick Preset & Play", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                            Text("Choose an outfit preset on any mod card and tap Play", color = TextSecondary, fontSize = 12.sp)
                                        }
                                    }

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
                                        Text("Import Your First Mod", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    } else if (filteredMods.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Surface(
                                color = BgCard,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, BorderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "No mods match your current search or filter.",
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Button(
                                        onClick = {
                                            searchQuery = ""
                                            selectedFilterTag = "All"
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = BgElevated),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                                    ) {
                                        Text("Clear Filters", color = TextPrimary, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    } else {
                        items(filteredMods, key = { it.modId }) { mod ->
                            val conflictingMods = slotConflictsByModId[mod.modId].orEmpty()
                            val hasConflict = conflictingMods.isNotEmpty()
                            val previewBitmap = remember(mod.previewFile?.absolutePath, mod.previewFile?.lastModified()) {
                                mod.previewFile?.let { file ->
                                    runCatching {
                                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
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
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(52.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(BgElevated)
                                                .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                                                .clickable {
                                                    pendingThumbModId = mod.modId
                                                    thumbPickerLauncher.launch(arrayOf("image/*"))
                                                },
                                        ) {
                                            if (previewBitmap != null) {
                                                Image(
                                                    bitmap = previewBitmap,
                                                    contentDescription = "${mod.displayName} thumbnail — tap to change",
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Default.Image,
                                                    contentDescription = "Set thumbnail for ${mod.displayName}",
                                                    tint = TextSecondary,
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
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
                                                            .clickable { warningModalMod = mod }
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
                                                        activeLoadoutId = null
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
                                                activeLoadoutId = null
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
                                                            activeLoadoutId = null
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
    activeCountsByPkg: Map<String, Int>,
    onSelectGame: (GameTarget) -> Unit,
    onImportClick: () -> Unit,
    onPlayClick: () -> Unit,
) {
    Column(modifier = Modifier.background(BgCanvas)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Visual Game Switcher Tiles (ZZZ, GI, HSR, WuWa, Test) with active mod counts
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModStorage.supportedGames.forEach { game ->
                    val isSelected = game.packageName == selectedGame.packageName
                    val activeCount = activeCountsByPkg[game.packageName] ?: 0
                    Surface(
                        color = if (isSelected) CobaltPrimary else BgElevated,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, if (isSelected) CobaltPrimary else BorderSubtle),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 42.dp)
                            .clickable { onSelectGame(game) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = game.uiLabel,
                                color = if (isSelected) Color.White else TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            if (activeCount > 0) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            if (isSelected) Color.White.copy(alpha = 0.22f)
                                            else CobaltPrimary.copy(alpha = 0.22f),
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = activeCount.toString(),
                                        color = if (isSelected) Color.White else CobaltPrimary,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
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
                        .size(44.dp)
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
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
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

private fun formatCatalogTimestamp(updatedAtMs: Long): String {
    if (updatedAtMs <= 0L) return "Not checked yet"
    val diffSec = ((System.currentTimeMillis() - updatedAtMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "Updated just now"
        diffSec < 3600L -> "Updated ${diffSec / 60L}m ago"
        diffSec < 86400L -> "Updated ${diffSec / 3600L}h ago"
        else -> "Updated ${diffSec / 86400L}d ago"
    }
}

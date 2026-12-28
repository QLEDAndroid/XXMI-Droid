package com.xxmidroid.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

class GameContainerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val targetPkg = intent.getStringExtra("target_package") ?: "unknown"
        val manifestPath = intent.getStringExtra("manifest_path") ?: ""

        startService(Intent(this, GameContainerService::class.java))

        setContent {
            ContainerHostScreen(
                targetPkg = targetPkg,
                manifestPath = manifestPath,
            )
        }
    }
}

@Composable
private fun ContainerHostScreen(
    targetPkg: String,
    manifestPath: String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ipcClient = remember { XxmiIpcClient() }

    var gpuName by remember { mutableStateOf("probing...") }
    var gipaHits by remember { mutableStateOf(0L) }
    var gdpaHits by remember { mutableStateOf(0L) }
    var hooksOk by remember { mutableStateOf(false) }
    var shErrMsg by remember { mutableStateOf("") }
    var loadedBundles by remember { mutableStateOf(0) }
    var totalRules by remember { mutableStateOf(0) }
    var totalVars by remember { mutableStateOf(0) }
    var ipcRunning by remember { mutableStateOf(false) }
    var ipcHelloPid by remember { mutableStateOf(-1) }
    var varEntries by remember { mutableStateOf<List<IpcVarEntry>>(emptyList()) }
    var drawerExpanded by remember { mutableStateOf(true) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var rawInitJson by remember { mutableStateOf<String?>(null) }
    var rawProbeJson by remember { mutableStateOf<String?>(null) }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    val saveReportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            exportStatus = "Saving xxmi_report.txt..."
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val bytes = ReportExporter.writeReportToUri(
                        context = context,
                        uri = uri,
                        initJson = rawInitJson,
                        probeJson = rawProbeJson,
                    )
                    exportStatus = "Saved xxmi_report.txt ($bytes B)"
                }.onFailure { err ->
                    exportStatus = "Export failed: ${err.message}"
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { ipcClient.close() }
    }

    LaunchedEffect(manifestPath) {
        withContext(Dispatchers.IO) {
            runCatching {
                val initRaw = XxmiNativeBridge.nativeInitRuntime(manifestPath)
                rawInitJson = initRaw
                val initJson = JSONObject(initRaw)
                hooksOk = initJson.optBoolean("hooks_ok", false)
                shErrMsg = initJson.optString("sh_err_msg", "")
                ipcRunning = initJson.optBoolean("ipc_running", false)
                loadedBundles = initJson.optInt("loaded_bundles", 0)
                totalRules = initJson.optInt("total_rules", 0)
                totalVars = initJson.optInt("total_vars", 0)

                val probeRaw = XxmiNativeBridge.nativeRunVulkanProbe()
                rawProbeJson = probeRaw
                val probeJson = JSONObject(probeRaw)
                gpuName = probeJson.optString("gpu_name", "unavailable")
                gipaHits = probeJson.optLong("gipa_hits", 0L)
                gdpaHits = probeJson.optLong("gdpa_hits", 0L)
                hooksOk = probeJson.optBoolean("hooks_ok", hooksOk)
                val probeErr = probeJson.optString("sh_err_msg", "")
                if (probeErr.isNotBlank()) shErrMsg = probeErr

                val ack = ipcClient.hello()
                if (ack != null) {
                    ipcHelloPid = ack.optInt("pid", -1)
                    varEntries = ipcClient.getVars()
                }
            }.onFailure { err ->
                statusError = err.message ?: "Native init failed"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1017))
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = ":game Container Host",
            color = Color(0xFF3B82F6),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Target: $targetPkg",
            color = Color(0xFFF1F5F9),
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
        )

        if (statusError != null) {
            Surface(
                color = Color(0xFF1F1215),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Color(0xFFEF4444)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Error: $statusError",
                    color = Color(0xFFEF4444),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Vulkan + ShadowHook Probe Card
        Surface(
            color = Color(0xFF131822),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF252E3F)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "VULKAN & SHADOWHOOK PROBE",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "GPU: $gpuName",
                    color = Color(0xFFF1F5F9),
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "hooks_ok=$hooksOk | gipa_hits=$gipaHits | gdpa_hits=$gdpaHits",
                    color = if (hooksOk) Color(0xFF10B981) else Color(0xFFF59E0B),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
                if (!hooksOk && shErrMsg.isNotBlank()) {
                    Text(
                        text = "shadowhook: $shErrMsg",
                        color = Color(0xFFEF4444),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        // mmap Runtime & IPC Card
        Surface(
            color = Color(0xFF131822),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF252E3F)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "MMAP RUNTIME & @XXMI_DROID_IPC",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "bundles=$loadedBundles | rules=$totalRules | vars=$totalVars",
                    color = Color(0xFFF1F5F9),
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "ipc_running=$ipcRunning | hello_pid=$ipcHelloPid",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        // Collapsible In-Container Look & Options Drawer
        Surface(
            color = Color(0xFF131822),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF252E3F)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { drawerExpanded = !drawerExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Look & Options (${varEntries.size} \$vars)",
                        color = Color(0xFFF1F5F9),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(
                        imageVector = if (drawerExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = "Toggle Look & Options",
                        tint = Color(0xFF94A3B8),
                    )
                }

                AnimatedVisibility(visible = drawerExpanded) {
                    Column(
                        modifier = Modifier.padding(top = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (varEntries.isEmpty()) {
                            Text(
                                text = "No \$var entries in active bundles. Import & enable a .xxmivk mod to adjust options live.",
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp,
                            )
                        } else {
                            varEntries.forEachIndexed { idx, entry ->
                                val minV = entry.min
                                val maxV = if (entry.max > entry.min) entry.max else entry.min + 1f
                                val stepCount = if (entry.step > 0f && maxV > minV) {
                                    (((maxV - minV) / entry.step).roundToInt() - 1).coerceIn(0, 100)
                                } else 0

                                Column {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = entry.name,
                                            color = Color(0xFFF1F5F9),
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                        Text(
                                            text = "%.2f".format(entry.value),
                                            color = Color(0xFF3B82F6),
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                    Slider(
                                        value = entry.value.coerceIn(minV, maxV),
                                        onValueChange = { nextVal ->
                                            val updated = varEntries.toMutableList()
                                            updated[idx] = entry.copy(value = nextVal)
                                            varEntries = updated
                                            scope.launch(Dispatchers.IO) {
                                                ipcClient.setVar(entry.bundleIdx, entry.varId, nextVal)
                                            }
                                        },
                                        valueRange = minV..maxV,
                                        steps = stepCount,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color(0xFF3B82F6),
                                            activeTrackColor = Color(0xFF3B82F6),
                                            inactiveTrackColor = Color(0xFF1B2230),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = { saveReportLauncher.launch("xxmi_report.txt") },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Save Report (xxmi_report.txt)",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (exportStatus != null) {
            Text(
                text = exportStatus!!,
                color = Color(0xFF10B981),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

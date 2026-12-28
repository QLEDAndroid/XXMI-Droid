package com.xxmidroid.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class GameContainerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val libStatus = runCatching {
            System.loadLibrary("xxmi_vk")
            "libxxmi_vk.so loaded (arm64-v8a)"
        }.getOrElse { err ->
            "libxxmi_vk.so load failed: ${err.message}"
        }

        val targetPkg = intent.getStringExtra("target_package") ?: "unknown"
        val manifestPath = intent.getStringExtra("manifest_path") ?: "none"

        startService(Intent(this, GameContainerService::class.java))

        setContent {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0D1017))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    text = ":game Container Host (Phase 1)",
                    color = Color(0xFF3B82F6),
                    fontSize = 18.sp,
                )
                Text(
                    text = "Target: $targetPkg",
                    color = Color(0xFFF1F5F9),
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "Native: $libStatus",
                    color = Color(0xFF10B981),
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "Manifest: $manifestPath",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

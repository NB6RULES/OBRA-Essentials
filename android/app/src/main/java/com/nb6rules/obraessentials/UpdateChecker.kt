package com.nb6rules.obraessentials

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

/** Checks android/latest.json on GitHub and offers the newer APK. */
object UpdateChecker {
    private const val LATEST = "https://raw.githubusercontent.com/NB6RULES/OBRA-Essentials/main/android/latest.json"
    private val available = mutableStateOf<JSONObject?>(null)

    fun check(ctx: Context) {
        thread {
            runCatching {
                val j = JSONObject(URL(LATEST).readText())
                if (j.getInt("build") > BuildConfig.VERSION_CODE) available.value = j
            }
        }
    }

    @Composable
    fun Banner() {
        val j = available.value ?: return
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { available.value = null },
            title = { Text("Update available") },
            text = { Text("OBRA Essentials ${j.optString("version")} (build ${j.optInt("build")}) is out.\n\n${j.optString("notes")}") },
            confirmButton = {
                TextButton({
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(j.getString("url"))))
                    available.value = null
                }) { Text("Download") }
            },
            dismissButton = { TextButton({ available.value = null }) { Text("Later") } },
        )
    }
}

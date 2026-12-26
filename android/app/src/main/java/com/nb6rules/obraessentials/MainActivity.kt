package com.nb6rules.obraessentials

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.nb6rules.obraessentials.cones.ConesScreen
import com.nb6rules.obraessentials.farlink.FarLinkScreen
import com.nb6rules.obraessentials.gps.GpsScreen
import com.nb6rules.obraessentials.tools.ToolsScreen
import com.nb6rules.obraessentials.viewer.ModelsScreen

class MainActivity : ComponentActivity() {
    /** A zip opened from a file manager, waiting for the GPS tab to import it. */
    val pendingImport = mutableStateOf<Uri?>(null)
    private val tab = mutableIntStateOf(0)
    /** A web page or zipped site opened from another app, waiting for the HTML viewer. */
    private val pendingPage = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        setContent {
            ObraTheme {
                val tabs = listOf<Pair<String, ImageVector>>(
                    "Cones" to Icons.Filled.ChangeHistory, "GPS" to Icons.Filled.Navigation,
                    "3D" to Icons.Filled.ViewInAr, "FarLink" to Icons.Filled.Bolt, "Tools" to Icons.Filled.Build,
                )
                Scaffold(
                    containerColor = Theme.bg,
                    bottomBar = {
                        NavigationBar(containerColor = Theme.surface) {
                            tabs.forEachIndexed { i, (label, icon) ->
                                NavigationBarItem(selected = tab.intValue == i, onClick = { tab.intValue = i },
                                    icon = { Icon(icon, label) }, label = { Text(label) })
                            }
                        }
                    },
                ) { pad ->
                    Box(Modifier.padding(pad).fillMaxSize()) {
                        UpdateChecker.Banner()
                        when (tab.intValue) {
                            0 -> ConesScreen()
                            1 -> GpsScreen(pendingImport)
                            2 -> ModelsScreen()
                            3 -> FarLinkScreen()
                            else -> ToolsScreen(pendingPage)
                        }
                    }
                }
            }
        }
        UpdateChecker.check(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        val type = intent.type ?: contentResolver.getType(uri)
        if (type == "text/html" || type == "application/xhtml+xml") { pendingPage.value = uri; tab.intValue = 4 }
        else { pendingImport.value = uri; tab.intValue = 1 }
    }
}

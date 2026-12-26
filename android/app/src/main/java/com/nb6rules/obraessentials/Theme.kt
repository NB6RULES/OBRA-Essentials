package com.nb6rules.obraessentials

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Theme {
    val accent = Color(0xFFFF6B12)
    val accentDeep = Color(0xFFED2938)
    val surface = Color(0xFF1B1C21)
    val surfaceHigh = Color(0xFF26282E)
    val stroke = Color(0x14FFFFFF)
    val bg = Color(0xFF0B0C0F)
    val accentGradient = Brush.linearGradient(listOf(accent, accentDeep))
}

@Composable
fun ObraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Theme.accent, secondary = Theme.accent, background = Theme.bg,
            surface = Theme.surface, surfaceVariant = Theme.surfaceHigh,
        ),
        content = content,
    )
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .background(Theme.surface, shape)
            .border(1.dp, Theme.stroke, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(text.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp,
        color = Color.White.copy(alpha = 0.6f))
}

@Composable
fun StatTile(title: String, value: String, unit: String = "", modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.background(Theme.surface, shape).border(1.dp, Theme.stroke, shape).padding(12.dp)) {
        Text(title, fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f), maxLines = 1)
        Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (unit.isNotEmpty()) Text(" $unit", fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f))
        }
    }
}

@Composable
fun AccentButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier, enabled = enabled, colors = ButtonDefaults.buttonColors(containerColor = Theme.accent)) {
        Text(text, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

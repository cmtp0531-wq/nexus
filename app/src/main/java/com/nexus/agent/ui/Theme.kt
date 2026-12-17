package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object NexusColors {
    val Bg = Color(0xFF070B14)
    val Panel = Color(0xFF0E1626)
    val Panel2 = Color(0xFF142036)
    val Line = Color(0xFF1F2E4A)
    val Cyan = Color(0xFF22D3EE)
    val Violet = Color(0xFFA78BFA)
    val Green = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Red = Color(0xFFF87171)
    val Text = Color(0xFFE6F7FF)
    val Dim = Color(0xFF8BA3C7)
}

private val scheme = darkColorScheme(
    primary = NexusColors.Cyan,
    onPrimary = Color(0xFF00131A),
    secondary = NexusColors.Violet,
    onSecondary = Color(0xFF14092E),
    background = NexusColors.Bg,
    onBackground = NexusColors.Text,
    surface = NexusColors.Panel,
    onSurface = NexusColors.Text,
    surfaceVariant = NexusColors.Panel2,
    onSurfaceVariant = NexusColors.Dim,
    surfaceContainer = NexusColors.Panel,
    surfaceContainerHigh = NexusColors.Panel2,
    surfaceContainerHighest = NexusColors.Panel2,
    outline = NexusColors.Line,
    error = NexusColors.Red,
)

@Composable
fun NexusTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun SectionCard(title: String, subtitle: String? = null, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = NexusColors.Panel),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = NexusColors.Text)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 13.sp, color = NexusColors.Dim)
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.15f))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun StatusDot(on: Boolean, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(if (on) NexusColors.Green else NexusColors.Red))
        Text(label, fontSize = 13.sp, color = NexusColors.Dim)
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String) {
    Column(Modifier.padding(bottom = 8.dp)) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Black, color = NexusColors.Text)
        Text(subtitle, fontSize = 14.sp, color = NexusColors.Dim)
    }
}

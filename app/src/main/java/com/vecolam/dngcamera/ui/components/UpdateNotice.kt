package com.vecolam.dngcamera.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vecolam.dngcamera.R
import com.vecolam.dngcamera.data.AppInfo
import com.vecolam.dngcamera.data.AppUpdate
import com.vecolam.dngcamera.data.UpdateChecker
import com.vecolam.dngcamera.ui.theme.RawAmber
import com.vecolam.dngcamera.ui.theme.RawSurfaceDark
import com.vecolam.dngcamera.ui.theme.RawSurfaceVariant

private val UpdateGreen = Color(0xFF4CD964)

/** Green dot on the settings icon while a new version waits. */
@Composable
internal fun UpdateDot(modifier: Modifier = Modifier) {
    val state by UpdateChecker.state.collectAsState()
    if (state.showDot) {
        Box(
            modifier = modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(UpdateGreen)
                .border(1.dp, Color.Black, CircleShape)
                .testTag("update_dot")
        )
    }
}

/** Strip at the top of Settings; a tap shows what is new and the download. */
@Composable
internal fun UpdateStrip(modifier: Modifier = Modifier) {
    val state by UpdateChecker.state.collectAsState()
    val update = state.update ?: return
    var open by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(UpdateGreen.copy(alpha = 0.14f))
            .border(1.dp, UpdateGreen.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .clickable { open = true }
            .testTag("update_strip")
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(UpdateGreen))
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            stringResource(R.string.update_available, AppInfo.displayVersion(update.version)),
            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = UpdateGreen, modifier = Modifier.size(20.dp))
    }
    if (open) UpdateBubble(update, onClose = { open = false })
}

@Composable
private fun UpdateBubble(update: AppUpdate, onClose: () -> Unit) {
    val context = LocalContext.current
    AppDialog(onDismissRequest = onClose) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(RawSurfaceDark)
                .padding(18.dp)
        ) {
            Text(
                stringResource(R.string.update_available, AppInfo.displayVersion(update.version)),
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            // Long notes scroll inside, the buttons stay visible (also in landscape)
            Column(
                modifier = Modifier.weight(1f, fill = false).heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                update.notes.lines().filter { it.isNotBlank() }.forEach { line ->
                    Text(line.replace(Regex("^\\s*[-*] "), "• "), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
            Text(
                stringResource(R.string.update_all_changes),
                color = RawAmber, fontSize = 12.sp,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { openLink(context, AppInfo.PROJECT_URL + "/blob/main/CHANGELOG.md") }
                    .padding(vertical = 10.dp)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BubbleButton(stringResource(R.string.update_later), RawSurfaceVariant, Color.White, Modifier.weight(1f)) {
                    UpdateChecker.dismiss(context)
                    onClose()
                }
                BubbleButton(stringResource(R.string.update_download), UpdateGreen, Color.Black, Modifier.weight(1f)) {
                    openLink(context, update.apkUrl)
                    onClose()
                }
            }
        }
    }
}

@Composable
private fun BubbleButton(text: String, background: Color, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: Exception) {
        android.widget.Toast.makeText(context, R.string.update_no_browser, android.widget.Toast.LENGTH_LONG).show()
    }
}

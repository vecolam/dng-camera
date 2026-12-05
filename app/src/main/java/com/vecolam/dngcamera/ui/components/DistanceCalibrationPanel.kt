package com.vecolam.dngcamera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.vecolam.dngcamera.R
import com.vecolam.dngcamera.camera.DISTANCE_CALIBRATION_TARGETS_CM
import com.vecolam.dngcamera.camera.DistanceCalibrationSession
import com.vecolam.dngcamera.ui.theme.RawAmber
import com.vecolam.dngcamera.ui.theme.RawDarkBackground
import kotlinx.coroutines.delay
import java.util.Locale

/** Distance calibration: replaces the controls below the viewfinder, so the image and the loupe stay free. */
@Composable
fun DistanceCalibrationPanel(
    session: DistanceCalibrationSession,
    readReportedDpt: () -> Float?,
    onSavePoint: (Float) -> Unit,
    onSkip: () -> Unit,
    onCancel: () -> Unit,
    onRedo: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    var reportedDpt by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            reportedDpt = readReportedDpt()
            delay(150)
        }
    }

    BoxWithConstraints(modifier = modifier) {
        // The side panel in landscape is narrow: the two values go below each other there
        val isNarrow = maxWidth < NARROW_PANEL_WIDTH
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (session.isSummary) {
                CalibrationSummary(session, onCancel, onRedo, onFinish)
            } else {
                CalibrationStep(session, reportedDpt, isNarrow, onSavePoint, onSkip, onCancel)
            }
        }
    }
}

@Composable
private fun CalibrationStep(
    session: DistanceCalibrationSession,
    reportedDpt: Float?,
    isNarrow: Boolean,
    onSavePoint: (Float) -> Unit,
    onSkip: () -> Unit,
    onCancel: () -> Unit
) {
    val target = DISTANCE_CALIBRATION_TARGETS_CM[session.step]
    // When a single point is recalibrated, its current distance is offered
    val initialCm = session.results.getOrNull(session.step)?.realCm ?: target
    if (session.results.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        session.results.indices.forEach { i ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (session.singleSlot?.let { it == i } ?: (i <= session.step)) RawAmber else Color.White.copy(alpha = 0.15f))
            )
        }
    }
    val closestWord = stringResource(R.string.calibration_closest_word)
    Text(
        text = if (session.results.size == 1) stringResource(R.string.calibration_closest_title, session.lensLabel)
            else stringResource(
                R.string.calibration_point_title,
                session.step + 1,
                if (target == null) closestWord else formatCalibrationCm(initialCm ?: target),
                session.lensLabel
            ),
        color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold
    )
    var input by remember(session.step) { mutableStateOf(initialCm?.let { formatCalibrationInput(it) } ?: "") }
    val measuredCm = parseCalibrationCm(input)
    var isEditingMeasured by remember { mutableStateOf(false) }
    val phoneSays: @Composable RowScope.() -> Unit = {
        Text(stringResource(R.string.calibration_phone_says), color = Color.White, fontSize = 12.sp)
        Text(
            text = reportedDpt?.let { String.format(Locale.US, "%.2f dpt", it) } ?: "--",
            color = RawAmber, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f)
        )
    }
    val measured: @Composable RowScope.() -> Unit = {
        Text(stringResource(R.string.calibration_measured), color = Color.White, fontSize = 12.sp)
        // A tap opens a small dialog: the system keeps it above the keyboard, the panel itself sits under it
        val chipShape = RoundedCornerShape(8.dp)
        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .clip(chipShape)
                .border(1.dp, Color.White.copy(alpha = 0.35f), chipShape)
                .clickable { isEditingMeasured = true }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = measuredCm?.let { formatCalibrationCm(it) } ?: "-- cm",
                color = Color.White, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1
            )
            Icon(Icons.Default.Edit, contentDescription = null, tint = DimText, modifier = Modifier.size(14.dp))
        }
    }
    val rowModifier = Modifier.fillMaxWidth()
    if (isNarrow) {
        Row(rowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = phoneSays)
        Row(
            rowModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
        ) {
            Spacer(modifier = Modifier.weight(1f))
            measured()
        }
    } else {
        Row(rowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            phoneSays()
            measured()
        }
    }
    // Buttons right below the values: they must stay visible in the short area under the viewfinder
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        PanelButton(stringResource(R.string.action_cancel), primary = false, modifier = Modifier.weight(1f), onClick = onCancel)
        if (session.singleSlot == null) PanelButton(stringResource(R.string.action_skip), primary = false, modifier = Modifier.weight(1f), onClick = onSkip)
        PanelButton(
            text = stringResource(R.string.calibration_save_point),
            primary = true,
            enabled = measuredCm != null && reportedDpt != null,
            modifier = Modifier.weight(1.4f),
            onClick = { measuredCm?.let(onSavePoint) }
        )
    }
    Text(
        text = if (target == null) {
            stringResource(R.string.calibration_closest_instruction)
        } else {
            stringResource(R.string.calibration_target_instruction, formatCalibrationCm(target))
        },
        color = DimText, fontSize = 11.sp, lineHeight = 15.sp
    )
    if (isEditingMeasured) {
        MeasuredDistanceDialog(
            initial = input,
            onConfirm = { input = it; isEditingMeasured = false },
            onDismiss = { isEditingMeasured = false }
        )
    }
    session.error?.let { Text(it, color = DangerText, fontSize = 11.sp) }
}

/** Number entry for the measured distance; the dialog window is moved above the keyboard by the system. */
@Composable
private fun MeasuredDistanceDialog(initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focusRequester = remember { FocusRequester() }
    val valid = parseCalibrationCm(text.text) != null
    ConfirmDialog(
        title = stringResource(R.string.calibration_measured),
        message = stringResource(R.string.calibration_measured_dialog_message),
        confirmLabel = stringResource(R.string.action_ok),
        onConfirm = { if (valid) onConfirm(text.text) },
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { value ->
                val filtered = value.text.filter { it.isDigit() || it == '.' || it == ',' }.take(6)
                text = if (filtered == value.text) value else TextFieldValue(filtered, TextRange(filtered.length))
            },
            singleLine = true,
            isError = text.text.isNotEmpty() && !valid,
            suffix = { Text("cm", color = DimText, fontSize = 12.sp) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(text.text) }),
            colors = appTextFieldColors(),
            textStyle = TextStyle(fontSize = 16.sp, fontFamily = FontFamily.Monospace, color = Color.White),
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
        )
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
}

@Composable
private fun CalibrationSummary(
    session: DistanceCalibrationSession,
    onCancel: () -> Unit,
    onRedo: () -> Unit,
    onFinish: () -> Unit
) {
    Text(stringResource(R.string.calibration_summary_title, session.lensLabel), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.calibration_summary_real), color = DimText, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.calibration_summary_phone_said), color = DimText, fontSize = 11.sp)
    }
    val closestWordCap = stringResource(R.string.calibration_closest_word_cap)
    val skippedLabel = stringResource(R.string.calibration_summary_skipped)
    session.results.forEachIndexed { i, result ->
        val target = DISTANCE_CALIBRATION_TARGETS_CM[i]
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = result?.let { formatCalibrationCm(it.realCm) } ?: target?.let { formatCalibrationCm(it) } ?: closestWordCap,
                color = if (result != null) Color.White else DimText,
                fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = result?.let { String.format(Locale.US, "%.2f dpt", it.reportedDpt) } ?: skippedLabel,
                color = if (result != null) RawAmber else DimText,
                fontSize = 12.sp, fontFamily = FontFamily.Monospace
            )
        }
    }
    val minCm = session.results.firstOrNull()?.realCm
    Text(
        text = if (minCm != null) {
            stringResource(R.string.calibration_summary_new_min, formatCalibrationCm(minCm))
        } else {
            stringResource(R.string.calibration_summary_keep_min)
        },
        color = DimText, fontSize = 11.sp, lineHeight = 15.sp
    )
    session.error?.let { Text(it, color = DangerText, fontSize = 11.sp) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        PanelButton(stringResource(R.string.action_cancel), primary = false, modifier = Modifier.weight(1f), onClick = onCancel)
        PanelButton(stringResource(R.string.action_redo), primary = false, modifier = Modifier.weight(1f), onClick = onRedo)
        PanelButton(stringResource(R.string.action_save), primary = true, modifier = Modifier.weight(1.4f), onClick = onFinish)
    }
}

@Composable
private fun PanelButton(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (primary && enabled) RawAmber else RawDarkBackground)
            .border(1.dp, if (primary) RawAmber.copy(alpha = if (enabled) 1f else 0.4f) else Color.White.copy(alpha = 0.2f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = when {
                primary && enabled -> Color.Black
                primary -> RawAmber.copy(alpha = 0.5f)
                else -> Color.White
            },
            fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1
        )
    }
}

private val NARROW_PANEL_WIDTH = 300.dp

internal fun formatCalibrationCm(cm: Float): String = when {
    cm >= 100f && cm % 100f == 0f -> "${(cm / 100f).toInt()} m"
    cm >= 100f -> String.format(Locale.US, "%.2f m", cm / 100f)
    cm % 1f == 0f -> "${cm.toInt()} cm"
    else -> String.format(Locale.US, "%.1f cm", cm)
}

private fun parseCalibrationCm(text: String): Float? =
    text.replace(',', '.').toFloatOrNull()?.takeIf { it in 1f..10_000f }

private fun formatCalibrationInput(cm: Float): String =
    if (cm % 1f == 0f) cm.toInt().toString() else String.format(Locale.US, "%.1f", cm)

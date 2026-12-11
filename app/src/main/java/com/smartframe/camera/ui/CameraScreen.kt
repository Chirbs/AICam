package com.smartframe.camera.ui

import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.smartframe.camera.SmartFrameEngine
import com.smartframe.camera.ai.Advice
import com.smartframe.camera.ai.Coaching
import com.smartframe.camera.ai.Level
import com.smartframe.camera.ai.ShotStyle
import kotlinx.coroutines.delay

private fun levelColor(l: Level) = when (l) {
    Level.WARN -> Color(0xFFC62828); Level.TIP -> Color(0xFFF9A825); Level.GOOD -> Color(0xFF2E7D32)
}

@Composable
fun Chip(text: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) Color(0xFFFFD54F) else Color(0xFF2A2A2A))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (selected) Color.Black else if (enabled) Color.White else Color.Gray, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
fun CameraScreen(engine: SmartFrameEngine) {
    val owner = LocalLifecycleOwner.current
    val c by engine.coaching.collectAsState()
    val style by engine.style.collectAsState()
    val zoom by engine.camera.zoomAbs.collectAsState()
    val zMin by engine.camera.zoomMin.collectAsState()
    val zMax by engine.camera.zoomMax.collectAsState()
    val ap by engine.camera.apertureNow.collectAsState()
    val apOk by engine.camera.apertureControllable.collectAsState()
    val ev by engine.camera.evIndex.collectAsState()
    val flash by engine.camera.flashOn.collectAsState()
    val hasFlash by engine.camera.hasFlash.collectAsState()
    val hdr by engine.camera.hdrOn.collectAsState()
    val hdrOk by engine.camera.hdrSupported.collectAsState()
    val burst by engine.camera.burst.collectAsState()
    val lens by engine.camera.lensLabel.collectAsState()
    val smart by engine.smartShutter.collectAsState()
    val timer by engine.timerSec.collectAsState()
    val cd by engine.countdown.collectAsState()
    val toast by engine.toast.collectAsState()
    val nearest by engine.poseNearest.collectAsState()
    var showInfo by remember { mutableStateOf(false) }
    var showRules by remember { mutableStateOf(false) }

    LaunchedEffect(toast) { if (toast != null) { delay(2200); engine.toast.value = null } }

    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        // ------------------------------------------------------------ viewfinder
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        engine.attach(owner, this)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            Overlay(c, Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { o -> engine.camera.focusAt(o.x, o.y) }
            })

            // banner: headline + the rule it applies
            Column(Modifier.align(Alignment.TopCenter).padding(8.dp).fillMaxWidth()) {
                Banner(c, showRules) { showRules = !showRules }
            }
            // status chips
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val shown = c?.resolved?.let { if (style == ShotStyle.AUTO) "Auto → ${it.label}" else it.label } ?: "…"
                StatusTag("$shown · $lens · ${"%.1f".format(zoom)}× · f/${ap ?: "auto"}")
            }
            Row(Modifier.align(Alignment.BottomEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                c?.let { StatusTag("Score ${it.score}") }
                Box(Modifier.clip(CircleShape).background(Color(0x99000000)).clickable { showInfo = true }.size(30.dp), contentAlignment = Alignment.Center) {
                    Text("i", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
            if (cd > 0) Text("$cd", color = Color.White, fontSize = 96.sp, modifier = Modifier.align(Alignment.Center))
            toast?.let { Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(12.dp)).padding(12.dp)) }
        }

        // ------------------------------------------------------------ controls
        Column(
            Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            val cc = c
            if (cc != null && cc.resolved.isPerson && cc.pose != null) PoseRow(engine, cc, nearest)

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ShotStyle.values().toList()) { s ->
                    Chip("${s.icon} ${s.label}", selected = s == style) { engine.style.value = s }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                items(listOf(0.6f, 1f, 2f, 3.5f, 5f).filter { it >= zMin - 0.05f && it <= zMax + 0.05f }) { z ->
                    Chip("${if (z == z.toInt().toFloat()) z.toInt().toString() else z.toString()}×", selected = kotlin.math.abs(zoom - z) < 0.15f) { engine.camera.setZoomAbs(z) }
                }
                item { Chip(if (apOk) "f/${ap ?: "Auto"}" else "f/—", enabled = apOk) { engine.camera.cycleAperture() } }
                val ra = c?.recAperture?.let { engine.camera.snapAperture(it) }
                if (apOk && ra != null && ap != ra) item { Chip("AI f/$ra") { engine.camera.setAperture(ra) } }
                item { Chip("EV −") { engine.camera.setEv(ev - 1) } }
                item { Chip("EV " + ev.let { engine.camera.evLabel() }) { engine.camera.setEv(0) } }
                item { Chip("EV +") { engine.camera.setEv(ev + 1) } }
                if (hdrOk) item { Chip("HDR", selected = hdr) { engine.camera.setHdr(!hdr) } }
                if (hasFlash) item { Chip("⚡", selected = flash) { engine.camera.setFlash(!flash) } }
                item { Chip("Burst", selected = burst) { engine.camera.burst.value = !burst } }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Chip(if (timer == 0) "Timer off" else "Timer ${timer}s", selected = timer > 0) {
                    engine.timerSec.value = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }
                }
                Box(
                    Modifier.size(76.dp).border(4.dp, if (c?.ready == true) Color(0xFF66BB6A) else Color.White, CircleShape).padding(7.dp)
                        .clip(CircleShape).background(Color.White).clickable { engine.onShutter() }
                )
                Chip("Smart shutter", selected = smart) { engine.smartShutter.value = !smart }
            }
        }
    }

    if (showInfo) AlertDialog(
        onDismissRequest = { showInfo = false },
        confirmButton = { TextButton({ showInfo = false }) { Text("Close") } },
        title = { Text("Camera info") },
        text = { Text(engine.camera.diagnostics(), fontSize = 12.sp, modifier = Modifier.verticalScroll(rememberScrollState())) }
    )
}

@Composable
private fun StatusTag(t: String) {
    Text(t, color = Color.White, fontSize = 11.sp, modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
}

@Composable
private fun AdviceLine(a: Advice, big: Boolean) {
    val fg = if (a.level == Level.TIP) Color.Black else Color.White
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).background(levelColor(a.level).copy(alpha = 0.92f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text("${arrowGlyph(a.arrow)} ${a.rule}".trim().uppercase(), color = fg.copy(alpha = 0.75f), fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Text(a.text, color = fg, fontSize = if (big) 14.sp else 12.sp, fontWeight = if (big) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun Banner(c: Coaching?, expanded: Boolean, toggle: () -> Unit) {
    if (c == null) { StatusTag("Analysing the scene…"); return }
    Column(Modifier.clickable { toggle() }) {
        AdviceLine(c.headline, true)
        val rest = c.all.filter { it !== c.headline }
        if (expanded) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 2.dp).fillMaxWidth()) {
                rest.take(10).forEach { AdviceLine(it, false) }
            }
        } else {
            rest.filter { it.level != Level.GOOD }.take(2).forEach { AdviceLine(it, false) }
            val good = rest.count { it.level == Level.GOOD }
            if (good > 0) StatusTag("✓ $good rules satisfied · tap for details")
        }
    }
}

@Composable
private fun PoseRow(engine: SmartFrameEngine, c: Coaching, nearest: Boolean) {
    val pose = c.pose ?: return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("◀") { engine.nextPose(-1) }
        Column(Modifier.weight(1f)) {
            Text("Pose: ${pose.name}" + (c.poseScore?.let { " · $it%" } ?: ""), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(c.poseHint ?: pose.tip, color = Color(0xFFBDBDBD), fontSize = 11.sp, maxLines = 2)
        }
        Chip("Match me", selected = nearest) { engine.poseNearest.value = !nearest }
        Chip("▶") { engine.nextPose(1) }
    }
}

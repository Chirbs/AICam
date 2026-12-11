package com.smartframe.camera.ui

import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import com.smartframe.camera.ai.Coaching
import com.smartframe.camera.ai.Display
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
    val d by engine.display.collectAsState()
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
    val smart by engine.smartShutter.collectAsState()
    val timer by engine.timerSec.collectAsState()
    val cd by engine.countdown.collectAsState()
    val toast by engine.toast.collectAsState()
    val nearest by engine.poseNearest.collectAsState()
    var showInfo by remember { mutableStateOf(false) }
    var showIdea by remember { mutableStateOf(false) }
    var showSteps by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }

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
            Overlay(c, d, Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { o -> engine.onTap(o.x / size.width, o.y / size.height) }
            })

            // label on the frame we want the user to aim at
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val sub = d?.subject
                val cc = c
                if (sub != null && cc != null && !cc.resolved.isPerson) {
                    val name = d?.subjectLabel?.takeIf { it.isNotEmpty() }
                    val kind = when (d?.subjectKind) { "Aim here" -> "AIM HERE"; "Your choice" -> "YOUR CHOICE"; "Try this" -> "TRY THIS"; else -> "" }
                    if (kind.isNotEmpty()) Text(
                        if (name != null) "$kind · $name" else kind, color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.offset(x = maxWidth * sub.l, y = maxHeight * sub.t).background(Color(0xFFFFD54F), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // one calm instruction
            Column(Modifier.align(Alignment.TopCenter).padding(8.dp).fillMaxWidth()) {
                Banner(d, showSteps) { showSteps = !showSteps }
            }

            // small preview of the photo idea
            val idea = d?.idea
            if (idea != null) Column(
                Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xCC000000))
                    .clickable { showIdea = true }.padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("💡 Photo idea", color = Color.White, fontSize = 10.sp)
                IdeaCanvas(idea, Modifier.width(72.dp).aspectRatio(3f / 4f).clip(RoundedCornerShape(6.dp)))
            }
            Text(
                c?.resolved?.let { if (style == ShotStyle.AUTO) "Auto → ${it.label}" else it.label } ?: "",
                color = Color.White, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color(0x88000000), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
            )
            if ((d?.subject == null) && c?.resolved?.isPerson == false)
                Text("Tap what you want to photograph", color = Color.White, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.Center).background(Color(0x88000000), RoundedCornerShape(10.dp)).padding(10.dp))
            if (cd > 0) Text("$cd", color = Color.White, fontSize = 96.sp, modifier = Modifier.align(Alignment.Center))
            toast?.let { Text(it, color = Color.White, modifier = Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(12.dp)).padding(12.dp)) }

            if (showIdea && idea != null) IdeaDialog(idea.title, idea.caption, idea.subjectLabel, d?.steps ?: emptyList(), idea) { showIdea = false }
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
            }
            if (showMore) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                item { Chip(if (apOk) "f/${ap ?: "Auto"}" else "f/—", enabled = apOk) { engine.camera.cycleAperture() } }
                val ra = c?.recAperture?.let { engine.camera.snapAperture(it) }
                if (apOk && ra != null && ap != ra) item { Chip("AI f/$ra") { engine.camera.setAperture(ra) } }
                item { Chip("EV −") { engine.camera.setEv(ev - 1) } }
                item { Chip("EV " + ev.let { engine.camera.evLabel() }) { engine.camera.setEv(0) } }
                item { Chip("EV +") { engine.camera.setEv(ev + 1) } }
                if (hdrOk) item { Chip("HDR", selected = hdr) { engine.camera.setHdr(!hdr) } }
                if (hasFlash) item { Chip("⚡", selected = flash) { engine.camera.setFlash(!flash) } }
                item { Chip("Burst", selected = burst) { engine.camera.burst.value = !burst } }
                item { Chip(if (timer == 0) "Timer off" else "Timer ${timer}s", selected = timer > 0) { engine.timerSec.value = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } } }
                item { Chip("ⓘ Camera info") { showInfo = true } }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Chip("Smart shutter", selected = smart) { engine.smartShutter.value = !smart }
                Box(
                    Modifier.size(76.dp).border(4.dp, if (d?.ready == true) Color(0xFF66BB6A) else Color.White, CircleShape).padding(7.dp)
                        .clip(CircleShape).background(Color.White).clickable { engine.onShutter() }
                )
                Chip("⚙ More", selected = showMore) { showMore = !showMore }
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
private fun Banner(d: Display?, expanded: Boolean, toggle: () -> Unit) {
    val sh = d?.shown
    val bg = when {
        sh != null -> levelColor(sh.level)
        d?.perfect == true -> Color(0xFF2E7D32)
        else -> Color(0xFF000000)
    }
    val fg = if (sh?.level == Level.TIP) Color.Black else Color.White
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(bg.copy(alpha = if (sh == null && d?.perfect != true) 0.45f else 0.93f))
            .clickable(onClick = toggle).padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        if (sh != null) {
            Text("RULE · ${sh.rule}".uppercase(), color = fg.copy(alpha = 0.75f), fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sh.arrow != null) Text(arrowGlyph(sh.arrow) + "  ", color = fg, fontSize = 26.sp)
                Text(sh.big, color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Text(sh.reason, color = fg.copy(alpha = 0.9f), fontSize = 12.sp)
            if ((d?.more ?: 0) > 0 && !expanded) Text("+${d?.more} more · tap", color = fg.copy(alpha = 0.7f), fontSize = 11.sp)
            if (expanded) (d?.steps ?: emptyList()).forEachIndexed { i, t -> Text("${i + 1}. $t", color = fg, fontSize = 13.sp) }
        } else if (d?.perfect == true) {
            Text("✓ Perfect — take the shot!", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        } else {
            Text("Looking at the scene…", color = Color.White, fontSize = 13.sp)
        }
    }
}

@Composable
private fun IdeaDialog(title: String, caption: String, label: String?, steps: List<String>, idea: com.smartframe.camera.ai.ShotIdea, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xDD000000)).clickable(onClick = close), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth(0.82f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("💡 The photo I'm aiming for: $title", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            IdeaCanvas(idea, Modifier.fillMaxWidth(0.7f).aspectRatio(3f / 4f).padding(vertical = 8.dp).clip(RoundedCornerShape(10.dp)))
            Text(caption, color = Color.White, fontSize = 13.sp)
            if (label != null) Text("Subject: $label", color = Color(0xFFFFD54F), fontSize = 12.sp)
            if (steps.isNotEmpty()) {
                Text("To get there:", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                steps.forEachIndexed { i, s -> Text("${i + 1}. $s", color = Color.White, fontSize = 12.sp) }
            }
            Text("tap to close", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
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

package dev.zapp.android.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoveToInbox
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import dev.zapp.android.CoreEvent
import dev.zapp.android.FlickDetector
import dev.zapp.android.IncomingOffer
import dev.zapp.android.net.Peer
import dev.zapp.android.net.Pick
import dev.zapp.android.net.Received
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZappScreen(vm: ZappViewModel) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val peers by vm.peers.collectAsState()
    val target by vm.target.collectAsState()
    val picks by vm.picks.collectAsState()
    val send by vm.send.collectAsState()
    val incoming by vm.incoming.collectAsState()
    val received by vm.received.collectAsState()
    val inbound by vm.inbound.collectAsState()
    val snack = remember { SnackbarHostState() }
    var showConnect by rememberSaveable { mutableStateOf(false) }
    val receiving by vm.core.receiving.collectAsState()
    val receiver = remember { android.content.Intent(ctx, dev.zapp.android.ReceiveService::class.java) }
    val allowReceive = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) ctx.startForegroundService(receiver)
        else android.widget.Toast.makeText(ctx, "Allow notifications to receive in the background", android.widget.Toast.LENGTH_LONG).show()
    }
    var showReceived by rememberSaveable { mutableStateOf(false) }
    var showText by rememberSaveable { mutableStateOf(false) }
    var seenReceived by rememberSaveable { mutableStateOf(0) }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { vm.addUris(it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addUris(it) }
    val openMedia = { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    val openFiles = { pickFiles.launch(arrayOf("*/*")) }

    // Wrist flick: armed only when something is picked and a device is chosen.
    val ready = picks.isNotEmpty() && target != null && !send.busy
    DisposableEffect(ready) {
        val detector = FlickDetector(ctx) {
            if (vm.flick()) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
        if (ready) detector.start()
        onDispose { detector.stop() }
    }

    LaunchedEffect(Unit) {
        vm.events.collect { ev ->
            when (ev) {
                is CoreEvent.OpenUrls -> ev.urls.forEach { openUrl(ctx, it) }
                is CoreEvent.Toast -> launch { snack.showSnackbar(ev.text) }
            }
        }
    }

    Scaffold(
        containerColor = Z.Bg,
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TopBar(vm.me.name, unread = (received.size - seenReceived).coerceAtLeast(0)) {
                seenReceived = received.size; showReceived = true
            }

            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { showConnect = true }) { Text("Connect", color = Z.Zap) }
                    TextButton(onClick = {
                        if (receiving) ctx.stopService(receiver)
                        else if (android.os.Build.VERSION.SDK_INT >= 33)
                            allowReceive.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        else ctx.startForegroundService(receiver)
                    }) { Text(if (receiving) "Stop background receive" else "Receive in background", color = Z.Zap) }
                }
                Section("Send to") { PeerRow(peers, target, vm::choose) }
            }

            Box(
                Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(24.dp))
                    .background(Brush.radialGradient(listOf(Z.Zap.copy(alpha = .09f), Z.Panel), radius = 900f, center = Offset(500f, 1600f)))
                    .border(1.dp, Z.Line, RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = when {
                        send.busy -> 2
                        picks.isEmpty() -> 0
                        else -> 1
                    },
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "stage",
                ) { mode ->
                    when (mode) {
                        0 -> PickerTiles(openMedia, openFiles) { showText = true }
                        1 -> FlickStage(picks, armed = target != null, onFlick = {
                            val ok = vm.flick()
                            if (ok) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            ok
                        })
                        else -> SendingView(send)
                    }
                }
            }

            if (picks.isNotEmpty() && !send.busy) {
                PickStrip(picks, vm::remove, onAddMedia = openMedia, onAddFiles = openFiles, onAddText = { showText = true }, onClear = vm::clear)
            }

            StatusArea(send, inbound?.let { "Receiving from ${it.from}" to (if (it.total > 0) it.bytes.toFloat() / it.total else 0f) }, target)

            Button(
                onClick = { if (send.busy) vm.cancelSend() else if (vm.flick()) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) },
                enabled = send.busy || (picks.isNotEmpty() && target != null),
                modifier = Modifier.fillMaxWidth().height(54.dp).padding(bottom = 2.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (send.busy) Z.Line else Z.Zap, contentColor = if (send.busy) Z.Text else Z.ZapInk),
            ) {
                Text(if (send.busy) "Cancel" else if (target == null) "Pick a device" else "Flick to ${target!!.name}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    incoming.firstOrNull()?.let { OfferDialog(it) { accept, always -> vm.answer(it.id, accept, always) } }

    if (showText) TextDialog(onDismiss = { showText = false }) { vm.addText(it); showText = false }

    if (showConnect) ConnectDialog(vm) { showConnect = false }
    if (showReceived) {
        ModalBottomSheet(onDismissRequest = { showReceived = false }, containerColor = Z.Panel) {
            ReceivedList(received, ctx)
        }
    }
}

/* ---------------- pieces ---------------- */

@Composable
private fun TopBar(name: String, unread: Int, onReceived: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Z.Zap), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Bolt, null, tint = Z.ZapInk, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Zapp", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = Z.Text)
            Text(name, fontSize = 12.sp, color = Z.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onReceived) {
            BadgedBox(badge = { if (unread > 0) Badge(containerColor = Z.Zap, contentColor = Z.ZapInk) { Text("$unread") } }) {
                Icon(Icons.Rounded.MoveToInbox, contentDescription = "Received", tint = Z.Text)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), fontSize = 11.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold, color = Z.Muted)
        content()
    }
}

@Composable
private fun PeerRow(peers: List<Peer>, target: Peer?, onChoose: (Peer) -> Unit) {
    if (peers.isEmpty()) {
        val t = rememberInfiniteTransition(label = "pulse")
        val a by t.animateFloat(.3f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(44.dp)) {
            Box(Modifier.size(8.dp).graphicsLayer { alpha = a }.clip(CircleShape).background(Z.Zap))
            Spacer(Modifier.width(10.dp))
            Text("Looking nearby… open Zapp on your Mac or PC (same Wi-Fi)", fontSize = 13.sp, color = Z.Muted)
        }
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(peers, key = { it.id }) { p ->
            val sel = p.id == target?.id
            Row(
                Modifier.clip(RoundedCornerShape(14.dp))
                    .background(Z.Panel)
                    .border(if (sel) 1.5.dp else 1.dp, if (sel) Z.Zap else Z.Line, RoundedCornerShape(14.dp))
                    .clickable { onChoose(p) }
                    .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(if (sel) Z.Zap else Z.Line), contentAlignment = Alignment.Center) {
                    Icon(if (p.platform == "android") Icons.Rounded.PhoneAndroid else Icons.Rounded.Computer, null, tint = if (sel) Z.ZapInk else Z.Text, modifier = Modifier.size(17.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(p.name, color = Z.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun PickerTiles(onMedia: () -> Unit, onFiles: () -> Unit, onText: () -> Unit) {
    Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("What are you sending?", color = Z.Text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        Text("Up to 100 originals at once", color = Z.Muted, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        Tile(Icons.Rounded.PhotoLibrary, "Photos & videos", "Full quality, straight from your gallery", onMedia)
        Tile(Icons.Rounded.Description, "Files", "PDFs, docs, zips — anything", onFiles)
        Tile(Icons.Rounded.Link, "Link or text", "Opens or pastes on the other side", onText)
    }
}

@Composable
private fun Tile(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Z.Bg.copy(alpha = .55f))
            .border(1.dp, Z.Line, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Z.Zap.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Z.Zap)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Z.Text, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Z.Muted, fontSize = 12.sp)
        }
    }
}

/** The paper stack. Swipe it upward (fast or far) to flick it to the chosen device. */
@Composable
private fun FlickStage(picks: List<Pick>, armed: Boolean, onFlick: () -> Boolean) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .graphicsLayer {
                        translationX = offset.value.x
                        translationY = offset.value.y
                        rotationZ = -2f + offset.value.x / 30f
                        val lift = (-offset.value.y / 600f).coerceIn(0f, .25f)
                        scaleX = 1f - lift * .4f; scaleY = 1f - lift * .4f
                    }
                    .pointerInput(armed) {
                        val tracker = VelocityTracker()
                        var total = Offset.Zero
                        detectDragGestures(
                            onDragStart = { tracker.resetTracking(); total = Offset.Zero },
                            onDrag = { change, drag ->
                                change.consume()
                                total += drag
                                tracker.addPosition(change.uptimeMillis, total)
                                scope.launch { offset.snapTo(Offset(total.x * .5f, minOf(total.y, 60f))) }
                            },
                            onDragEnd = {
                                val v = tracker.calculateVelocity()
                                val flung = armed && (total.y < -size.height * .55f || (v.y < -1800f && total.y < -30f))
                                scope.launch {
                                    if (flung) {
                                        offset.animateTo(Offset(offset.value.x + v.x / 20f, -2600f), tween(260))
                                        if (!onFlick()) offset.animateTo(Offset.Zero, spring(.55f))
                                    } else offset.animateTo(Offset.Zero, spring(.55f))
                                }
                            },
                            onDragCancel = { scope.launch { offset.animateTo(Offset.Zero, spring(.55f)) } },
                        )
                    },
            ) { PaperStack(picks) }
            Spacer(Modifier.height(22.dp))
            Text(
                if (armed) "Swipe the paper up — or flick your wrist" else "Pick a device above first",
                color = Z.Muted, fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun PaperStack(picks: List<Pick>) {
    val first = picks.first()
    Box {
        if (picks.size > 2) PaperBack(14.dp, -13.dp, 7f, Z.PaperEdge.copy(alpha = .8f))
        if (picks.size > 1) PaperBack(7.dp, -7.dp, 3.5f, Z.PaperEdge)
        Column(
            Modifier.width(210.dp).shadow(22.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(Z.Paper),
        ) {
            Box(Modifier.fillMaxWidth().height(170.dp).background(Color(0xFFEEEAE0)), contentAlignment = Alignment.Center) {
                when (first) {
                    is Pick.FileUri ->
                        if (first.mime.startsWith("image/") || first.mime.startsWith("video/"))
                            AsyncImage(model = first.uri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else ExtLabel(first.name)
                    is Pick.Text -> Text(
                        if (first.isUrl) Uri.parse(first.text).host ?: first.text else first.text,
                        color = Z.Ink, fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp), maxLines = 4, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    if (picks.size == 1) labelOf(first) else "${picks.size} items",
                    color = Z.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val bytes = picks.filterIsInstance<Pick.FileUri>().sumOf { it.size.coerceAtLeast(0) }
                Text(if (bytes > 0) Formatter.formatShortFileSize(LocalContext.current, bytes) else "Link / text", color = Color(0xFF6B6A66), fontSize = 12.sp)
            }
        }
        if (picks.size > 1) {
            Box(
                Modifier.align(Alignment.TopEnd).offset(10.dp, (-10).dp).size(30.dp).clip(CircleShape).background(Z.Zap),
                contentAlignment = Alignment.Center,
            ) { Text("${picks.size}", color = Z.ZapInk, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun PaperBack(dx: Dp, dy: Dp, rot: Float, color: Color) {
    Box(
        Modifier.offset(dx, dy).graphicsLayer { rotationZ = rot }.width(210.dp).height(225.dp)
            .shadow(10.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(color),
    )
}

@Composable
private fun ExtLabel(name: String) {
    val ext = name.substringAfterLast('.', "FILE").take(6).uppercase()
    Text(
        ext, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 22.sp, color = Z.Ink,
        modifier = Modifier.border(2.dp, Z.Ink, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

private fun labelOf(p: Pick) = when (p) {
    is Pick.FileUri -> p.name
    is Pick.Text -> p.text
}

@Composable
private fun SendingView(send: SendState) {
    val t = rememberInfiniteTransition(label = "fly")
    val y by t.animateFloat(0f, -18f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "y")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(24.dp)) {
        Box(Modifier.graphicsLayer { translationY = y }.size(72.dp).clip(RoundedCornerShape(22.dp)).background(Z.Zap), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Bolt, null, tint = Z.ZapInk, modifier = Modifier.size(40.dp))
        }
        Text(
            when (send) {
                is SendState.Preparing -> "Preparing ${send.index} of ${send.count}"
                is SendState.Waiting -> "Waiting for ${send.peer} to accept…"
                is SendState.Sending -> "Sending to ${send.peer}"
                else -> ""
            },
            color = Z.Text, fontWeight = FontWeight.SemiBold,
        )
        if (send is SendState.Preparing) Text(send.name, color = Z.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PickStrip(
    picks: List<Pick>, onRemove: (Pick) -> Unit,
    onAddMedia: () -> Unit, onAddFiles: () -> Unit, onAddText: () -> Unit, onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(picks) { p ->
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Z.Panel).border(1.dp, Z.Line, RoundedCornerShape(12.dp))) {
                    when (p) {
                        is Pick.FileUri -> if (p.mime.startsWith("image/") || p.mime.startsWith("video/"))
                            AsyncImage(model = p.uri, contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Icon(Icons.Rounded.Description, p.name, tint = Z.Muted, modifier = Modifier.align(Alignment.Center))
                        is Pick.Text -> Icon(if (p.isUrl) Icons.Rounded.Link else Icons.Rounded.TextSnippet, null, tint = Z.Muted, modifier = Modifier.align(Alignment.Center))
                    }
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(3.dp).size(18.dp).clip(CircleShape).background(Z.Bg.copy(alpha = .8f)).clickable { onRemove(p) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Close, "Remove", tint = Z.Text, modifier = Modifier.size(12.dp)) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallAction("+ Photos", onAddMedia); SmallAction("+ Files", onAddFiles); SmallAction("+ Link", onAddText)
            Spacer(Modifier.weight(1f))
            SmallAction("Clear", onClear)
        }
    }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Z.Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Z.Text),
    ) { Text(label, fontSize = 13.sp) }
}

@Composable
private fun StatusArea(send: SendState, inbound: Pair<String, Float>?, target: Peer?) {
    val (text, color, progress) = when {
        inbound != null -> Triple(inbound.first, Z.Text, inbound.second)
        send is SendState.Sending -> Triple("Sending to ${send.peer}… ${(send.fraction * 100).toInt()}%", Z.Text, send.fraction)
        send is SendState.Sent -> Triple("Sent to ${send.peer} ⚡", Z.Zap, 1f)
        send is SendState.Failed -> Triple(send.message, Z.Danger, null)
        send is SendState.Waiting -> Triple("Waiting for ${send.peer} to accept…", Z.Muted, null)
        target != null -> Triple("Ready to send to ${target.name}", Z.Muted, null)
        else -> Triple("", Z.Muted, null)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, color = color, fontSize = 13.sp, maxLines = 2)
        if (progress != null) LinearProgressIndicator(
            progress = { progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
            color = Z.Zap, trackColor = Z.Line,
        )
    }
}

@Composable
private fun OfferDialog(o: IncomingOffer, onAnswer: (Boolean, Boolean) -> Unit) {
    var always by remember(o.id) { mutableStateOf(false) }
    val ctx = LocalContext.current
    val count = o.offer.items.size
    AlertDialog(
        onDismissRequest = {},
        containerColor = Color(0xFF141518),
        title = { Text("${o.offer.sender.name} wants to send ${if (count == 1) "1 item" else "$count items"}", fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (o.offer.totalBytes > 0) Text(Formatter.formatShortFileSize(ctx, o.offer.totalBytes), color = Z.Muted, fontSize = 13.sp)
                o.offer.items.take(4).forEach {
                    Text(if (it.isFile) it.name else it.text.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Z.Text, fontSize = 14.sp)
                }
                if (count > 4) Text("+ ${count - 4} more", color = Z.Muted, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { always = !always }) {
                    Checkbox(always, { always = it })
                    Text("Always accept from ${o.offer.sender.name}", fontSize = 13.sp, color = Z.Text)
                }
            }
        },
        confirmButton = {
            Button(onClick = { onAnswer(true, always) }, colors = ButtonDefaults.buttonColors(containerColor = Z.Zap, contentColor = Z.ZapInk)) { Text("Accept") }
        },
        dismissButton = { TextButton(onClick = { onAnswer(false, false) }) { Text("Decline", color = Z.Text) } },
    )
}

@Composable
private fun TextDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    val ctx = LocalContext.current
    val clip = remember {
        ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
    }
    var text by remember { mutableStateOf(clip.takeIf { it.startsWith("http") }.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141518),
        title = { Text("Link or text") },
        text = {
            OutlinedTextField(text, { text = it }, placeholder = { Text("https://…") }, modifier = Modifier.fillMaxWidth(), maxLines = 6)
        },
        confirmButton = {
            Button(onClick = { onAdd(text) }, enabled = text.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Z.Zap, contentColor = Z.ZapInk)) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Z.Text) } },
    )
}

@Composable
private fun ReceivedList(items: List<Received>, ctx: Context) {
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        Text("Received", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Z.Text)
        Text("Photos → Pictures/Zapp · Videos → Movies/Zapp · Files → Download/Zapp", fontSize = 12.sp, color = Z.Muted)
        Spacer(Modifier.height(12.dp))
        if (items.isEmpty()) {
            Text("Nothing yet. Things sent to this phone show up here.", color = Z.Muted, modifier = Modifier.padding(vertical = 24.dp))
            return
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(420.dp)) {
            items(items, key = { it.key }) { r ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Z.Bg).clickable { openReceived(ctx, r) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Z.Line), contentAlignment = Alignment.Center) {
                        if (r.kind == "file" && (r.mime.startsWith("image/") || r.mime.startsWith("video/")) && r.uri != null)
                            AsyncImage(model = r.uri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Icon(
                            when (r.kind) { "url" -> Icons.Rounded.Link; "text" -> Icons.Rounded.TextSnippet; else -> Icons.Rounded.Description },
                            null, tint = Z.Muted,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.name, color = Z.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(
                            "from ${r.from}" + if (r.kind == "file") " · ${Formatter.formatShortFileSize(ctx, r.size)}" else if (r.kind == "text") " · tap to copy" else "",
                            color = Z.Muted, fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

/* ---------------- intents ---------------- */

private fun openReceived(ctx: Context, r: Received) {
    when (r.kind) {
        "url" -> openUrl(ctx, r.text.orEmpty())
        "text" -> ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Zapp", r.text))
        else -> r.uri?.let { uri ->
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, r.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ctx.startActivity(i) } catch (_: ActivityNotFoundException) {
                ctx.startActivity(Intent.createChooser(i, r.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

private fun openUrl(ctx: Context, url: String) {
    if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) {}
}


@Composable
private fun ConnectDialog(vm: ZappViewModel, dismiss: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = Z.Panel,
        title = { Text("Connect to a computer", color = Z.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (vm.core.lastComputer != null) {
                    Text("Gallery shares go to ${vm.core.computerName}", color = Z.Text)
                    TextButton(onClick = { vm.forgetComputer(); dismiss() }, enabled = !busy) {
                        Text("Forget destination", color = Z.Zap)
                    }
                }
                Text("Enter the Wi-Fi address under Ready to receive on your computer. Only connect on Wi-Fi you trust.", color = Z.Muted)
                OutlinedTextField(address, { address = it }, singleLine = true, enabled = !busy,
                    placeholder = { Text("192.168.1.20:49152") })
                if (error.isNotEmpty()) Text(error, color = Z.Danger)
            }
        },
        confirmButton = {
            TextButton(enabled = address.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        vm.choose(vm.core.connect(address))
                        dismiss()
                    } catch (e: Exception) {
                        error = "Could not connect. Check the address, Wi-Fi and Zapp version."
                    } finally { busy = false }
                }
            }) { Text(if (busy) "Connecting…" else "Connect", color = Z.Zap) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel", color = Z.Text) } }
    )
}

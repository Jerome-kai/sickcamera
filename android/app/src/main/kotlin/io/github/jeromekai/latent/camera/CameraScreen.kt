package io.github.jeromekai.latent.camera

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jeromekai.latent.container
import io.github.jeromekai.latent.core.model.ModelPreset
import io.github.jeromekai.latent.ui.Amber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.pow

/** The camera's tap-or-hold threshold: held longer than 0.6s seeds magic mode. */
private const val LONG_PRESS_MS = 600L

/** _queue_shutter_event's 0.125s debounce. */
private const val SHUTTER_DEBOUNCE_MS = 125L

/** CAPTURE_FEEDBACK_DURATION_SECONDS default. */
private const val FEEDBACK_MS = 250

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** After "Don't ask again" the system shows no dialog, so the app's own settings page is the only way back. */
private fun openAppSettings(context: Context) {
    val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // A phone with no settings page to open: nothing more to offer.
    }
}

internal suspend fun cameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    continuation.resume(future.get())
                } catch (error: Exception) {
                    continuation.resumeWithException(error)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

@Composable
fun CameraScreen(
    onOpenAlbum: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPrompts: () -> Unit,
    onOpenModels: () -> Unit,
) {
    val context = LocalContext.current
    val container = context.container
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(hasCameraPermission(context)) }
    // Saveable: asked once, not again on every return from the album or after a rotation.
    var asked by rememberSaveable { mutableStateOf(false) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) {
        if (!granted && !asked) {
            asked = true
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }
    // Back from the system's settings page, where the permission may have been given.
    DisposableEffect(lifecycleOwner) {
        val observer = object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_RESUME) granted = hasCameraPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var direct by rememberSaveable { mutableStateOf(false) }
    var video by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted && video) {
            io.github.jeromekai.latent.video.VideoScreen(container, onBack = { video = false })
        } else if (granted) {
            CameraContent(container, onOpenAlbum, onOpenSettings, onOpenPrompts, onOpenModels, direct, onDirectChange = { direct = it }, onVideo = { video = true })
        } else {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Latent needs the camera to take photos.", color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { askCamera.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                Text(
                    "Open app settings",
                    color = Amber,
                    modifier = Modifier.clickable { openAppSettings(context) }.padding(12.dp),
                )
                // The photos already made and the API key do not need the camera.
                Row {
                    Text("Album", color = Color.White, modifier = Modifier.clickable(onClick = onOpenAlbum).padding(12.dp))
                    Text("Settings", color = Color.White, modifier = Modifier.clickable(onClick = onOpenSettings).padding(12.dp))
                }
            }
        }
    }
}

@Composable
private fun CameraContent(
    container: io.github.jeromekai.latent.AppContainer,
    onOpenAlbum: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPrompts: () -> Unit,
    onOpenModels: () -> Unit,
    direct: Boolean,
    onDirectChange: (Boolean) -> Unit,
    onVideo: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val session = container.session

    val sessionState by session.state.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val prompts by container.prompts.prompts.collectAsStateWithLifecycle()
    val models by container.models.presets.collectAsStateWithLifecycle()
    val queue by container.queue.collectAsStateWithLifecycle()
    val unseen by container.unseen.collectAsStateWithLifecycle()
    val hasKey by container.secureKey.hasKey.collectAsStateWithLifecycle()

    // Saveable: rotating the phone recreates the Activity, and the lens and
    // flash choice should not snap back to the rear camera with flash off.
    var lensBack by rememberSaveable { mutableStateOf(true) }
    var flashMode by rememberSaveable { mutableStateOf(ImageCapture.FLASH_MODE_OFF) }
    var showPicker by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    // Most front cameras have no flash, and CameraX ignores the mode on a lens
    // without one: the button would sit there and do nothing. Set once bound.
    var hasFlash by remember { mutableStateOf(true) }

    val previewView = remember {
        PreviewView(context).apply {
            // Letterboxed, not cropped: the preview and the photo are both the
            // sensor's full 4:3 frame, and the model gets the whole photo. Filling
            // the screen would hide the edges of what is sent (the camera's
            // viewfinder showed exactly the 4:3 crop the model received).
            scaleType = PreviewView.ScaleType.FIT_CENTER
            // TextureView-backed, so the frozen capture frame can be grabbed.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val imageCapture = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
    }
    LaunchedEffect(flashMode) { imageCapture.flashMode = flashMode }

    // A 90-degree turn recreates the activity, but flipping a landscape phone 180 degrees
    // does not, so ImageCapture would keep the old target rotation and stamp the photo
    // upside down. CameraX's recommended fix: follow the display's rotation.
    DisposableEffect(imageCapture) {
        val displays = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                previewView.display?.let { imageCapture.targetRotation = it.rotation }
            }

            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit
        }
        displays.registerDisplayListener(listener, null)
        onDispose { displays.unregisterDisplayListener(listener) }
    }

    var previewAspect by remember(lensBack) { mutableStateOf<Float?>(null) }
    LaunchedEffect(lensBack) {
        // The provider future can fail too (camera service down), and an
        // exception escaping a LaunchedEffect would crash the app, so the
        // whole bind is guarded, not just bindToLifecycle.
        try {
            val provider = cameraProvider(context)
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val selector = if (lensBack) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            provider.unbindAll()
            val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
            previewAspect = preview.displayAspect()
            hasFlash = camera.cameraInfo.hasFlashUnit()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            session.say("Camera unavailable: ${error.message ?: "unknown error"}", isError = true)
            // A phone with no front camera lands here on flip; go back to the
            // one that works rather than leaving the viewfinder dark.
            if (!lensBack) lensBack = true
        }
    }

    // ---- capture feedback: frozen frame + fading white flash -----------------
    var frozen by remember { mutableStateOf<ImageBitmap?>(null) }
    val feedback = remember { Animatable(1f) }
    // The camera debounced per event name, so a tap and a hold never block each other.
    var lastShotAt by remember { mutableStateOf(0L) }
    var lastMagicAt by remember { mutableStateOf(0L) }

    var deadline by remember { mutableStateOf<Long?>(null) }
    var remaining by remember { mutableStateOf(0) }
    BackHandler(enabled = deadline != null) { deadline = null }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) deadline = null
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun capture(magic: Boolean, timerElapsed: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!timerElapsed) {
            if (deadline != null) {
                deadline = null
                return
            }
            if (now - (if (magic) lastMagicAt else lastShotAt) < SHUTTER_DEBOUNCE_MS) return
            if (magic) lastMagicAt = now else lastShotAt = now
        }

        // Refuse before taking the photo, as the camera did, so a refused press
        // gives no flash. CameraSession.shoot and seedMagic check the same
        // things again once the file exists; that is the backstop, not the gate.
        val current = session.state.value
        if (!direct && magic) {
            if (!settings.magicEnabled) return
            if (current.magicPending) { session.say("Magic prompt is still being written"); return }
            if (!hasKey) { session.say("Add your API key in Settings first.", isError = true); return }
        } else if (!direct) {
            if (current.magicActive && current.magicPending) { session.say("Magic prompt is still being written"); return }
            if (current.magicActive && current.magic == null) { session.say("Hold the shutter to create a magic prompt first"); return }
            session.refusal()?.let { session.say(it, isError = true); return }
        }

        if (!timerElapsed && !magic && settings.photoTimerSeconds > 0) {
            remaining = settings.photoTimerSeconds
            deadline = now + remaining * 1000L
            return
        }
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val snapshot: Bitmap? = previewView.bitmap
        frozen = snapshot?.asImageBitmap()
        scope.launch {
            feedback.snapTo(0f)
            feedback.animateTo(1f, tween(FEEDBACK_MS, easing = LinearEasing))
            frozen = null
        }

        val file = File(context.cacheDir, "shot-${System.nanoTime()}.jpg")
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    when {
                        direct -> session.saveDirectPhoto(context.applicationContext, file)
                        magic -> session.seedMagic(file)
                        else -> session.shoot(file)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    file.delete()
                    session.say("Capture failed: ${exception.message ?: "unknown error"}", isError = true)
                }
            },
        )
    }

    // Volume keys, while this screen is up and the setting allows it.
    DisposableEffect(settings.volumeKeyShutter) {
        ShutterBus.active = settings.volumeKeyShutter
        onDispose { ShutterBus.active = false }
    }
    val currentCapture by rememberUpdatedState(::capture)
    LaunchedEffect(deadline) {
        val end = deadline ?: return@LaunchedEffect
        while (deadline == end) {
            val left = end - SystemClock.uptimeMillis()
            if (left <= 0) {
                deadline = null
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    currentCapture(false, true)
                }
                break
            }
            remaining = ((left + 999) / 1000).toInt()
            delay((left - 1) % 1000 + 1)
        }
    }
    LaunchedEffect(Unit) {
        ShutterBus.events.collect { event -> currentCapture(event == ShutterEvent.MAGIC, false) }
    }

    // Transient status line, like the camera's status_message. The text is kept
    // after the line hides so the fade-out has something to fade.
    var shownStatus by remember { mutableStateOf<Status?>(null) }
    var statusVisible by remember { mutableStateOf(false) }
    LaunchedEffect(sessionState.status) {
        val status = sessionState.status
        val lifeMs = if (status?.isError == true) 5000L else 2500L
        // Status.id is its creation time (System.nanoTime), so count from then:
        // the session outlives this screen, and coming back from the album must
        // not replay a message that was already shown.
        val remainingMs = if (status == null) 0L else lifeMs - (System.nanoTime() - status.id) / 1_000_000
        if (status == null || remainingMs <= 0L) {
            statusVisible = false
            return@LaunchedEffect
        }
        shownStatus = status
        statusVisible = true
        delay(remainingMs)
        statusVisible = false
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        if (settings.framingGrid) previewAspect?.let { FramingGrid(it) }
        if (deadline != null) {
            Text(
                remaining.toString(), fontSize = 64.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), CircleShape).padding(26.dp),
            )
            Button(
                onClick = { deadline = null },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 32.dp),
            ) { Text("Cancel timer") }
            return@Box
        }

        // Frozen frame cross-fading back to live, with the camera's flash
        // curve: white at alpha 220 * (1 - progress)^1.8.
        frozen?.let { bitmap ->
            val progress = feedback.value
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(1f - progress),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Color.White.copy(alpha = (220f / 255f) * (1f - progress).toDouble().pow(1.8).toFloat()),
                ),
            )
        }

        // ---- top bar -----------------------------------------------------------
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RoundIcon(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, "Settings", tint = Color.White) }
                Text("Video", color = Color.White, modifier = Modifier.clickable(onClick = onVideo).padding(8.dp))
                if (hasFlash) {
                    Spacer(Modifier.width(8.dp))
                    RoundIcon(onClick = {
                        flashMode = when (flashMode) {
                            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                            else -> ImageCapture.FLASH_MODE_OFF
                        }
                    }) {
                        val icon = when (flashMode) {
                            ImageCapture.FLASH_MODE_AUTO -> Icons.Filled.FlashAuto
                            ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn
                            else -> Icons.Filled.FlashOff
                        }
                        Icon(icon, "Flash", tint = Color.White)
                    }
                }
                Spacer(Modifier.weight(1f))
                QueueBadge(pending = queue.pending, failed = queue.failed, onClick = { showQueue = true })
            }
            Spacer(Modifier.height(10.dp))
            TitlePill(
                text = if (direct) "Direct photo" else if (sessionState.magicActive) session.magicPillText(sessionState) else container.selectedPrompt().title,
                magic = sessionState.magicActive,
                onClick = {
                    if (sessionState.magicActive) {
                        session.exitMagic()
                    } else {
                        session.say("Choose a prompt")
                        showPicker = true
                    }
                },
            )
            if (!hasKey && !direct) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xCC7A1F1F))
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("No API key yet — tap to add one", color = Color.White, fontSize = 13.sp)
                }
            }
        }

        // ---- status line -------------------------------------------------------
        AnimatedVisibility(
            visible = statusVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val status = shownStatus
            if (status != null) {
                Text(
                    status.text,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(horizontal = 32.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (status.isError) Color(0xCC7A1F1F) else Color(0x99000000))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        // ---- bottom controls ---------------------------------------------------
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!direct && models.size >= 2) {
                ModelDial(
                    models = models,
                    selectedId = container.selectedModel().id,
                    onSelect = { preset ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        // The store fsyncs the file, so a tap on the wheel must not wait
                        // on the disk; a failed write (full storage) is said, not a crash.
                        scope.launch(Dispatchers.IO) {
                            try {
                                container.settings.update { it.copy(selectedModelId = preset.id) }
                            } catch (error: Exception) {
                                session.say("Could not save the model: ${error.message ?: "unknown error"}", isError = true)
                            }
                        }
                        session.say("Model: ${preset.label}")
                    },
                )
            } else if (!direct) {
                Text(
                    container.selectedModel().label,
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 13.sp,
                    modifier = Modifier.clickable(onClick = onOpenModels).padding(8.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 36.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    RoundIcon(size = 56, onClick = onOpenAlbum) { Icon(Icons.Filled.PhotoLibrary, "Album", tint = Color.White) }
                    // The camera drew no sparkle in magic mode; it is still counted,
                    // and shows again once magic mode ends.
                    if (unseen > 0 && !sessionState.magicActive) {
                        // The camera's pale-yellow sparkle on the album tab.
                        Icon(
                            Icons.Filled.AutoAwesome,
                            contentDescription = "$unseen new",
                            tint = Color(0xFFFFF3A0),
                            modifier = Modifier.size(20.dp).align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp),
                        )
                    }
                }
                Box(contentAlignment = Alignment.Center) {
                    ShutterButton(
                        magic = sessionState.magicActive,
                        onTap = { capture(magic = false) },
                        onHold = { capture(magic = true) },
                    )
                    if (settings.photoTimerSeconds > 0) {
                        Text("${settings.photoTimerSeconds}s", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
                RoundIcon(size = 56, onClick = { lensBack = !lensBack }) {
                    Icon(Icons.Filled.FlipCameraAndroid, "Switch camera", tint = Color.White)
                }
            }
        }
    }

    if (showPicker) {
        PromptPickerSheet(
            prompts = prompts,
            selectedId = if (direct) "" else container.selectedPrompt().id,
            onDirect = { onDirectChange(true); showPicker = false },
            onSelect = { prompt ->
                onDirectChange(false)
                scope.launch(Dispatchers.IO) {
                    try {
                        container.settings.update { it.copy(selectedPromptId = prompt.id) }
                    } catch (error: Exception) {
                        session.say("Could not save the prompt choice: ${error.message ?: "unknown error"}", isError = true)
                    }
                }
                session.say("Ready with ${prompt.title}")
                showPicker = false
            },
            onEdit = { showPicker = false; onOpenPrompts() },
            onDismiss = {
                // Backing out leaves the selection alone, and says so, as the camera did.
                showPicker = false
                session.say("Ready with ${container.selectedPrompt().title}")
            },
            // The marker follows the field alone, not the file: a prompt whose
            // image has gone missing still shows it (the camera's picker did too),
            // and this keeps a disk check out of the list's composition.
            hasReference = { it.referenceImage.isNotEmpty() },
        )
    }
    if (showQueue) {
        QueueSheet(container = container, onDismiss = { showQueue = false })
    }
}

@Composable
private fun RoundIcon(size: Int = 44, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(Color(0x66000000)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The frosted pill across the top of the viewfinder. */
@Composable
private fun TitlePill(text: String, magic: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(if (magic) Amber.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.88f))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (magic) Icon(Icons.Filled.AutoAwesome, null, tint = Color(0xFF3A2A00), modifier = Modifier.size(18.dp))
        Text(
            text,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF121212),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (magic) Icon(Icons.Filled.Close, "Leave magic mode", tint = Color(0xFF3A2A00), modifier = Modifier.size(18.dp))
    }
}

/** The camera's dark pill with an amber count of photos still in the queue. */
@Composable
private fun QueueBadge(pending: Int, failed: Int, onClick: () -> Unit) {
    if (pending == 0 && failed == 0) return
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xCC111111)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The camera capped the badge's number at 9.
        if (pending > 0) Text("${minOf(pending, 9)}", color = Amber, fontWeight = FontWeight.Bold)
        if (pending > 0 && failed > 0) Spacer(Modifier.width(8.dp))
        if (failed > 0) Text("$failed failed", color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold)
    }
}

/**
 * Tap to shoot; hold past 0.6s to seed magic mode. Like the camera, the hold
 * fires while the finger is still down, and the release is then ignored.
 */
@Composable
private fun ShutterButton(magic: Boolean, onTap: () -> Unit, onHold: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    // pointerInput(Unit) outlives recompositions; read the latest callbacks.
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnHold by rememberUpdatedState(onHold)
    Box(
        Modifier
            .size(84.dp)
            .clip(CircleShape)
            // Ahead of the padding below, so a touch on the white ring counts as
            // well as one on the disc. The semantics give TalkBack a button to
            // focus; the raw pointer handling alone is invisible to it.
            .semantics {
                role = Role.Button
                contentDescription = "Shutter"
                onClick(label = "Take photo") { currentOnTap(); true }
                onLongClick(label = "Create a magic prompt") { currentOnHold(); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    pressed = true
                    var held = false
                    val timer = scope.launch {
                        delay(LONG_PRESS_MS)
                        held = true
                        currentOnHold()
                    }
                    val up = waitForUpOrCancellation()
                    timer.cancel()
                    pressed = false
                    if (!held && up != null) currentOnTap()
                }
            }
            .border(5.dp, if (magic) Amber else Color.White, CircleShape)
            .padding(9.dp)
            .clip(CircleShape)
            .background(if (pressed) Color.White.copy(alpha = 0.6f) else Color.White),
    )
}

/**
 * The model wheel: a camera-style mode dial along the bottom. Choosing a
 * model applies to the next photo; ones already queued keep theirs.
 */
@Composable
private fun ModelDial(models: List<ModelPreset>, selectedId: String, onSelect: (ModelPreset) -> Unit) {
    val listState = rememberLazyListState()
    val selectedIndex = models.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    LaunchedEffect(selectedIndex) { listState.animateScrollToItem(selectedIndex) }
    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 120.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(models, key = { _, preset -> preset.id }) { index, preset ->
            val selected = index == selectedIndex
            Text(
                preset.label,
                color = if (selected) Amber else Color.White.copy(alpha = 0.75f),
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                fontSize = if (selected) 15.sp else 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) Color(0x99000000) else Color.Transparent)
                    .clickable { onSelect(preset) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

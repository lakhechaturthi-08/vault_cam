package com.cloaklens.vault.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cloaklens.vault.model.VaultAlbum
import com.cloaklens.vault.model.VaultPhoto
import com.cloaklens.vault.ui.theme.EmeraldBright
import com.cloaklens.vault.ui.theme.EmeraldPrimary
import com.cloaklens.vault.ui.theme.ObsidianBg
import com.cloaklens.vault.ui.theme.ObsidianBorder
import com.cloaklens.vault.ui.theme.ObsidianSurface
import com.cloaklens.vault.ui.theme.RoseAccent
import com.cloaklens.vault.ui.theme.TextPrimary
import com.cloaklens.vault.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private enum class CaptureMode { PHOTO, VIDEO }

@SuppressLint("MissingPermission")
@Composable
fun CameraScreen(
    albums: List<VaultAlbum>,
    selectedAlbumId: String?,
    lastPhoto: VaultPhoto?,
    loadThumb: suspend (String) -> Bitmap?,
    createTempRecordingFile: () -> File,
    onCaptureImageProxy: suspend (ImageProxy, String?, Boolean) -> VaultPhoto?,
    onVideoRecorded: suspend (File, String?) -> VaultPhoto?,
    onOpenLastPhoto: (VaultPhoto) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCameraPermission = results[Manifest.permission.CAMERA] ?: hasCameraPermission
        hasAudioPermission = results[Manifest.permission.RECORD_AUDIO] ?: hasAudioPermission
    }

    LaunchedEffect(Unit) {
        val needed = buildList {
            if (!hasCameraPermission) add(Manifest.permission.CAMERA)
            if (!hasAudioPermission) add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    var captureMode by remember { mutableStateOf(CaptureMode.PHOTO) }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var showGrid by remember { mutableStateOf(false) }
    var micEnabled by remember { mutableStateOf(true) }
    var targetAlbumId by remember(selectedAlbumId) { mutableStateOf(selectedAlbumId) }
    var albumMenuOpen by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var isCapturing by remember { mutableStateOf(false) }
    var isRecording by remember { mutableStateOf(false) }
    var isPaused by remember { mutableStateOf(false) }
    var recSeconds by remember { mutableIntStateOf(0) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(4f) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var lastThumbBmp by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(lastPhoto?.id) {
        lastThumbBmp = lastPhoto?.let { loadThumb(it.id) }
    }

    LaunchedEffect(isRecording, isPaused) {
        while (isRecording) {
            delay(1000)
            if (!isPaused) recSeconds++
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(hasCameraPermission, lensFacing, flashMode, captureMode, lifecycleOwner) {
        if (!hasCameraPermission) {
            return@DisposableEffect onDispose { }
        }
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val executor = ContextCompat.getMainExecutor(context)
        val listener = Runnable {
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().apply {
                surfaceProvider = previewView.surfaceProvider
            }
            val selector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            runCatching {
                provider.unbindAll()
                if (captureMode == CaptureMode.PHOTO) {
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setFlashMode(flashMode)
                        .build()
                    val bound = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                    camera = bound
                    imageCapture = capture
                    videoCapture = null
                    maxZoom = bound.cameraInfo.zoomState.value?.maxZoomRatio ?: 4f
                    zoomRatio = 1f
                } else {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.fromOrderedList(
                                listOf(Quality.FHD, Quality.HD, Quality.SD),
                                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                            )
                        )
                        .build()
                    val vidCap = VideoCapture.withOutput(recorder)
                    val bound = provider.bindToLifecycle(lifecycleOwner, selector, preview, vidCap)
                    camera = bound
                    videoCapture = vidCap
                    imageCapture = null
                    maxZoom = bound.cameraInfo.zoomState.value?.maxZoomRatio ?: 4f
                    zoomRatio = 1f
                }
            }
        }
        providerFuture.addListener(listener, executor)

        onDispose {
            activeRecording?.stop()
            activeRecording = null
            runCatching { providerFuture.get().unbindAll() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!hasCameraPermission) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ObsidianBg)
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "Camera Permission Needed",
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "CloakLens uses its own private camera so photos & videos never go to your phone Gallery or Google Photos.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            permissionLauncher.launch(
                                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                    ) {
                        Text("Grant Camera", color = Color(0xFF031A12), fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onClose,
                        colors = ButtonDefaults.buttonColors(containerColor = ObsidianSurface)
                    ) {
                        Text("Back", color = TextPrimary)
                    }
                }
            }
        } else {
            AndroidView(
                factory = { previewView },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(camera) {
                        detectTransformGestures { _, _, zoom, _ ->
                            val next = (zoomRatio * zoom).coerceIn(1f, maxZoom)
                            zoomRatio = next
                            camera?.cameraControl?.setZoomRatio(next)
                        }
                    }
            )

            if (showGrid) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val lineColor = Color.White.copy(alpha = 0.25f)
                    drawLine(lineColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.5f)
                    drawLine(lineColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.5f)
                    drawLine(lineColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.5f)
                    drawLine(lineColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.5f)
                }
            }

            AnimatedVisibility(
                visible = showShutterFlash,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.85f))
                )
            }

            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        activeRecording?.stop()
                        onClose()
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close camera", tint = Color.White)
                }

                if (isRecording) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(RoseAccent.copy(alpha = 0.25f))
                            .border(1.dp, RoseAccent, RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 6pxDp()),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(RoseAccent)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        val mins = recSeconds / 60
                        val secs = recSeconds % 60
                        val prefix = if (isPaused) "PAUSED " else "REC "
                        Text(
                            text = "$prefix%02d:%02d".format(mins, secs),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Box {
                        val activeAlbumName = albums.firstOrNull { it.id == targetAlbumId }?.name ?: "Vault Root"
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color.Black.copy(alpha = 0.6f))
                                .border(1.dp, EmeraldPrimary.copy(alpha = 0.45f), RoundedCornerShape(50))
                                .clickable { albumMenuOpen = true }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = EmeraldBright,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Encrypted • $activeAlbumName",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        DropdownMenu(
                            expanded = albumMenuOpen,
                            onDismissRequest = { albumMenuOpen = false },
                            containerColor = ObsidianSurface
                        ) {
                            DropdownMenuItem(
                                text = { Text("Vault Root (No Album)", color = TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Folder, null, tint = TextSecondary) },
                                onClick = {
                                    targetAlbumId = null
                                    albumMenuOpen = false
                                }
                            )
                            albums.forEach { album ->
                                DropdownMenuItem(
                                    text = { Text(album.name, color = TextPrimary) },
                                    leadingIcon = { Icon(Icons.Rounded.Folder, null, tint = EmeraldPrimary) },
                                    onClick = {
                                        targetAlbumId = album.id
                                        albumMenuOpen = false
                                    }
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (captureMode == CaptureMode.VIDEO) {
                        IconButton(
                            onClick = { if (!isRecording) micEnabled = !micEnabled },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f))
                        ) {
                            Icon(
                                imageVector = if (micEnabled && hasAudioPermission) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                                contentDescription = "Toggle mic",
                                tint = if (micEnabled && hasAudioPermission) EmeraldBright else RoseAccent
                            )
                        }
                    } else {
                        IconButton(
                            onClick = {
                                flashMode = when (flashMode) {
                                    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                    else -> ImageCapture.FLASH_MODE_OFF
                                }
                                imageCapture?.flashMode = flashMode
                            },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f))
                        ) {
                            Icon(
                                imageVector = when (flashMode) {
                                    ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn
                                    ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto
                                    else -> Icons.Rounded.FlashOff
                                },
                                contentDescription = "Flash mode",
                                tint = if (flashMode == ImageCapture.FLASH_MODE_ON) EmeraldBright else Color.White
                            )
                        }
                    }

                    IconButton(
                        onClick = { showGrid = !showGrid },
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                    ) {
                        Icon(
                            imageVector = if (showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                            contentDescription = "Toggle grid",
                            tint = if (showGrid) EmeraldBright else Color.White
                        )
                    }
                }
            }

            // Bottom mode toggle, zoom & shutter
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Mode Switcher (Photo / Video)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianSurface.copy(alpha = 0.9f))
                        .border(1.dp, ObsidianBorder, RoundedCornerShape(50))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ModePill("Photo", captureMode == CaptureMode.PHOTO, enabled = !isRecording) {
                        captureMode = CaptureMode.PHOTO
                    }
                    ModePill("Video", captureMode == CaptureMode.VIDEO, enabled = !isRecording) {
                        captureMode = CaptureMode.VIDEO
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Quick zoom chips
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(1f, 2f).filter { it <= maxZoom }.forEach { preset ->
                        val active = kotlin.math.abs(zoomRatio - preset) < 0.15f
                        Text(
                            text = "${preset.toInt()}x",
                            color = if (active) EmeraldBright else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (active) EmeraldPrimary.copy(alpha = 0.25f)
                                    else Color.White.copy(alpha = 0.12f)
                                )
                                .clickable {
                                    zoomRatio = preset
                                    camera?.cameraControl?.setZoomRatio(preset)
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isRecording) {
                        IconButton(
                            onClick = {
                                if (isPaused) activeRecording?.resume() else activeRecording?.pause()
                            },
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                        ) {
                            Icon(
                                imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = "Pause or resume",
                                tint = Color.White
                            )
                        }
                    } else {
                        IconButton(
                            onClick = {
                                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                    CameraSelector.LENS_FACING_FRONT
                                } else {
                                    CameraSelector.LENS_FACING_BACK
                                }
                            },
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                        ) {
                            Icon(
                                Icons.Rounded.Cameraswitch,
                                contentDescription = "Flip camera",
                                tint = Color.White
                            )
                        }
                    }

                    // Shutter button (Photo capture OR Start/Stop Video)
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .border(4.dp, if (isRecording) RoseAccent else Color.White, CircleShape)
                            .padding(if (isRecording) 18.dp else 6.dp)
                            .clip(if (isRecording) RoundedCornerShape(8.dp) else CircleShape)
                            .background(
                                when {
                                    captureMode == CaptureMode.VIDEO -> RoseAccent
                                    isCapturing -> EmeraldPrimary
                                    else -> Color.White
                                }
                            )
                            .clickable(enabled = !isCapturing) {
                                if (captureMode == CaptureMode.PHOTO) {
                                    val cap = imageCapture ?: return@clickable
                                    isCapturing = true
                                    showShutterFlash = true
                                    scope.launch {
                                        delay(140)
                                        showShutterFlash = false
                                    }
                                    cap.takePicture(
                                        ContextCompat.getMainExecutor(context),
                                        object : ImageCapture.OnImageCapturedCallback() {
                                            override fun onCaptureSuccess(image: ImageProxy) {
                                                scope.launch {
                                                    val mirror = lensFacing == CameraSelector.LENS_FACING_FRONT
                                                    val saved = onCaptureImageProxy(image, targetAlbumId, mirror)
                                                    if (saved != null) lastThumbBmp = loadThumb(saved.id)
                                                    isCapturing = false
                                                }
                                            }

                                            override fun onError(exception: ImageCaptureException) {
                                                isCapturing = false
                                            }
                                        }
                                    )
                                } else {
                                    if (isRecording) {
                                        activeRecording?.stop()
                                    } else {
                                        val vidCap = videoCapture ?: return@clickable
                                        val outputFile = createTempRecordingFile()
                                        val outputOptions = FileOutputOptions.Builder(outputFile).build()
                                        var pending = vidCap.output.prepareRecording(context, outputOptions)
                                        if (micEnabled && hasAudioPermission) {
                                            pending = pending.withAudioEnabled()
                                        }
                                        recSeconds = 0
                                        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                                            when (event) {
                                                is VideoRecordEvent.Start -> {
                                                    isRecording = true
                                                    isPaused = false
                                                    recSeconds = 0
                                                }
                                                is VideoRecordEvent.Pause -> isPaused = true
                                                is VideoRecordEvent.Resume -> isPaused = false
                                                is VideoRecordEvent.Finalize -> {
                                                    isRecording = false
                                                    isPaused = false
                                                    activeRecording = null
                                                    if (!event.hasError()) {
                                                        scope.launch {
                                                            val saved = onVideoRecorded(outputFile, targetAlbumId)
                                                            if (saved != null) lastThumbBmp = loadThumb(saved.id)
                                                        }
                                                    } else {
                                                        outputFile.delete()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                    )

                    // Last vault item thumbnail
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianSurface)
                            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                            .clickable(enabled = lastPhoto != null && !isRecording) {
                                lastPhoto?.let(onOpenLastPhoto)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (lastThumbBmp != null) {
                            Image(
                                bitmap = lastThumbBmp!!.asImageBitmap(),
                                contentDescription = "Last vault item",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModePill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = if (selected) Color(0xFF031A12) else TextSecondary,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) EmeraldPrimary else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 5.dp)
    )
}

private fun pxDp() = 6.dp

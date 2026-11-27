package com.cloaklens.vault.ui.components

import android.graphics.Bitmap
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.cloaklens.vault.model.MediaType
import com.cloaklens.vault.model.PhotoSource
import com.cloaklens.vault.model.VaultAlbum
import com.cloaklens.vault.model.VaultPhoto
import com.cloaklens.vault.ui.theme.EmeraldPrimary
import com.cloaklens.vault.ui.theme.ObsidianBorder
import com.cloaklens.vault.ui.theme.ObsidianSurface
import com.cloaklens.vault.ui.theme.RoseAccent
import com.cloaklens.vault.ui.theme.TextPrimary
import com.cloaklens.vault.ui.theme.TextSecondary
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun PhotoViewerScreen(
    photos: List<VaultPhoto>,
    initialPhotoId: String,
    albums: List<VaultAlbum>,
    loadFullBitmap: suspend (String) -> Bitmap?,
    prepareDecryptedVideoFile: suspend (VaultPhoto) -> File?,
    onCleanupPlaybackTemp: () -> Unit,
    onToggleFavorite: (VaultPhoto) -> Unit,
    onSaveNote: (VaultPhoto, String) -> Unit,
    onMoveToAlbum: (VaultPhoto, String?) -> Unit,
    onExportToGallery: (VaultPhoto) -> Unit,
    onDelete: (VaultPhoto) -> Unit,
    onClose: () -> Unit
) {
    var currentIndex by remember(initialPhotoId, photos.size) {
        mutableStateOf(photos.indexOfFirst { it.id == initialPhotoId }.coerceAtLeast(0))
    }

    val photo = photos.getOrNull(currentIndex)
    if (photo == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var videoFile by remember(photo.id) { mutableStateOf<File?>(null) }
    var noteText by remember(photo.id) { mutableStateOf(photo.note) }
    var scale by remember(photo.id) { mutableFloatStateOf(1f) }
    var offsetX by remember(photo.id) { mutableFloatStateOf(0f) }
    var offsetY by remember(photo.id) { mutableFloatStateOf(0f) }
    var albumMenuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }

    LaunchedEffect(photo.id) {
        bitmap = null
        videoFile = null
        if (photo.mediaType == MediaType.VIDEO) {
            videoFile = prepareDecryptedVideoFile(photo)
        } else {
            onCleanupPlaybackTemp()
            bitmap = loadFullBitmap(photo.id)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onCleanupPlaybackTemp()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                onCleanupPlaybackTemp()
                onClose()
            }) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                        .format(Date(photo.createdAt)),
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val albumName = albums.firstOrNull { it.id == photo.albumId }?.name ?: "Vault Root"
                val srcLabel = if (photo.source == PhotoSource.CAMERA) "Camera" else "Imported"
                val kindLabel = if (photo.mediaType == MediaType.VIDEO) {
                    val s = (photo.durationMs / 1000L).coerceAtLeast(0L)
                    if (s > 0L) "Video (%d:%02d)".format(s / 60L, s % 60L) else "Video"
                } else {
                    "Photo"
                }
                Text(
                    text = "$srcLabel $kindLabel • $albumName • ${formatSize(photo.byteSize)}",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = { onToggleFavorite(photo) }) {
                Icon(
                    imageVector = if (photo.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "Favorite",
                    tint = if (photo.favorite) RoseAccent else TextPrimary
                )
            }

            Box {
                IconButton(onClick = { albumMenuOpen = true }) {
                    Icon(Icons.Rounded.DriveFileMove, contentDescription = "Move to album", tint = TextPrimary)
                }
                DropdownMenu(
                    expanded = albumMenuOpen,
                    onDismissRequest = { albumMenuOpen = false },
                    containerColor = ObsidianSurface
                ) {
                    DropdownMenuItem(
                        text = { Text("Vault Root", color = TextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Folder, null, tint = TextSecondary) },
                        onClick = {
                            onMoveToAlbum(photo, null)
                            albumMenuOpen = false
                        }
                    )
                    albums.forEach { album ->
                        DropdownMenuItem(
                            text = { Text(album.name, color = TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Folder, null, tint = EmeraldPrimary) },
                            onClick = {
                                onMoveToAlbum(photo, album.id)
                                albumMenuOpen = false
                            }
                        )
                    }
                }
            }

            IconButton(onClick = { confirmExport = true }) {
                Icon(Icons.Rounded.Download, contentDescription = "Export copy", tint = TextPrimary)
            }

            IconButton(onClick = { confirmDelete = true }) {
                Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = RoseAccent)
            }
        }

        // Media stage (pinch-zoom photo OR encrypted VideoView)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(photo.id, photo.mediaType) {
                    if (photo.mediaType == MediaType.PHOTO) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            if (nextScale > 1f) {
                                offsetX += pan.x
                                offsetY += pan.y
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (photo.mediaType == MediaType.VIDEO) {
                if (videoFile != null) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                val controller = MediaController(ctx)
                                controller.setAnchorView(this)
                                setMediaController(controller)
                            }
                        },
                        update = { view ->
                            val path = videoFile?.absolutePath
                            if (path != null && view.tag != path) {
                                view.tag = path
                                view.setVideoPath(path)
                                view.setOnPreparedListener { mp ->
                                    mp.isLooping = false
                                    view.start()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text("Decrypting video…", color = TextSecondary, fontSize = 13.sp)
                }
            } else if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "Private vault photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                )
            } else {
                Text("Decrypting…", color = TextSecondary, fontSize = 13.sp)
            }

            if (currentIndex > 0) {
                IconButton(
                    onClick = { currentIndex-- },
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous", tint = Color.White)
                }
            }

            if (currentIndex < photos.lastIndex) {
                IconButton(
                    onClick = { currentIndex++ },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = "Next", tint = Color.White)
                }
            }
        }

        // Private note bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianSurface)
                .border(1.dp, ObsidianBorder)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                placeholder = { Text("Add a private note…", color = TextSecondary, fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = EmeraldPrimary,
                    unfocusedBorderColor = ObsidianBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                ),
                shape = RoundedCornerShape(12.dp)
            )
            Button(
                onClick = { onSaveNote(photo, noteText.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Save", color = Color(0xFF031A12), fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = ObsidianSurface,
            title = { Text("Delete Item Permanently?", color = TextPrimary) },
            text = {
                Text(
                    "This encrypted item will be permanently erased from CloakLens.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete(photo)
                }) {
                    Text("Delete", color = RoseAccent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    if (confirmExport) {
        val destFolder = if (photo.mediaType == MediaType.VIDEO) "Movies/CloakLens" else "Pictures/CloakLens"
        AlertDialog(
            onDismissRequest = { confirmExport = false },
            containerColor = ObsidianSurface,
            title = { Text("Save Copy to Public Gallery?", color = TextPrimary) },
            text = {
                Text(
                    "This will save a decrypted copy into $destFolder so other apps and your system Gallery can see it.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExport = false
                    onExportToGallery(photo)
                }) {
                    Text("Export Copy", color = EmeraldPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmExport = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "0 KB"
    val kb = bytes / 1024.0
    return if (kb < 1024) "${kb.toInt()} KB" else String.format("%.1f MB", kb / 1024.0)
}

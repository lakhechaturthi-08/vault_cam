package com.cloaklens.vault.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cloaklens.vault.model.GalleryFilter
import com.cloaklens.vault.model.MediaType
import com.cloaklens.vault.model.PhotoSource
import com.cloaklens.vault.model.VaultAlbum
import com.cloaklens.vault.model.VaultPhoto
import com.cloaklens.vault.ui.theme.EmeraldBright
import com.cloaklens.vault.ui.theme.EmeraldContainer
import com.cloaklens.vault.ui.theme.EmeraldPrimary
import com.cloaklens.vault.ui.theme.ObsidianBg
import com.cloaklens.vault.ui.theme.ObsidianBorder
import com.cloaklens.vault.ui.theme.ObsidianSurface
import com.cloaklens.vault.ui.theme.ObsidianSurfaceElevated
import com.cloaklens.vault.ui.theme.RoseAccent
import com.cloaklens.vault.ui.theme.TextPrimary
import com.cloaklens.vault.ui.theme.TextSecondary
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(
    photos: List<VaultPhoto>,
    albums: List<VaultAlbum>,
    hasPin: Boolean,
    loadThumbnail: suspend (String) -> Bitmap?,
    onOpenCamera: (selectedAlbumId: String?) -> Unit,
    onImportPhotos: (selectedAlbumId: String?) -> Unit,
    onOpenViewer: (filteredList: List<VaultPhoto>, photoId: String) -> Unit,
    onCreateAlbum: (String) -> Unit,
    onDeleteSelected: (Set<String>) -> Unit,
    onMoveSelectedToAlbum: (Set<String>, String?) -> Unit,
    onFavoriteSelected: (Set<String>, Boolean) -> Unit,
    onLockNow: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var activeFilter by remember { mutableStateOf(GalleryFilter.ALL) }
    var selectedAlbumId by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showNewAlbumDialog by remember { mutableStateOf(false) }
    var newAlbumName by remember { mutableStateOf("") }
    var showMoveMenu by remember { mutableStateOf(false) }
    var confirmBatchDelete by remember { mutableStateOf(false) }

    val inSelectionMode = selectedIds.isNotEmpty()

    val albumMap = remember(albums) { albums.associateBy { it.id } }

    val filteredPhotos = remember(photos, activeFilter, selectedAlbumId, searchQuery, albumMap) {
        val q = searchQuery.trim().lowercase()
        photos.filter { photo ->
            if (selectedAlbumId != null && photo.albumId != selectedAlbumId) return@filter false
            when (activeFilter) {
                GalleryFilter.ALL -> Unit
                GalleryFilter.PHOTOS -> if (photo.mediaType != MediaType.PHOTO) return@filter false
                GalleryFilter.VIDEOS -> if (photo.mediaType != MediaType.VIDEO) return@filter false
                GalleryFilter.FAVORITES -> if (!photo.favorite) return@filter false
                GalleryFilter.CAMERA -> if (photo.source != PhotoSource.CAMERA) return@filter false
                GalleryFilter.IMPORTED -> if (photo.source != PhotoSource.IMPORTED) return@filter false
            }
            if (q.isNotEmpty()) {
                val noteMatch = photo.note.lowercase().contains(q)
                val albumMatch = (albumMap[photo.albumId]?.name ?: "").lowercase().contains(q)
                val dateMatch = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(photo.createdAt)).lowercase().contains(q)
                val typeMatch = photo.mediaType.key.contains(q)
                if (!noteMatch && !albumMatch && !dateMatch && !typeMatch) return@filter false
            }
            true
        }
    }

    val totalBytes = remember(photos) { photos.sumOf { it.byteSize } }
    val photoCount = remember(photos) { photos.count { it.mediaType == MediaType.PHOTO } }
    val videoCount = remember(photos) { photos.count { it.mediaType == MediaType.VIDEO } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Top Bar (normal vs selection mode)
            if (inSelectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianSurface)
                        .border(1.dp, ObsidianBorder)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { selectedIds = emptySet() }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear selection", tint = TextPrimary)
                    }
                    Text(
                        text = "${selectedIds.size} selected",
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        onFavoriteSelected(selectedIds, true)
                        selectedIds = emptySet()
                    }) {
                        Icon(Icons.Rounded.Favorite, contentDescription = "Favorite", tint = RoseAccent)
                    }
                    Box {
                        IconButton(onClick = { showMoveMenu = true }) {
                            Icon(Icons.Rounded.DriveFileMove, contentDescription = "Move to album", tint = TextPrimary)
                        }
                        DropdownMenu(
                            expanded = showMoveMenu,
                            onDismissRequest = { showMoveMenu = false },
                            containerColor = ObsidianSurface
                        ) {
                            DropdownMenuItem(
                                text = { Text("Vault Root", color = TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Folder, null, tint = TextSecondary) },
                                onClick = {
                                    onMoveSelectedToAlbum(selectedIds, null)
                                    selectedIds = emptySet()
                                    showMoveMenu = false
                                }
                            )
                            albums.forEach { album ->
                                DropdownMenuItem(
                                    text = { Text(album.name, color = TextPrimary) },
                                    leadingIcon = { Icon(Icons.Rounded.Folder, null, tint = EmeraldPrimary) },
                                    onClick = {
                                        onMoveSelectedToAlbum(selectedIds, album.id)
                                        selectedIds = emptySet()
                                        showMoveMenu = false
                                    }
                                )
                            }
                        }
                    }
                    IconButton(onClick = { confirmBatchDelete = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete selected", tint = RoseAccent)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(EmeraldContainer)
                            .border(1.dp, EmeraldPrimary.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = EmeraldBright,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "CloakLens",
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = buildString {
                                append("AES-256 Private Vault • ")
                                if (photoCount > 0 || videoCount == 0) {
                                    append("$photoCount photo${if (photoCount == 1) "" else "s"}")
                                }
                                if (videoCount > 0) {
                                    if (photoCount > 0) append(", ")
                                    append("$videoCount video${if (videoCount == 1) "" else "s"}")
                                }
                                append(" (${formatVaultBytes(totalBytes)})")
                            },
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (hasPin) {
                        IconButton(
                            onClick = onLockNow,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(ObsidianSurface)
                                .border(1.dp, ObsidianBorder, RoundedCornerShape(11.dp))
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = "Lock Vault", tint = EmeraldBright, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }

                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(ObsidianSurface)
                            .border(1.dp, ObsidianBorder, RoundedCornerShape(11.dp))
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = TextPrimary, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search private notes, albums, or dates…", color = TextSecondary, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ObsidianSurface,
                    unfocusedContainerColor = ObsidianSurface,
                    focusedBorderColor = EmeraldPrimary,
                    unfocusedBorderColor = ObsidianBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Filter chips row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChipPill("All", activeFilter == GalleryFilter.ALL && selectedAlbumId == null) {
                    activeFilter = GalleryFilter.ALL
                    selectedAlbumId = null
                }
                FilterChipPill("Photos", activeFilter == GalleryFilter.PHOTOS) {
                    activeFilter = GalleryFilter.PHOTOS
                }
                FilterChipPill("Videos", activeFilter == GalleryFilter.VIDEOS) {
                    activeFilter = GalleryFilter.VIDEOS
                }
                FilterChipPill("Favorites", activeFilter == GalleryFilter.FAVORITES) {
                    activeFilter = GalleryFilter.FAVORITES
                }
                FilterChipPill("Camera", activeFilter == GalleryFilter.CAMERA) {
                    activeFilter = GalleryFilter.CAMERA
                }
                FilterChipPill("Imported", activeFilter == GalleryFilter.IMPORTED) {
                    activeFilter = GalleryFilter.IMPORTED
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Albums row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AlbumChipPill(
                    label = "All Albums",
                    selected = selectedAlbumId == null,
                    onClick = { selectedAlbumId = null }
                )
                albums.forEach { album ->
                    AlbumChipPill(
                        label = album.name,
                        selected = selectedAlbumId == album.id,
                        onClick = {
                            selectedAlbumId = if (selectedAlbumId == album.id) null else album.id
                        }
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ObsidianSurface)
                        .border(1.dp, EmeraldPrimary.copy(alpha = 0.4f), RoundedCornerShape(50))
                        .clickable { showNewAlbumDialog = true }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, tint = EmeraldBright, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("New Album", color = EmeraldBright, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Photo grid or Empty state
            if (filteredPhotos.isEmpty()) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(ObsidianSurface)
                            .border(1.dp, ObsidianBorder, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = if (photos.isEmpty()) "Your encrypted vault is empty" else "No matching items",
                        color = TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Photos & videos taken with CloakLens Camera are encrypted with AES-256 inside private app storage—never added to your Android Gallery or Google Photos.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onOpenCamera(selectedAlbumId) },
                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.CameraAlt, null, tint = Color(0xFF031A12), modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Photo / Video", color = Color(0xFF031A12), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = { onImportPhotos(selectedAlbumId) },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.AddPhotoAlternate, null, tint = TextPrimary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import", color = TextPrimary, fontSize = 13.sp)
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredPhotos, key = { it.id }) { photo ->
                        val isSelected = photo.id in selectedIds
                        VaultPhotoTile(
                            photo = photo,
                            isSelected = isSelected,
                            loadThumbnail = loadThumbnail,
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (inSelectionMode) {
                                            selectedIds = if (isSelected) selectedIds - photo.id else selectedIds + photo.id
                                        } else {
                                            onOpenViewer(filteredPhotos, photo.id)
                                        }
                                    },
                                    onLongClick = {
                                        selectedIds = if (isSelected) selectedIds - photo.id else selectedIds + photo.id
                                    }
                                )
                        )
                    }
                }
            }
        }

        // Floating Bottom Bar
        if (!inSelectionMode) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(ObsidianSurface.copy(alpha = 0.96f))
                    .border(1.dp, ObsidianBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { onOpenCamera(selectedAlbumId) },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = Color(0xFF031A12), modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(7.dp))
                    Text("Private Camera", color = Color(0xFF031A12), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }

                Button(
                    onClick = { onImportPhotos(selectedAlbumId) },
                    colors = ButtonDefaults.buttonColors(containerColor = ObsidianSurfaceElevated),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import", color = TextPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                }
            }
        }
    }

    if (showNewAlbumDialog) {
        AlertDialog(
            onDismissRequest = { showNewAlbumDialog = false },
            containerColor = ObsidianSurface,
            title = { Text("Create Private Album", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = newAlbumName,
                    onValueChange = { newAlbumName = it },
                    placeholder = { Text("e.g., IDs, Travel, Receipts", color = TextSecondary) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldPrimary,
                        unfocusedBorderColor = ObsidianBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newAlbumName.trim().isNotEmpty()) {
                            onCreateAlbum(newAlbumName.trim())
                            newAlbumName = ""
                            showNewAlbumDialog = false
                        }
                    }
                ) {
                    Text("Create", color = EmeraldPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewAlbumDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    if (confirmBatchDelete) {
        AlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            containerColor = ObsidianSurface,
            title = { Text("Delete ${selectedIds.size} Photo(s)?", color = TextPrimary) },
            text = { Text("Selected photos will be permanently wiped from encrypted storage.", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteSelected(selectedIds)
                    selectedIds = emptySet()
                    confirmBatchDelete = false
                }) {
                    Text("Delete", color = RoseAccent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBatchDelete = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun VaultPhotoTile(
    photo: VaultPhoto,
    isSelected: Boolean,
    loadThumbnail: suspend (String) -> Bitmap?,
    modifier: Modifier = Modifier
) {
    var thumb by remember(photo.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(photo.id) {
        thumb = loadThumbnail(photo.id)
    }

    Box(
        modifier = modifier
            .background(ObsidianSurface)
            .border(
                width = if (isSelected) 2.5.dp else 1.dp,
                color = if (isSelected) EmeraldPrimary else ObsidianBorder,
                shape = RoundedCornerShape(12.dp)
            )
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = "Vault item",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (photo.mediaType == MediaType.VIDEO) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    contentDescription = "Video",
                    tint = EmeraldBright,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        if (photo.mediaType == MediaType.VIDEO) {
            val totalSec = (photo.durationMs / 1000L).coerceAtLeast(0L)
            val durLabel = if (totalSec > 0L) "%d:%02d".format(totalSec / 60L, totalSec % 60L) else "Video"
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = if (photo.note.isNotEmpty()) 22.dp else 6.dp, end = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                Spacer(modifier = Modifier.width(2.dp))
                Text(text = durLabel, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (photo.favorite) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Favorite, contentDescription = null, tint = RoseAccent, modifier = Modifier.size(13.dp))
            }
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(EmeraldPrimary.copy(alpha = 0.25f))
            )
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = "Selected",
                tint = EmeraldBright,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
            )
        }

        if (photo.note.isNotEmpty()) {
            Text(
                text = photo.note,
                color = TextPrimary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun FilterChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = if (selected) Color(0xFF031A12) else TextSecondary,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) EmeraldPrimary else ObsidianSurface)
            .border(1.dp, if (selected) EmeraldPrimary else ObsidianBorder, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    )
}

@Composable
private fun AlbumChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) EmeraldContainer else ObsidianSurface)
            .border(1.dp, if (selected) EmeraldPrimary else ObsidianBorder, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Rounded.Folder,
            contentDescription = null,
            tint = if (selected) EmeraldBright else TextSecondary,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = if (selected) EmeraldBright else TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatVaultBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    return if (kb < 1024) "${kb.toInt()} KB" else String.format("%.1f MB", kb / 1024.0)
}

package com.cloaklens.vault

import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.cloaklens.vault.model.AutoLockOption
import com.cloaklens.vault.model.VaultPhoto
import com.cloaklens.vault.security.PinSecurityManager
import com.cloaklens.vault.storage.VaultRepository
import com.cloaklens.vault.ui.components.CameraScreen
import com.cloaklens.vault.ui.components.GalleryScreen
import com.cloaklens.vault.ui.components.LockScreen
import com.cloaklens.vault.ui.components.PhotoViewerScreen
import com.cloaklens.vault.ui.components.PinSetupScreen
import com.cloaklens.vault.ui.components.SettingsScreen
import com.cloaklens.vault.ui.theme.CloakLensTheme
import kotlinx.coroutines.launch

private sealed interface ActiveScreen {
    data object Gallery : ActiveScreen
    data class Camera(val targetAlbumId: String?) : ActiveScreen
    data class Viewer(val list: List<VaultPhoto>, val initialId: String) : ActiveScreen
    data object Settings : ActiveScreen
}

class MainActivity : FragmentActivity() {

    private lateinit var repository: VaultRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        repository = VaultRepository(this)

        setContent {
            CloakLensTheme {
                val scope = rememberCoroutineScope()
                var settings by remember { mutableStateOf(repository.getSettings()) }
                var albums by remember { mutableStateOf(repository.getAlbums()) }
                var photos by remember { mutableStateOf(repository.getPhotos()) }
                var isLocked by remember { mutableStateOf(settings.hasPin) }
                var activeScreen by remember { mutableStateOf<ActiveScreen>(ActiveScreen.Gallery) }
                var importTargetAlbumId by remember { mutableStateOf<String?>(null) }
                var pendingBackupPassword by remember { mutableStateOf<String?>(null) }
                var backgroundedAtMs by remember { mutableStateOf<Long?>(null) }

                val biometricAvailable = remember {
                    PinSecurityManager.isBiometricAvailable(this@MainActivity)
                }

                // Apply or clear FLAG_SECURE for screenshot & recents protection
                LaunchedEffect(settings.blockScreenshots) {
                    if (settings.blockScreenshots) {
                        window.setFlags(
                            WindowManager.LayoutParams.FLAG_SECURE,
                            WindowManager.LayoutParams.FLAG_SECURE
                        )
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }

                // Auto-lock when app leaves foreground
                DisposableEffect(Unit) {
                    val observer = object : DefaultLifecycleObserver {
                        override fun onStop(owner: LifecycleOwner) {
                            backgroundedAtMs = System.currentTimeMillis()
                            if (settings.hasPin && settings.autoLockOption == AutoLockOption.IMMEDIATE) {
                                repository.clearMemoryCaches()
                                isLocked = true
                            }
                        }

                        override fun onStart(owner: LifecycleOwner) {
                            val leftAt = backgroundedAtMs ?: return
                            backgroundedAtMs = null
                            val opt = settings.autoLockOption
                            if (settings.hasPin && opt != AutoLockOption.NEVER && opt != AutoLockOption.IMMEDIATE) {
                                val elapsedSec = (System.currentTimeMillis() - leftAt) / 1000L
                                if (elapsedSec >= opt.seconds) {
                                    repository.clearMemoryCaches()
                                    isLocked = true
                                }
                            }
                        }
                    }
                    ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
                    onDispose {
                        ProcessLifecycleOwner.get().lifecycle.removeObserver(observer)
                    }
                }

                val pickMediaLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.PickMultipleVisualMedia()
                ) { uris: List<Uri> ->
                    if (uris.isNotEmpty()) {
                        scope.launch {
                            var added = 0
                            for (uri in uris) {
                                if (repository.importFromUri(uri, importTargetAlbumId) != null) {
                                    added++
                                }
                            }
                            photos = repository.getPhotos()
                            Toast.makeText(
                                this@MainActivity,
                                "Encrypted & imported $added item(s)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }

                val exportBackupLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/octet-stream")
                ) { uri: Uri? ->
                    val pwd = pendingBackupPassword
                    pendingBackupPassword = null
                    if (uri != null && pwd != null) {
                        scope.launch {
                            val ok = repository.exportEncryptedBackup(uri, pwd)
                            Toast.makeText(
                                this@MainActivity,
                                if (ok) "Encrypted backup saved" else "Backup export failed",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }

                val restoreBackupLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    val pwd = pendingBackupPassword
                    pendingBackupPassword = null
                    if (uri != null && pwd != null) {
                        scope.launch {
                            val count = repository.restoreEncryptedBackup(uri, pwd)
                            when {
                                count >= 0 -> {
                                    albums = repository.getAlbums()
                                    photos = repository.getPhotos()
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Restored $count item(s)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                count == -2 -> Toast.makeText(
                                    this@MainActivity,
                                    "Incorrect backup password",
                                    Toast.LENGTH_SHORT
                                ).show()
                                else -> Toast.makeText(
                                    this@MainActivity,
                                    "Invalid backup file",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }

                BackHandler(enabled = !isLocked && activeScreen != ActiveScreen.Gallery) {
                    activeScreen = ActiveScreen.Gallery
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    if (!settings.hasPin && !settings.pinOnboardingDismissed && photos.isEmpty()) {
                        PinSetupScreen(
                            onSetPin = { pin ->
                                repository.setPin(pin)
                                settings = repository.getSettings()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Vault protected with your PIN",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onSkip = {
                                repository.setPinOnboardingDismissed(true)
                                settings = repository.getSettings()
                            }
                        )
                    } else if (isLocked && settings.hasPin) {
                        LockScreen(
                            pinLength = settings.pinLength,
                            biometricAvailable = biometricAvailable,
                            biometricEnabled = settings.biometricEnabled,
                            onVerifyPin = { pin -> repository.verifyPin(pin) },
                            onRequestBiometric = {
                                PinSecurityManager.showBiometricPrompt(
                                    activity = this@MainActivity,
                                    onSuccess = { isLocked = false },
                                    onError = { msg ->
                                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                    }
                                )
                            },
                            onUnlocked = { isLocked = false }
                        )
                    } else {
                        when (val screen = activeScreen) {
                            is ActiveScreen.Gallery -> {
                                GalleryScreen(
                                    photos = photos,
                                    albums = albums,
                                    hasPin = settings.hasPin,
                                    loadThumbnail = { id -> repository.loadThumbnail(id) },
                                    onOpenCamera = { albumId ->
                                        activeScreen = ActiveScreen.Camera(albumId)
                                    },
                                    onImportPhotos = { albumId ->
                                        importTargetAlbumId = albumId
                                        pickMediaLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                        )
                                    },
                                    onOpenViewer = { filteredList, photoId ->
                                        activeScreen = ActiveScreen.Viewer(filteredList, photoId)
                                    },
                                    onCreateAlbum = { name ->
                                        repository.createAlbum(name)
                                        albums = repository.getAlbums()
                                    },
                                    onDeleteSelected = { ids ->
                                        scope.launch {
                                            repository.deletePhotos(ids)
                                            photos = repository.getPhotos()
                                        }
                                    },
                                    onMoveSelectedToAlbum = { ids, albumId ->
                                        repository.movePhotosToAlbum(ids, albumId)
                                        photos = repository.getPhotos()
                                    },
                                    onFavoriteSelected = { ids, fav ->
                                        repository.toggleFavoriteForAll(ids, fav)
                                        photos = repository.getPhotos()
                                    },
                                    onLockNow = {
                                        repository.clearMemoryCaches()
                                        isLocked = true
                                    },
                                    onOpenSettings = {
                                        activeScreen = ActiveScreen.Settings
                                    }
                                )
                            }

                            is ActiveScreen.Camera -> {
                                CameraScreen(
                                    albums = albums,
                                    selectedAlbumId = screen.targetAlbumId,
                                    lastPhoto = photos.firstOrNull(),
                                    loadThumb = { id -> repository.loadThumbnail(id) },
                                    createTempRecordingFile = { repository.createTempRecordingFile() },
                                    onCaptureImageProxy = { proxy, albumId, mirror ->
                                        val saved = repository.saveCapturedImageProxy(proxy, albumId, mirror)
                                        if (saved != null) {
                                            photos = repository.getPhotos()
                                            Toast.makeText(
                                                this@MainActivity,
                                                "Photo saved to encrypted vault",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        saved
                                    },
                                    onVideoRecorded = { tempFile, albumId ->
                                        val saved = repository.saveRecordedVideoFile(tempFile, albumId)
                                        if (saved != null) {
                                            photos = repository.getPhotos()
                                            Toast.makeText(
                                                this@MainActivity,
                                                "Video saved to encrypted vault",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        saved
                                    },
                                    onOpenLastPhoto = { p ->
                                        activeScreen = ActiveScreen.Viewer(photos, p.id)
                                    },
                                    onClose = { activeScreen = ActiveScreen.Gallery }
                                )
                            }

                            is ActiveScreen.Viewer -> {
                                val latestList = remember(photos, screen.list) {
                                    val ids = screen.list.map { it.id }.toSet()
                                    photos.filter { it.id in ids }
                                }
                                PhotoViewerScreen(
                                    photos = latestList,
                                    initialPhotoId = screen.initialId,
                                    albums = albums,
                                    loadFullBitmap = { id -> repository.loadFullBitmap(id) },
                                    prepareDecryptedVideoFile = { p -> repository.prepareDecryptedVideoFile(p) },
                                    onCleanupPlaybackTemp = { repository.clearPlaybackTempFiles() },
                                    onToggleFavorite = { p ->
                                        repository.updatePhoto(p.copy(favorite = !p.favorite))
                                        photos = repository.getPhotos()
                                    },
                                    onSaveNote = { p, note ->
                                        repository.updatePhoto(p.copy(note = note))
                                        photos = repository.getPhotos()
                                        Toast.makeText(this@MainActivity, "Note saved", Toast.LENGTH_SHORT).show()
                                    },
                                    onMoveToAlbum = { p, albumId ->
                                        repository.updatePhoto(p.copy(albumId = albumId))
                                        photos = repository.getPhotos()
                                        Toast.makeText(this@MainActivity, "Moved to album", Toast.LENGTH_SHORT).show()
                                    },
                                    onExportToGallery = { p ->
                                        scope.launch {
                                            val ok = repository.exportMediaToPublicGallery(p)
                                            Toast.makeText(
                                                this@MainActivity,
                                                if (ok) "Exported copy to public gallery" else "Export failed",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    onDelete = { p ->
                                        scope.launch {
                                            repository.deletePhotos(setOf(p.id))
                                            val remaining = repository.getPhotos()
                                            photos = remaining
                                            val listIds = screen.list.map { x -> x.id }.toSet()
                                            if (remaining.none { it.id in listIds }) {
                                                activeScreen = ActiveScreen.Gallery
                                            }
                                        }
                                    },
                                    onClose = { activeScreen = ActiveScreen.Gallery }
                                )
                            }

                            is ActiveScreen.Settings -> {
                                SettingsScreen(
                                    settings = settings,
                                    albums = albums,
                                    biometricAvailable = biometricAvailable,
                                    onSetPin = { pin ->
                                        repository.setPin(pin)
                                        settings = repository.getSettings()
                                        Toast.makeText(this@MainActivity, "PIN enabled", Toast.LENGTH_SHORT).show()
                                    },
                                    onRemovePin = {
                                        repository.removePin()
                                        settings = repository.getSettings()
                                        Toast.makeText(this@MainActivity, "PIN removed", Toast.LENGTH_SHORT).show()
                                    },
                                    onToggleBiometric = { enabled ->
                                        repository.setBiometricEnabled(enabled)
                                        settings = repository.getSettings()
                                    },
                                    onChangeAutoLock = { opt ->
                                        repository.setAutoLockOption(opt)
                                        settings = repository.getSettings()
                                    },
                                    onToggleBlockScreenshots = { enabled ->
                                        repository.setBlockScreenshots(enabled)
                                        settings = repository.getSettings()
                                    },
                                    onDeleteAlbum = { albumId ->
                                        repository.deleteAlbum(albumId)
                                        albums = repository.getAlbums()
                                        photos = repository.getPhotos()
                                    },
                                    onExportEncryptedBackup = { pwd ->
                                        pendingBackupPassword = pwd
                                        exportBackupLauncher.launch("cloaklens_backup.cloak")
                                    },
                                    onRestoreEncryptedBackup = { pwd ->
                                        pendingBackupPassword = pwd
                                        restoreBackupLauncher.launch(arrayOf("*/*"))
                                    },
                                    onWipeAll = {
                                        scope.launch {
                                            repository.wipeAllVaultData()
                                            albums = emptyList()
                                            photos = emptyList()
                                            activeScreen = ActiveScreen.Gallery
                                            Toast.makeText(this@MainActivity, "Vault wiped", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onClose = { activeScreen = ActiveScreen.Gallery }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

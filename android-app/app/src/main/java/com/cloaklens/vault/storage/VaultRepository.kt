package com.cloaklens.vault.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.LruCache
import androidx.camera.core.ImageProxy
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.cloaklens.vault.model.AutoLockOption
import com.cloaklens.vault.model.MediaType
import com.cloaklens.vault.model.PhotoSource
import com.cloaklens.vault.model.VaultAlbum
import com.cloaklens.vault.model.VaultPhoto
import com.cloaklens.vault.model.VaultSettings
import com.cloaklens.vault.security.PinSecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class VaultRepository(context: Context) {

    private val appContext = context.applicationContext

    private val masterKey: MasterKey by lazy {
        MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    private val prefs by lazy {
        EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // App-private internal directories: invisible to system Gallery, MediaStore, and Google Photos.
    private val mediaDir: File by lazy {
        File(appContext.filesDir, "vault_media").apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
        }
    }

    private val thumbDir: File by lazy {
        File(appContext.filesDir, "vault_thumbs").apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
        }
    }

    private val playbackTmpDir: File by lazy {
        File(appContext.cacheDir, "vault_playback_tmp").apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
        }
    }

    private val recTmpDir: File by lazy {
        File(appContext.cacheDir, "vault_rec_tmp").apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
        }
    }

    private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val fullCache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    init {
        clearPlaybackTempFiles()
        clearRecTempFiles()
    }

    fun clearMemoryCaches() {
        thumbCache.evictAll()
        fullCache.evictAll()
        clearPlaybackTempFiles()
    }

    fun clearPlaybackTempFiles() {
        playbackTmpDir.listFiles()?.forEach { if (it.name != ".nomedia") it.delete() }
    }

    private fun clearRecTempFiles() {
        recTmpDir.listFiles()?.forEach { if (it.name != ".nomedia") it.delete() }
    }

    // --- Settings & PIN ---

    fun getSettings(): VaultSettings {
        val hasPin = !prefs.getString(KEY_PIN_HASH, null).isNullOrEmpty()
        return VaultSettings(
            hasPin = hasPin,
            pinLength = prefs.getInt(KEY_PIN_LENGTH, 4),
            biometricEnabled = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false),
            autoLockOption = AutoLockOption.fromSeconds(
                prefs.getInt(KEY_AUTO_LOCK_SECONDS, AutoLockOption.IMMEDIATE.seconds)
            ),
            blockScreenshots = prefs.getBoolean(KEY_BLOCK_SCREENSHOTS, true),
            pinOnboardingDismissed = prefs.getBoolean(KEY_PIN_ONBOARDING_DISMISSED, false)
        )
    }

    fun setPinOnboardingDismissed(dismissed: Boolean) {
        prefs.edit().putBoolean(KEY_PIN_ONBOARDING_DISMISSED, dismissed).apply()
    }

    fun setPin(pin: String) {
        val salt = PinSecurityManager.generateSalt()
        val hash = PinSecurityManager.hashPin(pin, salt)
        prefs.edit()
            .putString(KEY_PIN_SALT, salt)
            .putString(KEY_PIN_HASH, hash)
            .putInt(KEY_PIN_LENGTH, pin.length)
            .putBoolean(KEY_PIN_ONBOARDING_DISMISSED, true)
            .apply()
    }

    fun removePin() {
        prefs.edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_LENGTH)
            .putBoolean(KEY_BIOMETRIC_ENABLED, false)
            .apply()
    }

    fun verifyPin(pin: String): Boolean {
        val salt = prefs.getString(KEY_PIN_SALT, null) ?: return false
        val hash = prefs.getString(KEY_PIN_HASH, null) ?: return false
        return PinSecurityManager.verifyPin(pin, salt, hash)
    }

    fun setBiometricEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, enabled).apply()
    }

    fun setAutoLockOption(option: AutoLockOption) {
        prefs.edit().putInt(KEY_AUTO_LOCK_SECONDS, option.seconds).apply()
    }

    fun setBlockScreenshots(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BLOCK_SCREENSHOTS, enabled).apply()
    }

    // --- Albums ---

    fun getAlbums(): List<VaultAlbum> {
        val raw = prefs.getString(KEY_ALBUMS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        VaultAlbum(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun createAlbum(name: String): VaultAlbum {
        val cleaned = name.trim().take(32)
        val album = VaultAlbum(
            id = "alb_${UUID.randomUUID().toString().take(8)}",
            name = cleaned,
            createdAt = System.currentTimeMillis()
        )
        saveAlbums(getAlbums() + album)
        return album
    }

    fun deleteAlbum(albumId: String) {
        saveAlbums(getAlbums().filterNot { it.id == albumId })
        val updatedPhotos = getPhotos().map {
            if (it.albumId == albumId) it.copy(albumId = null) else it
        }
        savePhotosIndex(updatedPhotos)
    }

    private fun saveAlbums(albums: List<VaultAlbum>) {
        val arr = JSONArray()
        albums.forEach { a ->
            arr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("name", a.name)
                    put("createdAt", a.createdAt)
                }
            )
        }
        prefs.edit().putString(KEY_ALBUMS_JSON, arr.toString()).apply()
    }

    // --- Media Metadata ---

    fun getPhotos(): List<VaultPhoto> {
        val raw = prefs.getString(KEY_PHOTOS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val mType = MediaType.fromKey(obj.optString("mediaType", "photo"))
                    add(
                        VaultPhoto(
                            id = obj.getString("id"),
                            createdAt = obj.getLong("createdAt"),
                            albumId = obj.optStringNullable("albumId"),
                            source = PhotoSource.fromKey(obj.optString("source")),
                            favorite = obj.optBoolean("favorite", false),
                            note = obj.optString("note", ""),
                            byteSize = obj.optLong("byteSize", 0L),
                            width = obj.optInt("width", 0),
                            height = obj.optInt("height", 0),
                            mediaType = mType,
                            mimeType = obj.optString(
                                "mimeType",
                                if (mType == MediaType.VIDEO) "video/mp4" else "image/jpeg"
                            ),
                            durationMs = obj.optLong("durationMs", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.createdAt }
        }.getOrDefault(emptyList())
    }

    private fun savePhotosIndex(photos: List<VaultPhoto>) {
        val arr = JSONArray()
        photos.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("createdAt", p.createdAt)
                    put("albumId", p.albumId ?: "")
                    put("source", p.source.key)
                    put("favorite", p.favorite)
                    put("note", p.note)
                    put("byteSize", p.byteSize)
                    put("width", p.width)
                    put("height", p.height)
                    put("mediaType", p.mediaType.key)
                    put("mimeType", p.mimeType)
                    put("durationMs", p.durationMs)
                }
            )
        }
        prefs.edit().putString(KEY_PHOTOS_JSON, arr.toString()).apply()
    }

    // --- Encrypted Media I/O ---

    private fun encryptedFile(targetFile: File): EncryptedFile =
        EncryptedFile.Builder(
            appContext,
            targetFile,
            masterKey,
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
        ).build()

    private fun writeEncryptedBytes(targetFile: File, data: ByteArray) {
        if (targetFile.exists()) targetFile.delete()
        encryptedFile(targetFile).openFileOutput().use { it.write(data) }
    }

    private fun writeEncryptedStream(targetFile: File, input: InputStream): Long {
        if (targetFile.exists()) targetFile.delete()
        var written = 0L
        val buffer = ByteArray(16 * 1024)
        encryptedFile(targetFile).openFileOutput().use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
                written += read
            }
        }
        return written
    }

    private fun readEncryptedBytes(sourceFile: File): ByteArray? {
        if (!sourceFile.exists()) return null
        return runCatching {
            encryptedFile(sourceFile).openFileInput().use { it.readBytes() }
        }.getOrNull()
    }

    fun createTempRecordingFile(): File =
        File(recTmpDir, "rec_${System.currentTimeMillis()}.mp4")

    suspend fun saveCapturedImageProxy(
        imageProxy: ImageProxy,
        albumId: String?,
        mirrorHorizontal: Boolean
    ): VaultPhoto? = withContext(Dispatchers.IO) {
        try {
            val buffer = imageProxy.planes[0].buffer
            val rawBytes = ByteArray(buffer.remaining())
            buffer.get(rawBytes)
            val rotation = imageProxy.imageInfo.rotationDegrees

            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                ?: return@withContext null

            val matrix = Matrix().apply {
                if (rotation != 0) postRotate(rotation.toFloat())
                if (mirrorHorizontal) postScale(-1f, 1f)
            }
            val oriented = if (rotation != 0 || mirrorHorizontal) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            persistBitmapToVault(oriented, PhotoSource.CAMERA, albumId)
        } finally {
            imageProxy.close()
        }
    }

    suspend fun saveRecordedVideoFile(
        tempFile: File,
        albumId: String?
    ): VaultPhoto? = withContext(Dispatchers.IO) {
        try {
            if (!tempFile.exists() || tempFile.length() == 0L) return@withContext null
            val meta = extractVideoMetadata { retriever ->
                retriever.setDataSource(tempFile.absolutePath)
            }
            val id = "vd_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val writtenBytes = FileInputStream(tempFile).use { input ->
                writeEncryptedStream(File(mediaDir, "$id.enc"), input)
            }
            meta.thumbBitmap?.let { bmp ->
                val thumbStream = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, thumbStream)
                writeEncryptedBytes(File(thumbDir, "$id.enc"), thumbStream.toByteArray())
                thumbCache.put(id, bmp)
            }

            val videoItem = VaultPhoto(
                id = id,
                createdAt = System.currentTimeMillis(),
                albumId = albumId,
                source = PhotoSource.CAMERA,
                favorite = false,
                note = "",
                byteSize = writtenBytes,
                width = meta.width,
                height = meta.height,
                mediaType = MediaType.VIDEO,
                mimeType = "video/mp4",
                durationMs = meta.durationMs
            )
            val current = getPhotos().toMutableList()
            current.add(0, videoItem)
            savePhotosIndex(current)
            videoItem
        } finally {
            tempFile.delete()
        }
    }

    suspend fun importFromUri(uri: Uri, albumId: String?): VaultPhoto? = withContext(Dispatchers.IO) {
        val mime = appContext.contentResolver.getType(uri) ?: ""
        if (mime.startsWith("video/")) {
            val meta = extractVideoMetadata { retriever ->
                retriever.setDataSource(appContext, uri)
            }
            val id = "vd_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val writtenBytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                writeEncryptedStream(File(mediaDir, "$id.enc"), input)
            } ?: return@withContext null

            meta.thumbBitmap?.let { bmp ->
                val thumbStream = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, thumbStream)
                writeEncryptedBytes(File(thumbDir, "$id.enc"), thumbStream.toByteArray())
                thumbCache.put(id, bmp)
            }

            val videoItem = VaultPhoto(
                id = id,
                createdAt = System.currentTimeMillis(),
                albumId = albumId,
                source = PhotoSource.IMPORTED,
                favorite = false,
                note = "",
                byteSize = writtenBytes,
                width = meta.width,
                height = meta.height,
                mediaType = MediaType.VIDEO,
                mimeType = mime.ifEmpty { "video/mp4" },
                durationMs = meta.durationMs
            )
            val current = getPhotos().toMutableList()
            current.add(0, videoItem)
            savePhotosIndex(current)
            return@withContext videoItem
        }

        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return@withContext null
        val decoded = decodeSampledBitmap(bytes, MAX_IMAGE_DIM) ?: return@withContext null
        persistBitmapToVault(decoded, PhotoSource.IMPORTED, albumId)
    }

    private fun persistBitmapToVault(
        bitmap: Bitmap,
        source: PhotoSource,
        albumId: String?
    ): VaultPhoto {
        val scaled = scaleDownIfNeeded(bitmap, MAX_IMAGE_DIM)
        if (scaled !== bitmap) bitmap.recycle()

        // Re-encoding bitmap strips all EXIF metadata (GPS, camera serial, timestamps).
        val fullStream = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 90, fullStream)
        val fullBytes = fullStream.toByteArray()

        val thumbBitmap = scaleDownIfNeeded(scaled, THUMB_DIM)
        val thumbStream = ByteArrayOutputStream()
        thumbBitmap.compress(Bitmap.CompressFormat.JPEG, 82, thumbStream)
        val thumbBytes = thumbStream.toByteArray()

        val id = "ph_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        writeEncryptedBytes(File(mediaDir, "$id.enc"), fullBytes)
        writeEncryptedBytes(File(thumbDir, "$id.enc"), thumbBytes)

        thumbCache.put(id, thumbBitmap)
        fullCache.put(id, scaled)

        val photo = VaultPhoto(
            id = id,
            createdAt = System.currentTimeMillis(),
            albumId = albumId,
            source = source,
            favorite = false,
            note = "",
            byteSize = fullBytes.size.toLong(),
            width = scaled.width,
            height = scaled.height,
            mediaType = MediaType.PHOTO,
            mimeType = "image/jpeg",
            durationMs = 0L
        )
        val current = getPhotos().toMutableList()
        current.add(0, photo)
        savePhotosIndex(current)
        return photo
    }

    suspend fun loadThumbnail(photoId: String): Bitmap? = withContext(Dispatchers.IO) {
        thumbCache.get(photoId)?.let { return@withContext it }
        val bytes = readEncryptedBytes(File(thumbDir, "$photoId.enc"))
            ?: readEncryptedBytes(File(mediaDir, "$photoId.enc"))
            ?: return@withContext null
        val bmp = decodeSampledBitmap(bytes, THUMB_DIM) ?: return@withContext null
        thumbCache.put(photoId, bmp)
        bmp
    }

    suspend fun loadFullBitmap(photoId: String): Bitmap? = withContext(Dispatchers.IO) {
        fullCache.get(photoId)?.let { return@withContext it }
        val bytes = readEncryptedBytes(File(mediaDir, "$photoId.enc")) ?: return@withContext null
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
        fullCache.put(photoId, bmp)
        bmp
    }

    suspend fun prepareDecryptedVideoFile(photo: VaultPhoto): File? = withContext(Dispatchers.IO) {
        val src = File(mediaDir, "${photo.id}.enc")
        if (!src.exists()) return@withContext null
        clearPlaybackTempFiles()
        val ext = if (photo.mimeType.contains("webm")) "webm" else "mp4"
        val outFile = File(playbackTmpDir, "${photo.id}.$ext")
        runCatching {
            val buffer = ByteArray(16 * 1024)
            encryptedFile(src).openFileInput().use { input ->
                FileOutputStream(outFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            outFile
        }.getOrNull()
    }

    fun updatePhoto(updated: VaultPhoto) {
        val next = getPhotos().map { if (it.id == updated.id) updated else it }
        savePhotosIndex(next)
    }

    fun movePhotosToAlbum(photoIds: Set<String>, albumId: String?) {
        val next = getPhotos().map {
            if (it.id in photoIds) it.copy(albumId = albumId) else it
        }
        savePhotosIndex(next)
    }

    fun toggleFavoriteForAll(photoIds: Set<String>, favorite: Boolean) {
        val next = getPhotos().map {
            if (it.id in photoIds) it.copy(favorite = favorite) else it
        }
        savePhotosIndex(next)
    }

    suspend fun deletePhotos(photoIds: Set<String>) = withContext(Dispatchers.IO) {
        photoIds.forEach { id ->
            File(mediaDir, "$id.enc").delete()
            File(thumbDir, "$id.enc").delete()
            thumbCache.remove(id)
            fullCache.remove(id)
        }
        clearPlaybackTempFiles()
        val remaining = getPhotos().filterNot { it.id in photoIds }
        savePhotosIndex(remaining)
    }

    suspend fun wipeAllVaultData() = withContext(Dispatchers.IO) {
        clearMemoryCaches()
        clearRecTempFiles()
        mediaDir.listFiles()?.forEach { if (it.name != ".nomedia") it.delete() }
        thumbDir.listFiles()?.forEach { if (it.name != ".nomedia") it.delete() }
        savePhotosIndex(emptyList())
        saveAlbums(emptyList())
    }

    suspend fun exportMediaToPublicGallery(photo: VaultPhoto): Boolean = withContext(Dispatchers.IO) {
        val src = File(mediaDir, "${photo.id}.enc")
        if (!src.exists()) return@withContext false

        val isVideo = photo.mediaType == MediaType.VIDEO
        val ext = if (isVideo) {
            if (photo.mimeType.contains("webm")) "webm" else "mp4"
        } else {
            "jpg"
        }

        val values = ContentValues().apply {
            if (isVideo) {
                put(MediaStore.Video.Media.DISPLAY_NAME, "CloakLens_${System.currentTimeMillis()}.$ext")
                put(MediaStore.Video.Media.MIME_TYPE, photo.mimeType.ifEmpty { "video/mp4" })
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CloakLens")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            } else {
                put(MediaStore.Images.Media.DISPLAY_NAME, "CloakLens_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CloakLens")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
        }

        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val resolver = appContext.contentResolver
        val uri = resolver.insert(collection, values) ?: return@withContext false

        val wrote = runCatching {
            val buf = ByteArray(16 * 1024)
            encryptedFile(src).openFileInput().use { input ->
                resolver.openOutputStream(uri)?.use { output ->
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        output.write(buf, 0, r)
                    }
                } ?: error("No stream")
            }
        }.isSuccess

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(
                if (isVideo) MediaStore.Video.Media.IS_PENDING else MediaStore.Images.Media.IS_PENDING,
                0
            )
            resolver.update(uri, values, null, null)
        }
        wrote
    }

    // --- Password-Encrypted Cross-Device Backup (.cloak v2 binary + v1 JSON compat) ---

    suspend fun exportEncryptedBackup(destUri: Uri, password: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val items = getPhotos()
                val random = SecureRandom()
                val salt = ByteArray(16).also { random.nextBytes(it) }
                val key = deriveAesKey(password, salt)

                val manifest = JSONObject().apply {
                    put("app", "CloakLens")
                    put("version", 2)
                    put("exportedAt", System.currentTimeMillis())
                    put("albums", JSONArray().apply {
                        getAlbums().forEach { a ->
                            put(JSONObject().apply {
                                put("id", a.id)
                                put("name", a.name)
                                put("createdAt", a.createdAt)
                            })
                        }
                    })
                    put("items", JSONArray().apply {
                        items.forEach { p ->
                            put(JSONObject().apply {
                                put("id", p.id)
                                put("createdAt", p.createdAt)
                                put("albumId", p.albumId ?: JSONObject.NULL)
                                put("source", p.source.key)
                                put("favorite", p.favorite)
                                put("note", p.note)
                                put("mediaType", p.mediaType.key)
                                put("mimeType", p.mimeType)
                                put("durationSec", p.durationMs / 1000.0)
                                put("width", p.width)
                                put("height", p.height)
                                put("size", p.byteSize)
                            })
                        }
                    })
                }.toString().toByteArray(Charsets.UTF_8)

                val outStream = appContext.contentResolver.openOutputStream(destUri)
                    ?: error("Unable to open output")
                DataOutputStream(BufferedOutputStream(outStream)).use { dos ->
                    dos.write(CLOAK2_MAGIC)
                    dos.write(salt)

                    writeEncryptedBlock(dos, key, random, manifest)

                    for (p in items) {
                        val thumbBytes = readEncryptedBytes(File(thumbDir, "${p.id}.enc"))
                        if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                            writeEncryptedBlock(dos, key, random, thumbBytes)
                        } else {
                            dos.write(ByteArray(12))
                            dos.writeInt(0)
                        }

                        val rawBytes = readEncryptedBytes(File(mediaDir, "${p.id}.enc")) ?: ByteArray(0)
                        writeEncryptedBlock(dos, key, random, rawBytes)
                    }
                    dos.flush()
                }
                true
            }.getOrDefault(false)
        }

    suspend fun restoreEncryptedBackup(srcUri: Uri, password: String): Int =
        withContext(Dispatchers.IO) {
            val peekMagic = ByteArray(6)
            val magicLen = appContext.contentResolver.openInputStream(srcUri)?.use {
                it.read(peekMagic)
            } ?: return@withContext -1

            if (magicLen == 6 && peekMagic.contentEquals(CLOAK2_MAGIC)) {
                return@withContext restoreCloak2Backup(srcUri, password)
            }
            restoreLegacyV1Backup(srcUri, password)
        }

    private fun restoreCloak2Backup(srcUri: Uri, password: String): Int {
        val rawStream = appContext.contentResolver.openInputStream(srcUri) ?: return -1
        return DataInputStream(BufferedInputStream(rawStream)).use { dis ->
            val magic = ByteArray(6)
            dis.readFully(magic)
            if (!magic.contentEquals(CLOAK2_MAGIC)) return -1

            val salt = ByteArray(16)
            dis.readFully(salt)
            val key = deriveAesKey(password, salt)

            val manifestPlain = runCatching { readDecryptedBlock(dis, key) }.getOrNull()
                ?: return -2

            val manifest = runCatching { JSONObject(String(manifestPlain, Charsets.UTF_8)) }.getOrNull()
                ?: return -1

            val existingAlbums = getAlbums().associateBy { it.id }.toMutableMap()
            val albumsArr = manifest.optJSONArray("albums") ?: JSONArray()
            for (i in 0 until albumsArr.length()) {
                val a = albumsArr.getJSONObject(i)
                val id = a.getString("id")
                if (!existingAlbums.containsKey(id)) {
                    existingAlbums[id] = VaultAlbum(id, a.getString("name"), a.optLong("createdAt"))
                }
            }
            saveAlbums(existingAlbums.values.toList())

            val existingPhotos = getPhotos().associateBy { it.id }.toMutableMap()
            val itemsArr = manifest.optJSONArray("items") ?: JSONArray()
            var importedCount = 0

            for (i in 0 until itemsArr.length()) {
                val p = itemsArr.getJSONObject(i)
                val id = p.getString("id")

                val thumbPlain = runCatching { readDecryptedBlockOptional(dis, key) }.getOrNull()
                val mediaPlain = runCatching { readDecryptedBlock(dis, key) }.getOrNull() ?: return -2

                if (existingPhotos.containsKey(id)) continue

                val mType = MediaType.fromKey(p.optString("mediaType", "photo"))
                val mime = p.optString("mimeType", if (mType == MediaType.VIDEO) "video/mp4" else "image/jpeg")

                writeEncryptedBytes(File(mediaDir, "$id.enc"), mediaPlain)

                if (thumbPlain != null && thumbPlain.isNotEmpty()) {
                    writeEncryptedBytes(File(thumbDir, "$id.enc"), thumbPlain)
                    decodeSampledBitmap(thumbPlain, THUMB_DIM)?.let { thumbCache.put(id, it) }
                } else if (mType == MediaType.PHOTO) {
                    decodeSampledBitmap(mediaPlain, THUMB_DIM)?.let { bmp ->
                        val ts = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 82, ts)
                        writeEncryptedBytes(File(thumbDir, "$id.enc"), ts.toByteArray())
                        thumbCache.put(id, bmp)
                    }
                }

                existingPhotos[id] = VaultPhoto(
                    id = id,
                    createdAt = p.optLong("createdAt", System.currentTimeMillis()),
                    albumId = p.optStringNullable("albumId"),
                    source = PhotoSource.fromKey(p.optString("source")),
                    favorite = p.optBoolean("favorite", false),
                    note = p.optString("note", ""),
                    byteSize = mediaPlain.size.toLong(),
                    width = p.optInt("width", 0),
                    height = p.optInt("height", 0),
                    mediaType = mType,
                    mimeType = mime,
                    durationMs = (p.optDouble("durationSec", 0.0) * 1000.0).toLong()
                )
                importedCount++
            }
            savePhotosIndex(existingPhotos.values.sortedByDescending { it.createdAt })
            importedCount
        }
    }

    private fun restoreLegacyV1Backup(srcUri: Uri, password: String): Int {
        val rawText = appContext.contentResolver.openInputStream(srcUri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: return -1

        val envelope = runCatching { JSONObject(rawText) }.getOrNull() ?: return -1
        if (envelope.optString("format") != "cloaklens-enc-v1") return -1

        val plaintext = runCatching {
            val salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
            val ciphertext = Base64.decode(envelope.getString("data"), Base64.NO_WRAP)
            val key = deriveAesKey(password, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull() ?: return -2

        val payload = JSONObject(plaintext)
        val existingAlbums = getAlbums().associateBy { it.id }.toMutableMap()
        val albumsArr = payload.optJSONArray("albums") ?: JSONArray()
        for (i in 0 until albumsArr.length()) {
            val a = albumsArr.getJSONObject(i)
            val id = a.getString("id")
            if (!existingAlbums.containsKey(id)) {
                existingAlbums[id] = VaultAlbum(id, a.getString("name"), a.optLong("createdAt"))
            }
        }
        saveAlbums(existingAlbums.values.toList())

        val existingPhotos = getPhotos().associateBy { it.id }.toMutableMap()
        val photosArr = payload.optJSONArray("photos") ?: JSONArray()
        var importedCount = 0
        for (i in 0 until photosArr.length()) {
            val p = photosArr.getJSONObject(i)
            val id = p.getString("id")
            if (existingPhotos.containsKey(id)) continue
            val jpegBytes = Base64.decode(p.getString("jpegBase64"), Base64.NO_WRAP)
            writeEncryptedBytes(File(mediaDir, "$id.enc"), jpegBytes)

            val thumbBmp = decodeSampledBitmap(jpegBytes, THUMB_DIM)
            if (thumbBmp != null) {
                val ts = ByteArrayOutputStream()
                thumbBmp.compress(Bitmap.CompressFormat.JPEG, 82, ts)
                writeEncryptedBytes(File(thumbDir, "$id.enc"), ts.toByteArray())
                thumbCache.put(id, thumbBmp)
            }

            existingPhotos[id] = VaultPhoto(
                id = id,
                createdAt = p.getLong("createdAt"),
                albumId = p.optStringNullable("albumId"),
                source = PhotoSource.fromKey(p.optString("source")),
                favorite = p.optBoolean("favorite", false),
                note = p.optString("note", ""),
                byteSize = jpegBytes.size.toLong(),
                width = p.optInt("width", 0),
                height = p.optInt("height", 0),
                mediaType = MediaType.PHOTO,
                mimeType = "image/jpeg",
                durationMs = 0L
            )
            importedCount++
        }
        savePhotosIndex(existingPhotos.values.sortedByDescending { it.createdAt })
        return importedCount
    }

    private fun writeEncryptedBlock(
        dos: DataOutputStream,
        key: SecretKeySpec,
        random: SecureRandom,
        plaintext: ByteArray
    ) {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
        val ciphertext = cipher.doFinal(plaintext)
        dos.write(iv)
        dos.writeInt(ciphertext.size)
        dos.write(ciphertext)
    }

    private fun readDecryptedBlock(dis: DataInputStream, key: SecretKeySpec): ByteArray {
        val iv = ByteArray(12)
        dis.readFully(iv)
        val len = dis.readInt()
        require(len >= 0) { "Invalid block length" }
        val ciphertext = ByteArray(len)
        dis.readFully(ciphertext)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
        return cipher.doFinal(ciphertext)
    }

    private fun readDecryptedBlockOptional(dis: DataInputStream, key: SecretKeySpec): ByteArray? {
        val iv = ByteArray(12)
        dis.readFully(iv)
        val len = dis.readInt()
        if (len == 0) return null
        require(len > 0) { "Invalid block length" }
        val ciphertext = ByteArray(len)
        dis.readFully(ciphertext)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
        return cipher.doFinal(ciphertext)
    }

    private data class VideoMeta(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val thumbBitmap: Bitmap?
    )

    private fun extractVideoMetadata(configure: (MediaMetadataRetriever) -> Unit): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            configure(retriever)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rawFrame = retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
            val thumb = rawFrame?.let {
                val scaled = scaleDownIfNeeded(it, THUMB_DIM)
                if (scaled !== it) it.recycle()
                scaled
            }
            VideoMeta(dur, w, h, thumb)
        } catch (_: Exception) {
            VideoMeta(0L, 0, 0, null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun deriveAesKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 65_536, 256)
        val secret = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
        spec.clearPassword()
        return SecretKeySpec(secret.encoded, "AES")
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDim && h <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxOf(w, h)
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun JSONObject.optStringNullable(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    companion object {
        private val CLOAK2_MAGIC = "CLOAK2".toByteArray(Charsets.US_ASCII)
        private const val PREFS_NAME = "cloaklens_secure_prefs"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_LENGTH = "pin_length"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_AUTO_LOCK_SECONDS = "auto_lock_seconds"
        private const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
        private const val KEY_PIN_ONBOARDING_DISMISSED = "pin_onboarding_dismissed"
        private const val KEY_ALBUMS_JSON = "albums_json"
        private const val KEY_PHOTOS_JSON = "photos_json"
        private const val MAX_IMAGE_DIM = 2048
        private const val THUMB_DIM = 420
    }
}

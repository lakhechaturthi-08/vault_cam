package com.cloaklens.vault.model

enum class PhotoSource(val key: String) {
    CAMERA("camera"),
    IMPORTED("imported");

    companion object {
        fun fromKey(key: String?): PhotoSource =
            entries.firstOrNull { it.key == key } ?: CAMERA
    }
}

enum class MediaType(val key: String) {
    PHOTO("photo"),
    VIDEO("video");

    companion object {
        fun fromKey(key: String?): MediaType =
            entries.firstOrNull { it.key == key } ?: PHOTO
    }
}

enum class AutoLockOption(val seconds: Int, val label: String) {
    IMMEDIATE(0, "Immediately"),
    SECONDS_30(30, "After 30s"),
    MINUTES_2(120, "After 2 min"),
    NEVER(-1, "Manual only");

    companion object {
        fun fromSeconds(seconds: Int): AutoLockOption =
            entries.firstOrNull { it.seconds == seconds } ?: IMMEDIATE
    }
}

data class VaultAlbum(
    val id: String,
    val name: String,
    val createdAt: Long
)

data class VaultPhoto(
    val id: String,
    val createdAt: Long,
    val albumId: String?,
    val source: PhotoSource,
    val favorite: Boolean,
    val note: String,
    val byteSize: Long,
    val width: Int,
    val height: Int,
    val mediaType: MediaType = MediaType.PHOTO,
    val mimeType: String = "image/jpeg",
    val durationMs: Long = 0L
)

data class VaultSettings(
    val hasPin: Boolean = false,
    val pinLength: Int = 4,
    val biometricEnabled: Boolean = false,
    val autoLockOption: AutoLockOption = AutoLockOption.IMMEDIATE,
    val blockScreenshots: Boolean = true,
    val pinOnboardingDismissed: Boolean = false
)

enum class GalleryFilter {
    ALL,
    PHOTOS,
    VIDEOS,
    FAVORITES,
    CAMERA,
    IMPORTED
}

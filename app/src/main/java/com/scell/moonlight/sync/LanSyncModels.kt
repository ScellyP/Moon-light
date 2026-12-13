package com.scell.moonlight.sync

import com.scell.moonlight.SongLibrary
import java.io.File
import java.security.MessageDigest

object LanSyncRefs {
    const val PHONE_MOONLIGHT_PREFIX = "/storage/emulated/0/Moonlight/"
    const val PHONE_AUDIO_PREFIX = "/storage/emulated/0/Novel/Audio/"
    val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "webm")
    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    val ALLOWED_AUDIO_ROOTS = setOf("Songs", "Audio", "ChapterSources", "Podcasts")

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().buffered().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEqualsHex(a: String, b: String): Boolean {
        val ab = a.lowercase().toByteArray(Charsets.US_ASCII)
        val bb = b.lowercase().toByteArray(Charsets.US_ASCII)
        return ab.size == bb.size && MessageDigest.isEqual(ab, bb)
    }

    fun phonePathToRef(phonePath: String): String? {
        val normalized = phonePath.replace('\\', '/')
        val moonlightIdx = normalized.indexOf("/Moonlight/")
        if (moonlightIdx >= 0) {
            val ref = normalized.substring(moonlightIdx + "/Moonlight/".length)
            return ref.takeIf { SongLibrary.isSafeRef(it) }
        }
        val audioIdx = normalized.indexOf("/Novel/Audio/")
        if (audioIdx >= 0) {
            val ref = "Audio/" + normalized.substring(audioIdx + "/Novel/Audio/".length)
            return ref.takeIf { SongLibrary.isSafeRef(it) }
        }
        return normalized.takeIf { SongLibrary.isSafeRef(it) }
    }

    fun refToPhonePath(ref: String): String? {
        if (!SongLibrary.isSafeRef(ref)) return null
        return if (ref.startsWith("Audio/")) {
            PHONE_AUDIO_PREFIX + ref.removePrefix("Audio/")
        } else {
            PHONE_MOONLIGHT_PREFIX + ref
        }
    }

    fun resolveSafeAudioFile(
        moonlightRoot: File,
        audioRoot: File,
        ref: String,
    ): File? {
        if (!SongLibrary.isSafeRef(ref)) return null
        val top = ref.substringBefore('/')
        if (top !in ALLOWED_AUDIO_ROOTS) return null
        val ext = ref.substringAfterLast('.', "").lowercase()
        if (ext !in AUDIO_EXTENSIONS) return null
        val rest = ref.substringAfter('/')
        val baseDir = if (top == "Audio") audioRoot else File(moonlightRoot, top)
        val target = rest.split('/').fold(baseDir) { acc, part -> File(acc, part) }
        val baseCanon = try { baseDir.canonicalFile } catch (_: Exception) { baseDir.absoluteFile }
        val fileCanon = try { target.canonicalFile } catch (_: Exception) { target.absoluteFile }
        if (!fileCanon.path.startsWith(baseCanon.path + File.separator)) return null
        return fileCanon
    }
}

data class PairedPcPeer(
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val certSha256: String,
    val token: String,
    val lastSyncAtMs: Long = 0L,
)

data class DiscoveredPc(
    val serviceName: String,
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val certPrefix: String,
)

enum class SyncResolutionChoice {
    KEEP_PHONE,
    KEEP_PC,
    MERGE_BOTH,
}

data class SyncConflictItem(
    val kind: String, // "PLAYLIST" | "SONG_EDIT"
    val id: String,
    val title: String,
    val phoneSummary: String,
    val pcSummary: String,
    val phoneTimestampMs: Long,
    val pcTimestampMs: Long,
    val resolution: SyncResolutionChoice = SyncResolutionChoice.MERGE_BOTH,
)

data class SyncDiffSummary(
    val pullToPhoneCount: Int = 0,
    val pullToPhoneBytes: Long = 0L,
    val pushToPcCount: Int = 0,
    val pushToPcBytes: Long = 0L,
    val trashOnPhoneCount: Int = 0,
    val trashOnPcCount: Int = 0,
    val playlistPullCount: Int = 0,
    val playlistPushCount: Int = 0,
    val playlistDeletePhoneCount: Int = 0,
    val playlistDeletePcCount: Int = 0,
    val likesMergedCount: Int = 0,
    val recentsMergedCount: Int = 0,
    val editsMergedCount: Int = 0,
    val podcastsMergedCount: Int = 0,
)

enum class SyncPhase {
    IDLE,
    DISCOVERING,
    PAIRING,
    PREVIEWING,
    PREVIEW_READY,
    SYNCING,
    DONE,
    ERROR,
}

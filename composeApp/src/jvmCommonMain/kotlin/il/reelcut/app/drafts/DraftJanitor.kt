package il.reelcut.app.drafts

/**
 * Automatic storage cleanup: drafts older than 48 hours are deleted unless locked.
 * "Older" is counted from the last edit by default (a draft you are still working on is never deleted);
 * it can be switched to counting from creation.
 */
object DraftJanitor {
    const val TTL_MS = 48L * 60 * 60 * 1000

    enum class CountFrom { LAST_EDIT, CREATION }

    data class DraftInfo(val id: String, val createdAt: Long, val updatedAt: Long, val locked: Boolean, val sizeBytes: Long)

    fun clockStart(d: DraftInfo, mode: CountFrom) = if (mode == CountFrom.CREATION) d.createdAt else maxOf(d.updatedAt, d.createdAt)

    /** Milliseconds until automatic deletion; null for locked drafts. */
    fun remainingMs(d: DraftInfo, now: Long, mode: CountFrom = CountFrom.LAST_EDIT): Long? =
        if (d.locked) null else (clockStart(d, mode) + TTL_MS - now).coerceAtLeast(0)

    fun toDelete(drafts: List<DraftInfo>, now: Long, mode: CountFrom = CountFrom.LAST_EDIT, openId: String? = null): List<DraftInfo> =
        drafts.filter { !it.locked && it.id != openId && now - clockStart(it, mode) >= TTL_MS }

    /** "נמחקת בעוד 31 שע'" style label. */
    fun label(remaining: Long?): String = when {
        remaining == null -> "נעולה • לא תימחק"
        remaining <= 0 -> "תימחק עכשיו"
        remaining < 60 * 60 * 1000 -> "נמחקת בעוד ${remaining / 60_000 + 1} דק'"
        else -> "נמחקת בעוד ${remaining / 3_600_000} שע'"
    }

    fun formatBytes(b: Long): String = when {
        b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", b / (1024.0 * 1024 * 1024))
        b >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", b / (1024.0 * 1024))
        else -> "${b / 1024} KB"
    }
}

/** The draft currently open in the editor (never auto-deleted while open). */
object OpenProject { @Volatile var id: String? = null }

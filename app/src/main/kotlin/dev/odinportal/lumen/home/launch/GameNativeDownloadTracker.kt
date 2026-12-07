package dev.odinportal.lumen.home.launch

/**
 * Tells a finished GameNative download from its notification. GameNative (`NotificationHelper.trackDownload`) updates one
 * notification per store with "Downloading <game> · N%" on each whole percent and, when the download reaches 100 %,
 * replaces the text with its idle "Connected" at once, so 100 % itself is never shown. A notification last seen at
 * [DONE_FROM_PERCENT] % or more that then says anything else, or goes away, is a finished download of that game. A pause
 * or a cancel earlier in the download leaves a lower percent behind and counts as nothing.
 */
class GameNativeDownloadTracker {
    /** One GameNative notification now: its key and text. */
    data class Shown(val key: String, val text: String?)

    private val downloading = HashMap<String, Pair<String, Int>>()

    /** All of GameNative's notifications now; returns the games whose download just finished. */
    @Synchronized
    fun update(now: List<Shown>): List<String> {
        val finished = ArrayList<String>()
        val seen = HashSet<String>()
        for (shown in now) {
            seen += shown.key
            val progress = shown.text?.let(::progress)
            val before = downloading[shown.key]
            if (progress != null) {
                // the next game's download in the same notification: the last one went on to its end only at 99 %+
                if (before != null && before.first != progress.first && before.second >= DONE_FROM_PERCENT) finished += before.first
                downloading[shown.key] = progress
            } else if (before != null) {
                downloading.remove(shown.key)
                if (before.second >= DONE_FROM_PERCENT) finished += before.first
            }
        }
        val gone = downloading.keys - seen
        for (key in gone) {
            val before = downloading.remove(key) ?: continue
            if (before.second >= DONE_FROM_PERCENT) finished += before.first
        }
        return finished.distinct()
    }

    /** Notification access went away: what was seen can't be followed any more. */
    @Synchronized
    fun reset() = downloading.clear()

    companion object {
        const val DONE_FROM_PERCENT = 99
        private val DOWNLOADING = Regex("^Downloading (.+) · (\\d{1,3})%$")

        /** "Downloading <game> · N%" as the game and N. */
        fun progress(text: String): Pair<String, Int>? {
            val match = DOWNLOADING.find(text.trim()) ?: return null
            return match.groupValues[1] to match.groupValues[2].toInt().coerceIn(0, 100)
        }
    }
}

package dev.odinportal.lumen.core.metadata

/**
 * Lumen shows English media (user, 2026-12-07: some trailers and card art were Chinese or Japanese). A trailer whose
 * name is in another script (Chinese, Japanese, Korean, Cyrillic, Thai, Arabic) or says it is in another language
 * ("Japanese Trailer", "PV [JP]") is left out; SteamGridDB marks each image with its language.
 */
object EnglishMedia {
    private val OTHER_SCRIPT = Regex(
        "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}\\p{IsCyrillic}\\p{IsThai}\\p{IsArabic}]",
    )
    private val OTHER_LANGUAGE = Regex(
        """\b(japanese|chinese|korean|russian|thai|jp|jpn|cn|chs|cht|kr|kor|zh|ru|tw)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The trailer or video title looks like it isn't in English. */
    fun looksForeign(title: String): Boolean = OTHER_SCRIPT.containsMatchIn(title) || OTHER_LANGUAGE.containsMatchIn(title)

    /** The trailers in English; none when every one is in another language (Lumen then looks for an English one). */
    fun trailers(trailers: List<Trailer>): List<Trailer> = trailers.filterNot { looksForeign(it.title) }

    /** SteamGridDB's language for the image: English, or none given (most logos and heroes carry no words). */
    fun isEnglishImage(language: String?): Boolean = language.isNullOrBlank() || language.equals("en", ignoreCase = true)
}

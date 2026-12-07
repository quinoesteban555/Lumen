package dev.odinportal.lumen.home.shell

import dev.odinportal.lumen.core.library.EsDeImportResult

/** What Settings > Import from ES-DE says when it's done. */
internal data class ImportNotice(val title: String, val body: String, val error: Boolean)

internal fun esDeImportNotice(result: EsDeImportResult): ImportNotice = when {
    result.gamelists == 0 -> ImportNotice("ES-DE", "No game lists found", error = true)
    result.matched == 0 -> ImportNotice("ES-DE", "No matching games", error = true)
    result.favourites == 0 && result.hidden == 0 -> ImportNotice("ES-DE", "Nothing new to import", error = false)
    else -> ImportNotice(
        "ES-DE",
        "Imported ${count(result.favourites, "favourite", "favourites")}, ${result.hidden} hidden",
        error = false,
    )
}

private fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

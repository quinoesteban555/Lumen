package dev.odinportal.lumen.core.pchost

import dev.odinportal.lumen.core.library.DiscoveredGame

/** A game Lumen already has from a host, installed or not ([addedAt]: when it first came in). */
data class KnownHostGame(val id: String, val title: String, val addedAt: Long?)

/**
 * A host app keeps its place in Lumen when the host gives it a new id (user, 2026-12-07: Vibepollo's Playnite sync gave
 * Detroit and BotW new uuids, so they came in as new games without their play time and art). An incoming game whose name
 * (case and punctuation aside) matches a game Lumen already has from the host, one that came in earlier and isn't among
 * the incoming games itself, takes that game's id. Two incoming games with the same name keep their own ids.
 */
object HostIdContinuity {
    /** Incoming id to the id Lumen keeps for it; only the games that change. */
    fun remap(incoming: List<DiscoveredGame>, known: List<KnownHostGame>): Map<String, String> {
        val incomingIds = incoming.map { it.id }.toSet()
        val sameNameIncoming = incoming.groupBy { key(it.title) }.filterValues { it.size > 1 }.keys
        val knownByName = known.groupBy { key(it.title) }
        val knownById = known.associateBy { it.id }
        val used = mutableSetOf<String>()
        val out = mutableMapOf<String, String>()
        for (game in incoming) {
            val name = key(game.title)
            if (name.isEmpty() || name in sameNameIncoming) continue
            val earlier = knownByName[name].orEmpty()
                .filter { it.id != game.id && it.id !in incomingIds && it.id !in used }
                .minByOrNull { it.addedAt ?: Long.MAX_VALUE } ?: continue
            val current = knownById[game.id]
            if (current != null && (earlier.addedAt ?: Long.MAX_VALUE) >= (current.addedAt ?: Long.MAX_VALUE)) continue
            out[game.id] = earlier.id
            used += earlier.id
        }
        return out
    }

    private fun key(title: String): String = title.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), "")
}

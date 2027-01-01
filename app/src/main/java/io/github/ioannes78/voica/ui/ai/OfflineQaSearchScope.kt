package io.github.ioannes78.voica.ui.ai

import io.github.ioannes78.voica.ai.OfflineQaSampleRange
import io.github.ioannes78.voica.ai.OfflineQaSnapshot

internal data class QaSpeakerChoice(val id: String, val label: String)

internal data class QaSearchScope(
    val speakerId: String? = null,
    val sampleRange: OfflineQaSampleRange? = null,
)

internal fun qaSpeakerChoices(snapshot: OfflineQaSnapshot): List<QaSpeakerChoice> =
    snapshot.evidence.filter { it.speakerId != null }
        .groupBy { checkNotNull(it.speakerId) }
        .map { (id, items) -> QaSpeakerChoice(id, items.firstNotNullOfOrNull { it.speakerDisplayName } ?: id) }
        .sortedWith(compareBy<QaSpeakerChoice> { it.label }.thenBy { it.id })

/** Seconds input, exact canonical samples; blank end means actual end, not rounded duration. */
internal fun qaParseRange(start: String, end: String, total: Long): OfflineQaSampleRange? {
    if (start.isBlank() && end.isBlank()) return null
    fun sample(text: String): Long {
        val seconds = text.trim().toLongOrNull() ?: throw IllegalArgumentException("invalid time")
        require(seconds >= 0 && seconds <= Long.MAX_VALUE / 16000L)
        return seconds * 16000L
    }
    val from = if (start.isBlank()) 0L else sample(start)
    val to = if (end.isBlank()) total else sample(end)
    require(to <= total)
    return OfflineQaSampleRange(from, to)
}

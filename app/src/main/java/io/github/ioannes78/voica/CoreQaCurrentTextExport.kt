package io.github.ioannes78.voica

import io.github.ioannes78.voica.database.RecordingContentVersionKind
import io.github.ioannes78.voica.database.RecordingCurrentContentSnapshot
import io.github.ioannes78.voica.database.editableSummaryDocument

/** Only explicit current completed content, never a native/model operation.
 * Corrupt selected revisions must not silently export their original. */
internal fun currentCoreQaTextDocument(
    snapshot: RecordingCurrentContentSnapshot, kind: RecordingContentVersionKind, recordingName: String,
): TextContentDocument? {
    val (suffix, text) = when (kind) {
        RecordingContentVersionKind.TRANSCRIPTION -> {
            if (snapshot.transcription == null) return null
            "转写" to snapshot.paragraphs.joinToString("\n\n") { it.text }
        }
        RecordingContentVersionKind.SUMMARY -> {
            val ref = snapshot.summary ?: return null
            val document = snapshot.editableSummaryDocument()
            val content = if (document != null) buildString {
                appendLine(document.title)
                appendLine(document.overview)
                document.sections.forEach { section ->
                    appendLine()
                    appendLine(section.label)
                    section.items.forEach { appendLine("• " + it.text) }
                }
            } else {
                if (ref.revisionId != null) return null
                snapshot.summaryDisplayText.orEmpty()
            }
            val lineage = if (snapshot.summarySourceTranscriptionId != snapshot.transcription?.transcriptionId)
                "说明：本总结来自其他转写版本。\n\n" else ""
            if (content.isBlank()) return null
            "总结" to (lineage + content)
        }
    }
    if (text.isBlank()) return null
    return TextContentDocument(recordingName.take(100) + "-" + suffix, text, text)
}

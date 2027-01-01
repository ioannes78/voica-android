package io.github.ioannes78.voica.ai

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Host-only evaluation; artificial anchors must never be used for audio playback. */
class OfflineQaExternalCorpusTest {
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content
    private data class Chunk(val start: Int, val end: Int, val text: String)
    private fun chunks(context: String): List<Chunk> {
        // Fixed boundaries independent of answer positions. Overlap helps boundary spans.
        val count = context.codePointCount(0, context.length)
        return (0 until count step 120).map { start ->
            val end = minOf(start + 160, count)
            Chunk(start, end, context.substring(context.offsetByCodePoints(0, start),
                context.offsetByCodePoints(0, end)))
        }.filter { it.text.isNotBlank() }
    }
    private fun evaluate(row: JsonObject): Triple<Boolean, Boolean, Boolean> {
        require(row.getValue("schemaVersion").jsonPrimitive.int == 1)
        val context = row.str("context")
        val count = context.codePointCount(0, context.length)
        val answers = row.getValue("answers").jsonArray.map { it.jsonObject }.map {
            val start = it.getValue("start").jsonPrimitive.int
            val end = it.getValue("endExclusive").jsonPrimitive.int
            require(start >= 0 && end > start && end <= count)
            require(context.substring(context.offsetByCodePoints(0,start),
                context.offsetByCodePoints(0,end)) == it.str("text"))
            start to end
        }
        require(answers.isNotEmpty())
        val chunks = chunks(context)
        fun ref(i: Int) = "S" + (i+1).toString().padStart(5,'0')
        val gold = chunks.mapIndexedNotNull { i,c ->
            if (answers.any { (a,b) -> c.start <= a && c.end >= b }) ref(i) else null
        }.toSet()
        val id = row.str("questionId")
        val s = OfflineQaSnapshot.from(StructuredTranscriptInput(
            recordingId = "external-$id", transcriptionId = "tx-$id",
            inputContentDigest = sha(context.toByteArray(Charsets.UTF_8)), transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "synthetic-$id", canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = chunks.size * 16000L, languageConfig = "zh", alignmentId = null,
            units = chunks.mapIndexed { i,c -> StructuredTranscriptUnit(
                EvidenceSourceRef(ref(i), TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT,
                    "chunk-$i", null,null,null,false,false,i*16000L,(i+1)*16000L), c.text,"zh") }
        ))
        val result = OfflineQaRetrieval().retrieve(OfflineQaRequest(s.source,row.str("question")),s)
        result.candidates.forEach { assertEquals(s.resolve(it.anchor.ref),it) }
        val ready = OfflineQaContextPacker().pack(s,result) as? OfflineQaPackingResult.Ready
        if (ready != null) {
            assertTrue(ready.estimatedInputTokens <= OfflineQaPromptContract.MAX_ESTIMATED_INPUT)
            assertEquals(result.candidates.take(ready.context.candidates.size),ready.context.candidates)
        }
        return Triple(gold.isNotEmpty(),result.allowedRefs.any { it in gold },
            ready?.context?.allowedRefs.orEmpty().any { it in gold })
    }
    @Test fun unicodeAndCrossBoundarySyntheticFixture() {
        val prefix = "甲".repeat(119) + "😀"
        val context = prefix + "冷却压力为六百千帕。" + "乙".repeat(200)
        val row = buildJsonObject {
            put("schemaVersion",1); put("questionId","synthetic-1")
            put("context",context); put("question","冷却压力")
            putJsonArray("answers") { add(buildJsonObject {
                put("start",120); put("endExclusive",129); put("text","冷却压力为六百千帕")
            }) }
        }
        assertEquals(Triple(true,true,true),evaluate(row))
    }
    private fun loadRows(dir: File, split: String, syntheticOnly: Boolean = false): List<JsonObject> {
        require(split in setOf("development","holdout"))
        val manifest = Json.parseToJsonElement(File(dir,"manifest.json").readText()).jsonObject
        require(manifest.getValue("schemaVersion").jsonPrimitive.int == 1)
        val synthetic = manifest.getValue("synthetic").jsonPrimitive.boolean
        if (syntheticOnly) require(synthetic)
        if (synthetic) {
            require(manifest.getValue("sourceCommit") == JsonNull)
            require(manifest.getValue("licenseReview") == JsonNull)
        } else {
            val review = manifest.getValue("licenseReview").jsonObject
            require(review.getValue("approved").jsonPrimitive.boolean)
            require(review.str("sha256") == manifest.str("inputSha256"))
        }
        val file = File(dir,"$split.jsonl")
        val bytes = file.readBytes()
        require(sha(bytes) == manifest.getValue("outputSha256").jsonObject.str(file.name))
        val rows = bytes.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }
            .map { Json.parseToJsonElement(it).jsonObject }.toList()
        require(rows.size == manifest.getValue("perSplit").jsonPrimitive.int)
        require(rows.isNotEmpty())
        require(rows.map { it.str("questionId") }.distinct().size == rows.size)
        for (row in rows) {
            require(row.str("split") == split)
            require(row.getValue("synthetic").jsonPrimitive.boolean == synthetic)
            require(row.getValue("sourceCommit") == manifest.getValue("sourceCommit"))
        }
        return rows
    }

    @Test fun importedManifestOptIn() {
        val root = System.getenv("WENZHI_QA_CORPUS_DIR") ?: return
        val split = System.getenv("WENZHI_QA_CORPUS_SPLIT") ?: "development"
        val rows = loadRows(File(root), split)
        var coverable = 0; var retrieved = 0; var packed = 0
        for (row in rows) {
            val (c,r,p) = evaluate(row)
            if(c) coverable++
            if(r) retrieved++
            if(p) packed++
        }
        println("QA_EXTERNAL split=$split synthetic=${rows.first().getValue("synthetic").jsonPrimitive.boolean} total=${rows.size} coverable=$coverable retrieved=$retrieved packed=$packed")
    }

    @Test fun pythonGeneratedSyntheticSmoke() {
        val root = System.getenv("WENZHI_QA_SYNTHETIC_E2E_DIR")
        if (System.getenv("WENZHI_QA_REQUIRE_SYNTHETIC_E2E") == "1") {
            assertNotNull("CI must supply the generated synthetic directory", root)
        }
        if (root == null) return
        val dir = File(root)
        val development = loadRows(dir, "development", syntheticOnly = true)
        val holdout = loadRows(dir, "holdout", syntheticOnly = true)
        for (key in listOf("questionId", "articleId", "groupId", "contextHash")) {
            assertTrue("cross-split overlap: $key", development.map { it.str(key) }.toSet()
                .intersect(holdout.map { it.str(key) }.toSet()).isEmpty())
        }
        val starts = (development + holdout).map {
            it.getValue("answers").jsonArray.first().jsonObject.getValue("start").jsonPrimitive.int
        }.toSet()
        assertEquals(setOf(1, 119, 156, 241), starts)
        for ((split, rows) in listOf("development" to development, "holdout" to holdout)) {
            assertEquals(8, rows.size)
            rows.forEach { row ->
                assertEquals(row.str("questionId"), Triple(true, true, true), evaluate(row))
            }
            println("QA_EXTERNAL smoke=true split=$split synthetic=true total=${rows.size} coverable=${rows.size} retrieved=${rows.size} packed=${rows.size}")
        }

        // Reuse actual generated files; tampering must fail before evaluation.
        val tampered = java.nio.file.Files.createTempDirectory("qa-external-tamper").toFile()
        try {
            File(dir, "manifest.json").copyTo(File(tampered, "manifest.json"))
            File(dir, "development.jsonl").copyTo(File(tampered, "development.jsonl"))
            File(tampered, "development.jsonl").appendText(" ")
            try {
                loadRows(tampered, "development", syntheticOnly = true)
                fail("tampered JSONL was accepted")
            } catch (_: IllegalArgumentException) {
                // Expected: exact byte hash mismatch.
            }
        } finally {
            tampered.deleteRecursively()
        }
    }
}

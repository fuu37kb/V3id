package com.layarid.gametranslator.translator

import android.content.Context
import android.graphics.Rect
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class MergedTextRegion(
    val bounds: Rect,
    val sourceText: String
)

data class TranslatedOverlayBlock(
    val bounds: Rect,
    val originalText: String,
    val translatedText: String
)

class SmartGameTranslator(private val context: Context) {

    private data class GlossaryRule(
        val regex: Regex,
        val replacementId: String
    )

    private val protectedRegexList = mutableListOf<Regex>()
    private val glossaryRules = mutableListOf<GlossaryRule>()

    private val mlKitTranslator: Translator by lazy {
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.INDONESIAN)
            .build()
        Translation.getClient(options)
    }

    init {
        loadGameGlossary()
    }

    private fun loadGameGlossary() {
        val rawJson = context.assets.open("game_glossary.json")
            .bufferedReader()
            .use { it.readText() }

        val root = JSONObject(rawJson)
        val protectedArray = root.optJSONArray("protectedTerms")
        if (protectedArray != null) {
            for (i in 0 until protectedArray.length()) {
                val term = protectedArray.getString(i)
                // Case-sensitive agar nama NPC seperti Snake/Dig/Charm terlindungi tanpa merusak kata kerja kecil
                protectedRegexList += Regex("\\b${Regex.escape(term)}\\b")
            }
        }

        val entries = root.optJSONArray("entries")
        val tempEntries = mutableListOf<Pair<String, String>>()
        if (entries != null) {
            for (i in 0 until entries.length()) {
                val item = entries.getJSONObject(i)
                tempEntries += item.getString("en") to item.getString("id")
            }
        }

        // Urutkan frasa terpanjang lebih dulu agar idiom multi-kata menang atas kata tunggal
        tempEntries.sortByDescending { it.first.length }
        for ((en, id) in tempEntries) {
            glossaryRules += GlossaryRule(
                regex = Regex("\\b${Regex.escape(en)}\\b", RegexOption.IGNORE_CASE),
                replacementId = id
            )
        }
    }

    suspend fun isIndonesianModelDownloaded(): Boolean = suspendCancellableCoroutine { cont ->
        val model = TranslateRemoteModel.Builder(TranslateLanguage.INDONESIAN).build()
        RemoteModelManager.getInstance().isModelDownloaded(model)
            .addOnSuccessListener { downloaded ->
                if (cont.isActive) cont.resume(downloaded)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(false)
            }
    }

    /**
     * Mengizinkan unduhan melalui Wi-Fi maupun data seluler agar tidak macet.
     */
    suspend fun ensureOfflineModelReady(): Boolean = suspendCancellableCoroutine { cont ->
        val conditions = DownloadConditions.Builder().build()
        mlKitTranslator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener {
                if (cont.isActive) cont.resume(true)
            }
            .addOnFailureListener { err ->
                if (cont.isActive) cont.resumeWithException(err)
            }
    }

    /**
     * Tahap 1: Gabungkan blok teks OCR yang berdekatan dalam kotak dialog yang sama.
     */
    fun mergeOcrBlocks(visionText: Text): List<MergedTextRegion> {
        val rawBlocks = visionText.textBlocks
            .filter { it.boundingBox != null && it.text.isNotBlank() }
            .sortedBy { it.boundingBox!!.top }

        val merged = mutableListOf<MergedTextRegion>()
        for (block in rawBlocks) {
            val box = block.boundingBox ?: continue
            val cleanLine = block.text.replace("\n", " ").replace(Regex("\\s+"), " ").trim()
            if (cleanLine.length < 2) continue

            val existingIndex = merged.indexOfFirst { prev ->
                val verticalGap = box.top - prev.bounds.bottom
                val horizontalOverlap =
                    minOf(box.right, prev.bounds.right) - maxOf(box.left, prev.bounds.left)
                verticalGap in -14..32 && horizontalOverlap > 0
            }

            if (existingIndex >= 0) {
                val prev = merged[existingIndex]
                val unionRect = Rect(prev.bounds).apply { union(box) }
                merged[existingIndex] = MergedTextRegion(
                    bounds = unionRect,
                    sourceText = "${prev.sourceText} $cleanLine"
                )
            } else {
                merged += MergedTextRegion(bounds = Rect(box), sourceText = cleanLine)
            }
        }
        return merged
    }

    /**
     * Tahap 2-4: Lindungi stat/NPC -> Terapkan kamus Graveyard Keeper -> Terjemahkan offline -> Poles Bahasa Indonesia
     */
    suspend fun translateRegion(region: MergedTextRegion): TranslatedOverlayBlock {
        val shields = mutableListOf<Pair<String, String>>()
        var working = region.sourceText

        // Lindungi input tombol [L1], [A], dan angka stat seperti +25%, 240%
        val bracketAndStatRegex =
            Regex("(\\[[A-Za-z0-9+\\-\\s]+\\]|[+\\-]?\\d+(?:\\.\\d+)?%?)")
        working = bracketAndStatRegex.replace(working) { match ->
            val token = "ZGK${shields.size}Z"
            shields += token to match.value
            token
        }

        // Lindungi nama NPC Graveyard Keeper (Inquisitor, Snake, Gerry, Dig, dll) & stat inti
        for (regex in protectedRegexList) {
            working = regex.replace(working) { match ->
                val token = "ZGK${shields.size}Z"
                shields += token to match.value
                token
            }
        }

        // Ganti istilah Graveyard Keeper & idiom game sebelum masuk NMT
        for (rule in glossaryRules) {
            if (rule.regex.containsMatchIn(working)) {
                working = rule.regex.replace(working) {
                    val token = "ZGK${shields.size}Z"
                    shields += token to rule.replacementId
                    token
                }
            }
        }

        val rawTranslated = translateRawOffline(working)

        // Pulihkan semua token yang dilindungi
        var polished = rawTranslated
        for ((token, originalValue) in shields) {
            polished = polished.replace(token, originalValue, ignoreCase = true)
        }

        // Poles kata ganti dialog game agar lebih natural
        polished = polished
            .replace(Regex("\\bAnda\\b"), "kamu")
            .replace(Regex("\\s+"), " ")
            .trim()

        return TranslatedOverlayBlock(
            bounds = region.bounds,
            originalText = region.sourceText,
            translatedText = polished
        )
    }

    private suspend fun translateRawOffline(text: String): String =
        suspendCancellableCoroutine { cont ->
            mlKitTranslator.translate(text)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener {
                    // Jika model NMT belum terunduh, kamus Graveyard Keeper tetap muncul
                    if (cont.isActive) cont.resume(text)
                }
        }

    fun close() {
        mlKitTranslator.close()
    }
}

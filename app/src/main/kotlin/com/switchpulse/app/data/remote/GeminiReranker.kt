package com.switchpulse.app.data.remote

import com.switchpulse.app.data.model.AiProvider
import com.switchpulse.app.data.model.AiTaskTarget
import com.switchpulse.app.data.model.Deal
import com.switchpulse.app.data.model.GamerSoulProfile
import com.switchpulse.app.data.model.GeminiModelInfo
import com.switchpulse.app.data.model.LikedGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object GeminiModels {
    const val HYDROGEN = "gemini-4-hydrogen"
    const val ARGON = "gemini-4-argon"
    const val FLASH_LITE = "gemini-3.5-flash-lite"

    const val OPENROUTER_FREE = "openrouter/free"
    const val OPENROUTER_DEEPSEEK_CHAT = "deepseek/deepseek-chat"
    const val OPENROUTER_GPT4O_MINI = "openai/gpt-4o-mini"

    const val DEEPSEEK_FLASH = "deepseek-flash"
    const val DEEPSEEK_V4_PRO = "deepseek-v4-pro"
    const val DEEPSEEK_CHAT = "deepseek-chat"
    const val DEEPSEEK_REASONER = "deepseek-reasoner"

    val OPTIONS: List<Pair<String, String>> = listOf(
        HYDROGEN to "Gemini 4 Hydrogen (potente)",
        ARGON to "Gemini 4 Argon (ragionamento)",
        FLASH_LITE to "Gemini 3.5 Flash-Lite (veloce / free tier)"
    )

    val DEFAULT_INFOS: List<GeminiModelInfo> = listOf(
        GeminiModelInfo(
            id = FLASH_LITE,
            displayName = "Gemini 3.5 Flash-Lite",
            description = "Leggero e rapido, ideale per analisi brevi e free tier",
            provider = AiProvider.GEMINI
        ),
        GeminiModelInfo(
            id = HYDROGEN,
            displayName = "Gemini 4 Hydrogen",
            description = "Bilanciato ad alta qualità per profili e consigli profondi",
            provider = AiProvider.GEMINI
        ),
        GeminiModelInfo(
            id = ARGON,
            displayName = "Gemini 4 Argon",
            description = "Ragionamento esteso",
            provider = AiProvider.GEMINI
        )
    )

    val OPENROUTER_DEFAULTS: List<GeminiModelInfo> = listOf(
        GeminiModelInfo(
            id = OPENROUTER_FREE,
            displayName = "OpenRouter Free Router",
            description = "Seleziona automaticamente un modello gratuito disponibile su OpenRouter",
            provider = AiProvider.OPENROUTER,
            isFree = true
        ),
        GeminiModelInfo(
            id = OPENROUTER_DEEPSEEK_CHAT,
            displayName = "DeepSeek V3 (via OpenRouter)",
            description = "Ottimo rapporto qualità/prezzo su OpenRouter",
            provider = AiProvider.OPENROUTER,
            isFree = false
        ),
        GeminiModelInfo(
            id = OPENROUTER_GPT4O_MINI,
            displayName = "GPT-4o mini (via OpenRouter)",
            description = "Veloce e compatto su OpenRouter",
            provider = AiProvider.OPENROUTER,
            isFree = false
        )
    )

    val DEEPSEEK_DEFAULTS: List<GeminiModelInfo> = listOf(
        GeminiModelInfo(
            id = DEEPSEEK_FLASH,
            displayName = "DeepSeek Flash (V4.1)",
            description = "Veloce ed economico, ideale per classifica (thinking off) e uso quotidiano",
            provider = AiProvider.DEEPSEEK
        ),
        GeminiModelInfo(
            id = DEEPSEEK_V4_PRO,
            displayName = "DeepSeek V4 Pro",
            description = "Ragionamento profondo, ideale per Anima e Consigli",
            provider = AiProvider.DEEPSEEK
        )
    )

    fun defaultModelFor(provider: AiProvider, forSoul: Boolean = false): String = when (provider) {
        AiProvider.GEMINI -> if (forSoul) HYDROGEN else FLASH_LITE
        AiProvider.OPENROUTER -> OPENROUTER_FREE
        AiProvider.DEEPSEEK -> if (forSoul) DEEPSEEK_V4_PRO else DEEPSEEK_FLASH
    }

    fun defaultModelsFor(provider: AiProvider): List<GeminiModelInfo> = when (provider) {
        AiProvider.GEMINI -> DEFAULT_INFOS
        AiProvider.OPENROUTER -> OPENROUTER_DEFAULTS
        AiProvider.DEEPSEEK -> DEEPSEEK_DEFAULTS
    }

    fun defaultTargetFor(provider: AiProvider, forSoul: Boolean = false): AiTaskTarget =
        AiTaskTarget(provider = provider, modelId = defaultModelFor(provider, forSoul = forSoul))

    fun resolveModelsList(
        dynamicModels: List<GeminiModelInfo>,
        selectedIds: List<String> = emptyList(),
        provider: AiProvider = AiProvider.GEMINI
    ): List<GeminiModelInfo> {
        val byId = LinkedHashMap<String, GeminiModelInfo>()
        dynamicModels.forEach { info ->
            val id = info.id.trim()
            if (id.isNotBlank()) byId[id] = info.copy(id = id, provider = provider)
        }
        defaultModelsFor(provider).forEach { info ->
            byId.putIfAbsent(info.id, info)
        }
        selectedIds.forEach { rawId ->
            val id = rawId.trim()
            if (id.isNotBlank() && !byId.containsKey(id)) {
                byId[id] = GeminiModelInfo(id = id, displayName = id, provider = provider)
            }
        }
        return byId.values.toList()
    }

    private val MAJOR_VERSION_REGEX = Regex("^gemini-(\\d+)(?:\\.(\\d+))?\\b", RegexOption.IGNORE_CASE)

    fun thinkingConfigFor(modelId: String): GeminiThinkingConfig? {
        val match = MAJOR_VERSION_REGEX.find(modelId.trim()) ?: return null
        val major = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
        return if (major >= 3) {
            GeminiThinkingConfig(thinkingLevel = "low")
        } else {
            null
        }
    }
}

data class SemanticRerankEntry(
    val score: Double,
    val reason: String?,
    val detailedReason: String? = null
)

data class GeminiRerankOutcome(
    val scores: Map<String, SemanticRerankEntry>,
    val statusSummary: String,
    val isError: Boolean = false
)

/**
 * Semantic reranker supporting Google Gemini, OpenRouter and DeepSeek (BYOK).
 * Evaluates both positive (4-5★) and negative (1-2★) tastes in a single compact batch,
 * and surfaces explicit diagnostic feedback so the user can see when & how AI acted.
 */
class GeminiReranker(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val endpointBaseUrl: String? = null,
    private val openAiEndpointOverride: String? = null,
    networkReady: (() -> Boolean)? = null
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val aiClient = AiCompletionClient(
        httpClient = httpClient,
        geminiEndpointOverride = endpointBaseUrl,
        openRouterEndpointOverride = openAiEndpointOverride,
        deepSeekEndpointOverride = openAiEndpointOverride,
        networkReady = networkReady
    )

    fun computeProfileSignature(
        modelId: String,
        likedGames: List<LikedGame>,
        userTastePrompt: String = "",
        provider: AiProvider = AiProvider.GEMINI,
        gamerSoulProfile: GamerSoulProfile? = null
    ): String = Companion.computeProfileSignature(
        modelId = modelId,
        likedGames = likedGames,
        userTastePrompt = userTastePrompt,
        provider = provider,
        gamerSoulProfile = gamerSoulProfile
    )

    fun computeSignature(
        modelId: String,
        likedGames: List<LikedGame>,
        candidates: List<Deal>,
        userTastePrompt: String = "",
        provider: AiProvider = AiProvider.GEMINI,
        gamerSoulProfile: GamerSoulProfile? = null
    ): String {
        val profileSig = computeProfileSignature(
            modelId = modelId,
            likedGames = likedGames,
            userTastePrompt = userTastePrompt,
            provider = provider,
            gamerSoulProfile = gamerSoulProfile
        )
        val candSig = candidates
            .take(MAX_CANDIDATES)
            .joinToString(",") { it.id }
        val raw = "$profileSig#$candSig"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    suspend fun rerank(
        apiKey: String,
        likedGames: List<LikedGame>,
        candidates: List<Deal>,
        modelId: String = GeminiModels.FLASH_LITE,
        userTastePrompt: String = "",
        provider: AiProvider = AiProvider.GEMINI,
        gamerSoulProfile: GamerSoulProfile? = null
    ): GeminiRerankOutcome = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val effectiveModel = modelId.trim().ifBlank { GeminiModels.defaultModelFor(provider) }
        val rated = likedGames.filter { it.isPositiveRating || it.isNegativeRating }
        val cleanTastePrompt = userTastePrompt.trim()

        if (cleanKey.isBlank()) {
            return@withContext GeminiRerankOutcome(
                scores = emptyMap(),
                statusSummary = "Nessuna API key configurata per ${provider.displayName} · attivo solo motore locale",
                isError = false
            )
        }
        if (gamerSoulProfile == null && rated.isEmpty() && cleanTastePrompt.isBlank()) {
            return@withContext GeminiRerankOutcome(
                scores = emptyMap(),
                statusSummary = "Chiave salvata (${provider.shortLabel} · $effectiveModel) · genera la tua Anima o vota un gioco",
                isError = false
            )
        }
        if (candidates.isEmpty()) {
            return@withContext GeminiRerankOutcome(
                scores = emptyMap(),
                statusSummary = "Nessun candidato da valutare",
                isError = false
            )
        }

        val topCandidates = candidates.take(MAX_CANDIDATES)
        val timeStr = SimpleDateFormat("HH:mm", Locale.ITALY).format(Date())
        val combinedScores = LinkedHashMap<String, SemanticRerankEntry>()
        var lastError: String? = null
        var lastErrorCode: Int? = null

        val batches = topCandidates.chunked(BATCH_SIZE)
        for (batch in batches) {
            val prompt = buildPrompt(
                likedGames = likedGames,
                candidates = batch,
                userTastePrompt = cleanTastePrompt,
                gamerSoulProfile = gamerSoulProfile
            )
            when (
                val result = aiClient.generate(
                    provider = provider,
                    apiKey = cleanKey,
                    modelId = effectiveModel,
                    prompt = prompt,
                    temperature = 0.25,
                    maxOutputTokens = 6144,
                    expectJsonObject = false,
                    enableGeminiGoogleSearch = false,
                    allowThinking = provider != AiProvider.DEEPSEEK
                )
            ) {
                is AiCallResult.Failure -> {
                    lastError = result.message
                    lastErrorCode = result.httpCode
                    if (result.httpCode == 401 || result.httpCode == 403 || result.httpCode == 429) {
                        break
                    }
                }
                is AiCallResult.Success -> {
                    val parsed = parseModelScores(result.text)
                    if (parsed.isEmpty()) {
                        lastError = "JSON non leggibile"
                    } else {
                        combinedScores.putAll(parsed)
                    }
                }
            }
        }

        // Single lightweight recovery pass if the model omitted any visible Top-30 item(s).
        // Runs also after unreadable/truncated output, but never on hard quota/auth failures:
        // retrying those instantly only burns more provider quota.
        val missingPrimary = topCandidates.take(30).filter { it.id !in combinedScores }
        val hardFailure = lastErrorCode == 401 || lastErrorCode == 403 || lastErrorCode == 429
        if (!hardFailure && combinedScores.isNotEmpty() && missingPrimary.isNotEmpty()) {
            val recoveryPrompt = buildPrompt(
                likedGames = likedGames,
                candidates = missingPrimary.take(BATCH_SIZE),
                userTastePrompt = cleanTastePrompt,
                gamerSoulProfile = gamerSoulProfile
            )
            when (
                val recovery = aiClient.generate(
                    provider = provider,
                    apiKey = cleanKey,
                    modelId = effectiveModel,
                    prompt = recoveryPrompt,
                    temperature = 0.2,
                    maxOutputTokens = 4096,
                    expectJsonObject = false,
                    enableGeminiGoogleSearch = false,
                    allowThinking = provider != AiProvider.DEEPSEEK
                )
            ) {
                is AiCallResult.Success -> {
                    combinedScores.putAll(parseModelScores(recovery.text))
                }
                is AiCallResult.Failure -> Unit
            }
        }

        if (combinedScores.isEmpty()) {
            val errDetail = lastError ?: "nessun punteggio JSON leggibile"
            GeminiRerankOutcome(
                scores = emptyMap(),
                statusSummary = "⚠️ Errore ${provider.shortLabel} ($effectiveModel) $errDetail ($timeStr)",
                isError = true
            )
        } else {
            val evaluatedCount = topCandidates.count { it.id in combinedScores }
            val posCount = combinedScores.values.count { it.score >= 60.0 }
            val negCount = combinedScores.values.count { it.score <= 38.0 }
            val partialSuffix = if (lastError != null) " · parziale ($lastError)" else ""
            GeminiRerankOutcome(
                scores = combinedScores,
                statusSummary = "✨ ${provider.shortLabel} ($effectiveModel) attivo ($timeStr) · $evaluatedCount/${topCandidates.size} offerte analizzate: $posCount consigliate, $negCount sconsigliate$partialSuffix",
                isError = false
            )
        }
    }

    suspend fun testKey(
        apiKey: String,
        modelId: String = GeminiModels.FLASH_LITE,
        provider: AiProvider = AiProvider.GEMINI
    ): Result<String> = aiClient.testConnection(
        provider = provider,
        apiKey = apiKey,
        modelId = modelId
    )

    internal fun parseModelScores(rawJsonText: String): Map<String, SemanticRerankEntry> {
        val cleaned = rawJsonText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (cleaned.isBlank()) return emptyMap()

        val arrayCandidate = extractJsonArray(cleaned) ?: cleaned
        return runCatching {
            val entries = json.decodeFromString<List<GeminiScoreItem>>(arrayCandidate)
            entries.associate { item ->
                val shortBadge = (item.badge ?: item.reason)
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.take(64)
                val detailed = (item.analysis ?: item.reason)
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.take(420)
                item.id to SemanticRerankEntry(
                    score = item.score.coerceIn(0.0, 100.0),
                    reason = shortBadge,
                    detailedReason = detailed
                )
            }
        }.getOrElse {
            // Strict decoding is all-or-nothing: one malformed item (e.g. score as string)
            // or output truncated at the token cap (finishReason=MAX_TOKENS) used to discard
            // the whole batch. Salvage every complete JSON object instead.
            salvageModelScores(cleaned)
        }
    }

    private fun salvageModelScores(text: String): Map<String, SemanticRerankEntry> {
        val out = LinkedHashMap<String, SemanticRerankEntry>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val ch = text[i]
            if (start < 0) {
                if (ch == '{') {
                    start = i
                    depth = 1
                    inString = false
                    escaped = false
                }
                continue
            }
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (inString) continue
            when (ch) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        parseLenientScoreObject(text.substring(start, i + 1))?.let { (id, entry) ->
                            out.putIfAbsent(id, entry)
                        }
                        start = -1
                    }
                }
            }
        }
        return out
    }

    private fun parseLenientScoreObject(objText: String): Pair<String, SemanticRerankEntry>? {
        val obj = runCatching { json.parseToJsonElement(objText).jsonObject }.getOrNull() ?: return null
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val scorePrim = obj["score"] as? JsonPrimitive
        val score = scorePrim?.doubleOrNull
            ?: scorePrim?.contentOrNull?.toDoubleOrNull()
            ?: 0.0

        fun textField(vararg names: String): String? = names.firstNotNullOfOrNull { name ->
            (obj[name] as? JsonPrimitive)?.contentOrNull
        }

        val badge = textField("badge", "reason")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.take(64)
        val detailed = textField("analysis", "reason")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.take(420)
        return id to SemanticRerankEntry(
            score = score.coerceIn(0.0, 100.0),
            reason = badge,
            detailedReason = detailed
        )
    }

    private fun extractJsonArray(text: String): String? {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else null
    }

    private fun formatLibraryEntry(game: LikedGame): String {
        val tags = (game.steamTagNames.take(5) + game.gameCategories).distinct().joinToString(", ")
        val ratingLabel = game.rating?.let { "${it}★" } ?: "Posseduto"
        val ownedSuffix = if (game.isOwned && game.rating != null) " · in libreria" else ""
        val noteSuffix = game.userNote?.trim()?.takeIf { it.isNotEmpty() }?.let { " — Nota utente: \"$it\"" }.orEmpty()
        return "- [$ratingLabel$ownedSuffix] ${game.title} [${tags.ifBlank { game.publisher }}]$noteSuffix"
    }

    private fun buildPrompt(
        likedGames: List<LikedGame>,
        candidates: List<Deal>,
        userTastePrompt: String,
        gamerSoulProfile: GamerSoulProfile? = null
    ): String {
        val tasteSection = if (userTastePrompt.isBlank()) {
            "(nessuna preferenza testuale extra)"
        } else {
            userTastePrompt
        }

        val positives = likedGames
            .filter { it.isPositiveRating }
            .sortedWith(compareByDescending<LikedGame> { it.rating ?: 0 }.thenByDescending { !it.userNote.isNullOrBlank() })
            .take(22)
        val negatives = likedGames
            .filter { it.isNegativeRating }
            .sortedWith(compareBy<LikedGame> { it.rating ?: 5 }.thenByDescending { !it.userNote.isNullOrBlank() })
            .take(10)
        val neutralsAndBacklog = likedGames
            .filter { !it.isPositiveRating && !it.isNegativeRating && (it.rating == 3 || it.isOwned || !it.userNote.isNullOrBlank()) }
            .sortedByDescending { !it.userNote.isNullOrBlank() }
            .take(15)
        val posText = if (positives.isEmpty()) "(nessuno)" else positives.joinToString("\n", transform = ::formatLibraryEntry)
        val negText = if (negatives.isEmpty()) "(nessuno)" else negatives.joinToString("\n", transform = ::formatLibraryEntry)
        val backlogText = if (neutralsAndBacklog.isEmpty()) "(nessuno)" else neutralsAndBacklog.joinToString("\n", transform = ::formatLibraryEntry)

        val libraryContextSection = """
            CONTESTO GUSTI REALI (solo riferimento interno per cogliere sfumature, estetica e preferenze — DIVIETO di nominare questi titoli nella risposta):
            Apprezzati (4-5★):
            $posText

            Non piaciuti (1-2★):
            $negText

            Altri segnali / note (3★ / libreria):
            $backlogText
        """.trimIndent()

        val profileSection = if (gamerSoulProfile != null) {
            val pillars = gamerSoulProfile.corePillars.joinToString(" | ").ifBlank { "(non specificati)" }
            val redFlags = gamerSoulProfile.redFlags.joinToString(" | ").ifBlank { "(nessuno)" }
            """
            ANIMA DA GIOCATORE:
            - Archetipo: ${gamerSoulProfile.archetypeTitle}
            - Ritratto: ${gamerSoulProfile.soulSummary}
            - Cosa cerca (pilastri): $pillars
            - Cosa evita (red flag): $redFlags

            PREFERENZE TESTUALI UTENTE:
            $tasteSection

            $libraryContextSection
            """.trimIndent()
        } else {
            """
            PREFERENZE TESTUALI UTENTE:
            $tasteSection

            $libraryContextSection
            """.trimIndent()
        }

        val candidatesText = candidates.joinToString("\n") { deal ->
            val tags = (deal.steamTagNames.take(7) + deal.gameCategories).distinct().joinToString(", ")
            val acclaim = if (deal.steamReviewCount > 0 && deal.steamPositivePercent != null) {
                " | Steam ${deal.steamPositivePercent}% pos (${deal.steamReviewCount} rec)"
            } else {
                ""
            }
            val studio = listOfNotNull(
                deal.developer?.takeIf { it.isNotBlank() },
                deal.publisher.takeIf { it.isNotBlank() }
            ).distinct().joinToString(" / ")
            val priceInfo = String.format(
                Locale.US,
                "%.2f€->%.2f€ (-%d%%)",
                deal.regularPriceEur,
                deal.discountedPriceEur,
                deal.discountPercent
            )
            val blurb = deal.excerpt?.take(240)?.replace("\n", " ").orEmpty()
            "- id=${deal.id} | [${deal.platform.shortLabel}] ${deal.title} ($studio) | [$tags]$acclaim | $priceInfo | $blurb"
        }

        return """
            Sei un critico e curatore esperto di videogiochi Nintendo Switch e Nintendo Switch 2.
            Valuta OGNI SINGOLO gioco in `OFFERTE CANDIDATE` in modo critico e onesto (NON fidarti ciecamente della sinossi di marketing) su tre assi:
            1) Qualità oggettiva reale: profondità e pulizia del gameplay loop, assenza di difetti noti (controlli legnosi, backtracking/RNG logorante, confusione visiva, sfida troppo facile o banale, porting rotti su Switch), accoglienza critica/Steam.
            2) Identità artistica e atmosfera: premia giochi con stile visivo, musica e personalità riconoscibili; penalizza cloni derivativi o visivamente anonimi se il giocatore dà valore all'arte.
            3) Affinità sfaccettata con l'utente: valuta rispetto a TUTTE le sue anime (voti, note reali, pilastri e preferenze) senza applicare red flag in modo cieco (es. non bocciare un capolavoro narrativo o gotico se incontra uno dei suoi lati reali e non cade nei suoi veri difetti odiati).

            DIVIETO ASSOLUTO: NON citare, NON nominare e NON fare paragoni con altri videogiochi (né in `badge` né in `analysis`). Parla SOLO del gioco valutato, della sua qualità reale, della sua identità artistica e di come incontra o contrasta i gusti del giocatore.

            Scala score 0..100:
            - 72..100: titolo eccellente e fortemente in linea con una o più anime del giocatore (anche con forte identità artistica/qualità)
            - 45..71: valido ma parzialmente allineato, esteticamente/meccanicamente derivativo, o con compromessi noti
            - 0..44: debole qualitativamente, anonimo/banale, con gravi pecche di gameplay oppure in netto contrasto con i red flag del giocatore

            REGOLA FONDAMENTALE: restituisci un oggetto JSON per TUTTI e ${candidates.size} i titoli elencati (inclusi quelli neutri 45..71, NON omettere alcun `id`).
            Restituisci SOLO un array JSON valido con questo schema esatto:
            [{"id":"<id>","score":<0..100>,"badge":"<3-6 parole sintetiche su qualità, stile e affinità, senza citare altri giochi>","analysis":"<2 frasi specifiche in italiano (25-45 parole): spiega la qualità reale del gioco, l'identità artistica e perché incontra o contrasta i gusti del giocatore, SENZA nominare altri titoli>"}]

            $profileSection

            OFFERTE CANDIDATE (${candidates.size} titoli):
            $candidatesText
        """.trimIndent()
    }

    companion object {
        const val MAX_CANDIDATES = 80
        const val BATCH_SIZE = 15

        fun computeProfileSignature(
            modelId: String,
            likedGames: List<LikedGame>,
            userTastePrompt: String = "",
            provider: AiProvider = AiProvider.GEMINI,
            gamerSoulProfile: GamerSoulProfile? = null
        ): String {
            val libSig = likedGames
                .filter { it.rating != null || !it.userNote.isNullOrBlank() || it.isOwned }
                .sortedBy { it.id }
                .joinToString("|") {
                    "${it.id}:${it.rating ?: 0}:${if (it.isOwned) 1 else 0}:${it.userNote.orEmpty().trim()}"
                }
            val soulSig = if (gamerSoulProfile != null) {
                "soul:${gamerSoulProfile.archetypeTitle}|${gamerSoulProfile.soulSummary}|${gamerSoulProfile.corePillars.joinToString(",")}|${gamerSoulProfile.redFlags.joinToString(",")}#lib:$libSig"
            } else {
                "lib:$libSig"
            }
            val raw = "v3-soul:${provider.id}:$modelId#$soulSig#${userTastePrompt.trim()}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(24)
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}

@Serializable
data class GeminiThinkingConfig(
    val thinkingLevel: String
)

@Serializable
internal data class GeminiGenerateRequest(
    val contents: List<GeminiContent>,
    val tools: List<GeminiTool>? = null,
    val generationConfig: GeminiGenerationConfig
)

@Serializable
internal data class GeminiTool(
    val google_search: Map<String, String>
)

@Serializable
internal data class GeminiContent(
    val parts: List<GeminiPart>
)

@Serializable
internal data class GeminiPart(
    val text: String? = null,
    val thought: Boolean? = null
)

@Serializable
internal data class GeminiGenerationConfig(
    val responseMimeType: String? = null,
    val temperature: Double = 0.2,
    val maxOutputTokens: Int? = null,
    val thinkingConfig: GeminiThinkingConfig? = null
)

@Serializable
internal data class GeminiGenerateResponse(
    val candidates: List<GeminiCandidate> = emptyList()
)

@Serializable
internal data class GeminiCandidate(
    val content: GeminiResponseContent? = null,
    val finishReason: String? = null
)

@Serializable
internal data class GeminiResponseContent(
    val parts: List<GeminiPart> = emptyList()
)

@Serializable
internal data class GeminiScoreItem(
    val id: String,
    val score: Double = 0.0,
    val badge: String? = null,
    val analysis: String? = null,
    val reason: String? = null
)

@Serializable
internal data class GeminiErrorEnvelope(
    val error: GeminiErrorDetail? = null
)

@Serializable
internal data class GeminiErrorDetail(
    val code: Int? = null,
    val message: String? = null
)

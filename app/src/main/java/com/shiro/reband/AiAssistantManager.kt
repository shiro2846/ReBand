package com.shiro.reband

import android.content.Context
import android.content.SharedPreferences
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * AI Assistant Manager for Microsoft Band 2
 * ==========================================
 * Repurposes the native Cortana tile (UUID: d7fb5ff5-906a-4f2c-8269-dde6a75138c4)
 * as an AI assistant interface. Supports:
 *   - Google Gemini API (default, natively supports text and wrist mic audio)
 *   - OpenAI ChatGPT (GPT-4o-mini / GPT-4o)
 *   - Custom / Local Webhook (e.g. Home Assistant, Ollama)
 *
 * Formats responses into concise, wrist-friendly text and pushes them directly
 * to the Cortana tile with haptic buzz and modal preview.
 */
object AiAssistantManager {

    private const val TAG = "AiAssistantManager"

    const val PREFS_NAME = "ai_assistant_prefs"
    const val PREF_ENABLED = "ai_assistant_enabled"
    const val PREF_PROVIDER = "ai_assistant_provider" // "gemini", "openai", "custom"
    const val PREF_GEMINI_KEY = "gemini_api_key"
    const val PREF_GEMINI_MODEL = "gemini_model"
    const val PREF_OPENAI_KEY = "openai_api_key"
    const val PREF_OPENAI_MODEL = "openai_model"
    const val PREF_CUSTOM_URL = "custom_webhook_url"
    const val PREF_SYSTEM_PROMPT = "system_prompt"
    const val PREF_SPEAK_TTS = "speak_tts"
    const val PREF_AUTO_DAILY_BRIEF = "auto_daily_brief"
    const val PREF_LAST_VOICE_SUMMARY = "last_voice_summary"
    const val LAST_VOICE_WAV_FILENAME = "last_band_voice.wav"

    const val DEFAULT_GEMINI_MODEL = "gemini-4-hydrogen"
    const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"

    internal fun isDeprecatedGeminiModel(model: String): Boolean {
        val m = model.removePrefix("models/").trim().lowercase(Locale.US)
        return m.isBlank() ||
            m.startsWith("gemini-1.") ||
            m.startsWith("gemini-2.0") ||
            m.startsWith("gemini-2.5")
    }

    internal fun pickBestAvailableGeminiModel(available: List<String>): String? {
        if (available.isEmpty()) return null
        return available.firstOrNull { it == "gemini-4-hydrogen" }
            ?: available.firstOrNull { it == "gemini-4-neon" }
            ?: available.firstOrNull { it == "gemini-3.8-flash" }
            ?: available.firstOrNull { it == "gemini-3.5-flash-lite" }
            ?: available.firstOrNull { it.startsWith("gemini-4") && !it.contains("live") }
            ?: available.firstOrNull { it.contains("flash") && !it.contains("live") && !it.contains("tts") && !it.contains("image") }
            ?: available.first()
    }
    const val DEFAULT_SYSTEM_PROMPT =
        "You are an assistant for a Microsoft Band smartwatch. Keep answers concise, factual, under 2-3 sentences, plain text without markdown or emojis."

    private const val MIN_VOICE_DURATION_MS = 250L
    private const val SILENCE_RMS_DBFS = -52.0
    private const val SILENCE_PEAK_DBFS = -36.0
    private const val TARGET_PEAK_AMPLITUDE = 16384.0 // -6 dBFS
    private const val MAX_NORMALIZE_GAIN = 8.0

    data class ConditionedVoiceAudio(
        val pcmBytes: ByteArray,
        val durationMs: Long,
        val rmsDbfs: Double,
        val peakDbfs: Double,
        val gainApplied: Double,
        val isTooShort: Boolean,
        val isSilent: Boolean
    )

    data class VoiceAssistantReply(
        val heard: String?,
        val answer: String,
        val isUnclear: Boolean
    )

    fun getLastVoiceWavFile(context: Context): File = File(context.cacheDir, LAST_VOICE_WAV_FILENAME)

    fun getLastVoiceSummary(context: Context): String =
        getPrefs(context).getString(PREF_LAST_VOICE_SUMMARY, "") ?: ""

    private fun saveLastVoiceSummary(context: Context, summary: String) {
        getPrefs(context).edit().putString(PREF_LAST_VOICE_SUMMARY, summary).apply()
    }

    private val executor = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(PREF_ENABLED, true)
    }

    fun isAutoDailyBriefEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(PREF_AUTO_DAILY_BRIEF, false)
    }

    fun getProvider(context: Context): String {
        return getPrefs(context).getString(PREF_PROVIDER, "gemini") ?: "gemini"
    }

    /**
     * Called when the Cortana tile is opened on the Band (TileEventType.Opened).
     * If configured, generates a fresh quick daily brief and pushes it to the wrist.
     */
    fun onCortanaTileOpened(context: Context) {
        if (!isEnabled(context) || !isAutoDailyBriefEnabled(context)) return

        val prefs = getPrefs(context)
        val provider = getProvider(context)
        val apiKey = when (provider) {
            "gemini" -> prefs.getString(PREF_GEMINI_KEY, "") ?: ""
            "openai" -> prefs.getString(PREF_OPENAI_KEY, "") ?: ""
            "custom" -> prefs.getString(PREF_CUSTOM_URL, "") ?: ""
            else -> ""
        }

        val client = BandBleService.instance?.getBleClient() ?: return
        val address = client.connectedDevice?.address ?: return

        if (apiKey.isBlank()) {
            client.sendTileMessage(
                title = "AI Assistant",
                body = "Please configure your $provider API key in ReBand Settings.",
                targetTile = BuiltInTile.Cortana
            )
            return
        }

        // Generate a smart daily summary based on current telemetry
        val stepReading = BandBleService.instance?.latestStepReading
        val stepsStr = stepReading?.let { "${it.steps} steps" } ?: "steps tracking active"
        val battery = client.latestBatteryPercent
        val batteryStr = if (battery in 0..100) "$battery%" else "unknown"
        val timeStr = SimpleDateFormat("h:mm a, EEEE", Locale.getDefault()).format(Date())

        val prompt = "Provide a 2-sentence friendly daily status briefing for the user on their smartwatch. " +
                "Current time: $timeStr, Activity: $stepsStr, Battery: $batteryStr."

        queryAssistant(
            context = context,
            prompt = prompt,
            overrideTitle = "Daily Brief",
            canSend = {
                isEnabled(context) && BandBleService.instance?.getBleClient() === client &&
                    client.isRfcommConnected && client.connectedDevice?.address == address
            },
            onComplete = null
        )
    }

    /**
     * Submit a text prompt to the user's configured AI assistant.
     */
    fun queryAssistant(
        context: Context,
        prompt: String,
        overrideTitle: String? = null,
        onComplete: ((Result<String>) -> Unit)? = null
    ) = queryAssistant(context, prompt, overrideTitle, canSend = null, onComplete = onComplete)

    internal fun enqueueTextRequest(executor: Executor, canSend: (() -> Boolean)?, request: () -> Unit) {
        executor.execute {
            if (canSend?.invoke() != false) request()
        }
    }

    private fun queryAssistant(
        context: Context,
        prompt: String,
        overrideTitle: String?,
        canSend: (() -> Boolean)?,
        onComplete: ((Result<String>) -> Unit)?
    ) {
        enqueueTextRequest(executor, canSend) {
            try {
                val prefs = getPrefs(context)
                val provider = getProvider(context)
                val baseSystemPrompt = prefs.getString(PREF_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT) ?: DEFAULT_SYSTEM_PROMPT
                val systemPrompt = buildSystemPromptWithContext(context, baseSystemPrompt)

                val responseText = when (provider) {
                    "gemini" -> {
                        val key = prefs.getString(PREF_GEMINI_KEY, "") ?: ""
                        if (key.isBlank()) throw IllegalStateException("Gemini API key is not configured.")
                        var model = prefs.getString(PREF_GEMINI_MODEL, DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
                        if (isDeprecatedGeminiModel(model)) {
                            model = DEFAULT_GEMINI_MODEL
                            prefs.edit().putString(PREF_GEMINI_MODEL, model).apply()
                        }
                        callGeminiText(context, key, model, systemPrompt, prompt, canSend)
                    }
                    "openai" -> {
                        val key = prefs.getString(PREF_OPENAI_KEY, "") ?: ""
                        if (key.isBlank()) throw IllegalStateException("OpenAI API key is not configured.")
                        val model = prefs.getString(PREF_OPENAI_MODEL, DEFAULT_OPENAI_MODEL) ?: DEFAULT_OPENAI_MODEL
                        callOpenAiText(key, model, systemPrompt, prompt, canSend)
                    }
                    "custom" -> {
                        val url = prefs.getString(PREF_CUSTOM_URL, "") ?: ""
                        if (url.isBlank()) throw IllegalStateException("Custom Webhook URL is not configured.")
                        callCustomWebhook(url, prompt, canSend)
                    }
                    else -> throw IllegalArgumentException("Unknown AI provider: $provider")
                }

                val cleanText = sanitizeForBand(responseText)
                val title = overrideTitle ?: when (provider) {
                    "gemini" -> "Gemini"
                    "openai" -> "ChatGPT"
                    else -> "Assistant"
                }

                if (canSend?.invoke() == false) return@enqueueTextRequest
                deliverResponseToBand(title, cleanText)
                maybeSpeakResponse(context, cleanText)
                onComplete?.invoke(Result.success(cleanText))
            } catch (_: CancellationException) {
                return@enqueueTextRequest
            } catch (e: Exception) {
                if (canSend?.invoke() == false) return@enqueueTextRequest
                Log.e(TAG, "Error querying AI assistant: ${e.message}", e)
                val errMessage = "Error: ${e.message?.take(100) ?: "Query failed"}"
                deliverResponseToBand("AI Error", errMessage)
                onComplete?.invoke(Result.failure(e))
            }
        }
    }

    /**
     * Submit raw audio captured from the Band's wrist microphone.
     * Encodes raw PCM to WAV and passes it to Gemini's multimodal audio API.
     */
    fun queryAssistantWithAudio(
        context: Context,
        rawPcmBytes: ByteArray,
        sampleRate: Int = 16000,
        onComplete: ((Result<String>) -> Unit)? = null
    ) {
        if (!isEnabled(context)) return
        if (rawPcmBytes.isEmpty()) {
            Log.w(TAG, "Voice recording was empty, skipping query")
            return
        }

        executor.execute {
            try {
                val prefs = getPrefs(context)
                val provider = getProvider(context)
                val baseSystemPrompt = prefs.getString(PREF_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT) ?: DEFAULT_SYSTEM_PROMPT
                val enrichedSystemPrompt = buildSystemPromptWithContext(context, baseSystemPrompt)

                val conditioned = conditionVoicePcm(rawPcmBytes, sampleRate = sampleRate)
                val wavBytes = pcmToWav(conditioned.pcmBytes, sampleRate = sampleRate)

                runCatching {
                    getLastVoiceWavFile(context).writeBytes(wavBytes)
                }.onFailure { e ->
                    Log.w(TAG, "Failed to save last voice WAV clip: ${e.message}")
                }

                val durationSec = String.format(Locale.US, "%.1fs", conditioned.durationMs / 1000.0)
                Log.i(
                    TAG,
                    "Voice audio stats: ${rawPcmBytes.size}B ($durationSec), " +
                        "rms=${String.format(Locale.US, "%.1f", conditioned.rmsDbfs)}dBFS, " +
                        "peak=${String.format(Locale.US, "%.1f", conditioned.peakDbfs)}dBFS, " +
                        "gain=${String.format(Locale.US, "%.2fx", conditioned.gainApplied)}"
                )

                if (conditioned.isTooShort || conditioned.isSilent) {
                    val reason = if (conditioned.isTooShort) "too short ($durationSec)" else "too quiet/silent ($durationSec)"
                    val fallbackMsg = "I didn't hear anything. Hold the Action button and speak clearly."
                    saveLastVoiceSummary(context, "Clip $reason — skipped AI call")
                    val client = BandBleService.instance?.getBleClient()
                    if (client != null && client.isConnected && client.isRfcommConnected) {
                        client.sendCortanaNotification(BandCortanaStatus.FinalMessage, fallbackMsg)
                    }
                    onComplete?.invoke(Result.success(fallbackMsg))
                    return@execute
                }

                // Gemini natively supports multimodal audio; OpenAI uses Whisper -> Chat Completions
                val rawResponseText = when (provider) {
                    "gemini" -> {
                        val key = prefs.getString(PREF_GEMINI_KEY, "") ?: ""
                        if (key.isBlank()) throw IllegalStateException("Gemini API key is not configured.")
                        var model = prefs.getString(PREF_GEMINI_MODEL, DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
                        if (isDeprecatedGeminiModel(model)) {
                            model = DEFAULT_GEMINI_MODEL
                            prefs.edit().putString(PREF_GEMINI_MODEL, model).apply()
                        }
                        if (!isEnabled(context)) return@execute
                        callGeminiAudio(context, key, model, enrichedSystemPrompt, wavBytes)
                    }
                    "openai" -> {
                        val key = prefs.getString(PREF_OPENAI_KEY, "") ?: ""
                        if (key.isBlank()) throw IllegalStateException("OpenAI API key is not configured.")
                        val model = prefs.getString(PREF_OPENAI_MODEL, DEFAULT_OPENAI_MODEL) ?: DEFAULT_OPENAI_MODEL
                        val transcript = callOpenAiWhisper(key, wavBytes).trim()
                        if (transcript.isBlank()) {
                            "HEARD: UNCLEAR\nANSWER: Sorry, I couldn't hear that clearly. Please try again."
                        } else {
                            val reply = callOpenAiText(key, model, enrichedSystemPrompt, transcript, canSend = null)
                            "HEARD: $transcript\nANSWER: $reply"
                        }
                    }
                    else -> {
                        throw UnsupportedOperationException("Direct wrist microphone audio requires Google Gemini or OpenAI.")
                    }
                }

                val parsed = parseVoiceAssistantResponse(rawResponseText)
                val cleanText = sanitizeForBand(parsed.answer)
                val heardLabel = parsed.heard?.take(80) ?: "(no transcript)"
                Log.i(TAG, "Voice AI heard='$heardLabel' -> answer='$cleanText'")
                saveLastVoiceSummary(
                    context,
                    "$durationSec · Heard: \"$heardLabel\""
                )

                val client = BandBleService.instance?.getBleClient()
                if (client != null && client.isConnected && client.isRfcommConnected) {
                    Log.i(TAG, "Delivering interactive Cortana voice response to Band: $cleanText")
                    // 1. Send Cortana Notification (0xDD, 0) to resolve the active "Thinking..." session on wrist
                    client.sendCortanaNotification(BandCortanaStatus.FinalMessage, cleanText)
                    // 2. Archive silently into tile inbox without popping up an intrusive modal dialog
                    client.sendTileMessage(
                        title = "Gemini Voice",
                        body = cleanText,
                        targetTile = BuiltInTile.Cortana,
                        flags = BandNotificationBuilder.Flags.UNMODIFIED
                    )
                }
                maybeSpeakResponse(context, cleanText)
                onComplete?.invoke(Result.success(cleanText))
            } catch (e: Exception) {
                Log.e(TAG, "Error processing wrist audio: ${e.message}", e)
                val errMessage = "Voice error: ${e.message?.take(100) ?: "Query failed"}"
                val client = BandBleService.instance?.getBleClient()
                if (client != null && client.isConnected && client.isRfcommConnected) {
                    client.sendCortanaNotification(BandCortanaStatus.Error, errMessage)
                }
                onComplete?.invoke(Result.failure(e))
            }
        }
    }

    /**
     * Transcribes Band 2 wrist voice dictation (VoicePushType.Dictation = 2) and sends the exact
     * text back via CortanaNotification(TextDictation) so the user can confirm & send a reply
     * to any Android notification (SMS, WhatsApp, Discord, Telegram, Signal, etc.).
     */
    fun transcribeForDictation(
        context: Context,
        rawPcmBytes: ByteArray,
        sampleRate: Int = 16000,
        onComplete: ((Result<String>) -> Unit)? = null
    ) {
        if (rawPcmBytes.isEmpty()) {
            Log.w(TAG, "Voice dictation buffer was empty, skipping")
            return
        }
        executor.execute {
            try {
                val prefs = getPrefs(context)
                val provider = getProvider(context)
                val conditioned = conditionVoicePcm(rawPcmBytes, sampleRate = sampleRate)
                val wavBytes = pcmToWav(conditioned.pcmBytes, sampleRate = sampleRate)
                runCatching { getLastVoiceWavFile(context).writeBytes(wavBytes) }

                val durationSec = String.format(Locale.US, "%.1fs", conditioned.durationMs / 1000.0)
                if (conditioned.isTooShort || conditioned.isSilent) {
                    saveLastVoiceSummary(context, "Dictation $durationSec — silent/too short")
                    val client = BandBleService.instance?.getBleClient()
                    if (client != null && client.isConnected && client.isRfcommConnected) {
                        client.sendCortanaNotification(BandCortanaStatus.Error, "Didn't catch that. Try again.")
                    }
                    onComplete?.invoke(Result.failure(IllegalStateException("Dictation too quiet")))
                    return@execute
                }

                val transcript = when (provider) {
                    "openai" -> {
                        val key = prefs.getString(PREF_OPENAI_KEY, "") ?: ""
                        if (key.isBlank()) throw IllegalStateException("OpenAI API key is not configured.")
                        callOpenAiWhisper(key, wavBytes)
                    }
                    else -> {
                        val key = prefs.getString(PREF_GEMINI_KEY, "") ?: ""
                        if (key.isBlank()) throw IllegalStateException("Gemini API key is not configured for voice dictation.")
                        var model = prefs.getString(PREF_GEMINI_MODEL, DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
                        if (isDeprecatedGeminiModel(model)) {
                            model = DEFAULT_GEMINI_MODEL
                            prefs.edit().putString(PREF_GEMINI_MODEL, model).apply()
                        }
                        callGeminiTranscribe(key, model, wavBytes)
                    }
                }.trim().trim('"')

                val cleanTranscript = sanitizeForBand(transcript).take(160)
                if (cleanTranscript.isBlank() || cleanTranscript.equals("UNCLEAR", ignoreCase = true)) {
                    saveLastVoiceSummary(context, "Dictation $durationSec — unclear")
                    val client = BandBleService.instance?.getBleClient()
                    if (client != null && client.isConnected && client.isRfcommConnected) {
                        client.sendCortanaNotification(BandCortanaStatus.Error, "Couldn't hear clearly. Try again.")
                    }
                    onComplete?.invoke(Result.failure(IllegalStateException("Dictation unclear")))
                    return@execute
                }

                Log.i(TAG, "Voice dictation transcribed ($durationSec): \"$cleanTranscript\"")
                saveLastVoiceSummary(context, "Dictation $durationSec · \"$cleanTranscript\"")
                val client = BandBleService.instance?.getBleClient()
                if (client != null && client.isConnected && client.isRfcommConnected) {
                    client.sendCortanaNotification(BandCortanaStatus.TextDictation, cleanTranscript)
                }
                onComplete?.invoke(Result.success(cleanTranscript))
            } catch (e: Exception) {
                Log.e(TAG, "Error transcribing wrist dictation: ${e.message}", e)
                val client = BandBleService.instance?.getBleClient()
                if (client != null && client.isConnected && client.isRfcommConnected) {
                    client.sendCortanaNotification(BandCortanaStatus.Error, "Dictation error: ${e.message?.take(80) ?: "Failed"}")
                }
                onComplete?.invoke(Result.failure(e))
            }
        }
    }

    private fun callGeminiTranscribe(apiKey: String, model: String, wavBytes: ByteArray): String {
        val cleanModel = model.removePrefix("models/").trim()
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent"
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val jsonPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "audio/wav")
                                put("data", base64Audio)
                            })
                        })
                        put(JSONObject().apply {
                            put(
                                "text",
                                "Transcribe the user's spoken message verbatim as plain text with normal punctuation. " +
                                    "Output ONLY the transcribed message text (no quotes, no prefix, no commentary). " +
                                    "If the audio is silence, noise, or unintelligible, output exactly: UNCLEAR"
                            )
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 120)
                put("temperature", 0.0)
            })
        }

        val responseJson = executePost(
            endpoint,
            jsonPayload.toString(),
            extraHeaders = mapOf("x-goog-api-key" to apiKey)
        )
        val root = JSONObject(responseJson)
        val candidates = root.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
            if (parts != null && parts.length() > 0) {
                return parts.getJSONObject(0).optString("text", "").trim()
            }
        }
        val errorObj = root.optJSONObject("error")
        if (errorObj != null) {
            throw java.io.IOException("Gemini Error: " + errorObj.optString("message", "Unknown error"))
        }
        return ""
    }

    /**
     * OpenAI Whisper audio transcription (/v1/audio/transcriptions) using multipart/form-data.
     */
    private fun callOpenAiWhisper(apiKey: String, wavBytes: ByteArray): String {
        val boundary = "----ReBandWhisperBoundary${System.currentTimeMillis()}"
        val url = URL("https://api.openai.com/v1/audio/transcriptions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 25000
            doInput = true
            doOutput = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            conn.outputStream.use { out ->
                fun writeStr(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
                writeStr("--$boundary\r\n")
                writeStr("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
                writeStr("whisper-1\r\n")
                writeStr("--$boundary\r\n")
                writeStr("Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\n")
                writeStr("Content-Type: audio/wav\r\n\r\n")
                out.write(wavBytes)
                writeStr("\r\n--$boundary--\r\n")
                out.flush()
            }
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
        val responseJson = readHttpResponse(conn)
        return JSONObject(responseJson).optString("text", "").trim()
    }

    private fun deliverResponseToBand(title: String, text: String) {
        val client = BandBleService.instance?.getBleClient() ?: return
        if (!client.isConnected || !client.isRfcommConnected) return

        Log.i(TAG, "Pushing AI Assistant response to Cortana tile: $title -> $text")
        client.sendTileMessage(
            title = title.take(40),
            body = text.take(320),
            targetTile = BuiltInTile.Cortana,
            flags = BandNotificationBuilder.Flags.FORCE_DIALOG
        )
    }

    private fun maybeSpeakResponse(context: Context, text: String) {
        val prefs = getPrefs(context)
        if (!prefs.getBoolean(PREF_SPEAK_TTS, false)) return

        if (tts == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.language = Locale.getDefault()
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "BAND_AI_TTS")
                }
            }
        } else if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "BAND_AI_TTS")
        }
    }

    /**
     * Google Gemini REST API (Text) with automatic model discovery fallback.
     */
    private fun callGeminiText(
        context: Context,
        apiKey: String,
        model: String,
        systemPrompt: String,
        prompt: String,
        canSend: (() -> Boolean)?
    ): String {
        try {
            return doCallGeminiText(apiKey, model, systemPrompt, prompt, canSend)
        } catch (e: Exception) {
            val msg = e.message ?: ""
            if (msg.contains("not found for API version", ignoreCase = true) || msg.contains("404")) {
                checkTextRequestAllowed(canSend)
                Log.w(TAG, "Model '$model' not found ($msg). Auto-detecting working models for this key...")
                val available = runCatching { fetchAvailableGeminiModels(apiKey) }.getOrNull()
                val fallback = available?.let { pickBestAvailableGeminiModel(it) }
                if (fallback != null) {
                    Log.i(TAG, "Auto-discovered active Gemini model: '$fallback'. Retrying query...")
                    getPrefs(context).edit().putString(PREF_GEMINI_MODEL, fallback).apply()
                    return doCallGeminiText(apiKey, fallback, systemPrompt, prompt, canSend)
                }
            }
            throw e
        }
    }

    private fun doCallGeminiText(
        apiKey: String,
        model: String,
        systemPrompt: String,
        prompt: String,
        canSend: (() -> Boolean)?
    ): String {
        val cleanModel = model.removePrefix("models/").trim()
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent"
        val jsonPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", prompt) })
                    })
                })
            })
            if (systemPrompt.isNotBlank()) {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", systemPrompt) })
                    })
                })
            }
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 120)
                put("temperature", 0.7)
            })
        }

        val responseJson = executePost(
            endpoint,
            jsonPayload.toString(),
            extraHeaders = mapOf("x-goog-api-key" to apiKey),
            canSend = canSend
        )
        val root = JSONObject(responseJson)
        val candidates = root.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val content = candidates.getJSONObject(0).optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (parts != null && parts.length() > 0) {
                return parts.getJSONObject(0).optString("text", "")
            }
        }
        val errorObj = root.optJSONObject("error")
        if (errorObj != null) {
            throw java.io.IOException("Gemini Error: " + errorObj.optString("message", "Unknown error"))
        }
        return "No response received from Gemini."
    }

    /**
     * Google Gemini Multimodal REST API (Audio) with automatic model discovery fallback.
     */
    private fun callGeminiAudio(context: Context, apiKey: String, model: String, systemPrompt: String, wavBytes: ByteArray): String {
        try {
            return doCallGeminiAudio(apiKey, model, systemPrompt, wavBytes)
        } catch (e: Exception) {
            val msg = e.message ?: ""
            if (msg.contains("not found for API version", ignoreCase = true) || msg.contains("404")) {
                Log.w(TAG, "Model '$model' not found ($msg). Auto-detecting working models for this key...")
                val available = runCatching { fetchAvailableGeminiModels(apiKey) }.getOrNull()
                val fallback = available?.let { pickBestAvailableGeminiModel(it) }
                if (fallback != null) {
                    Log.i(TAG, "Auto-discovered active Gemini audio model: '$fallback'. Retrying query...")
                    getPrefs(context).edit().putString(PREF_GEMINI_MODEL, fallback).apply()
                    if (!isEnabled(context)) throw java.io.IOException("Assistant is disabled")
                    return doCallGeminiAudio(apiKey, fallback, systemPrompt, wavBytes)
                }
            }
            throw e
        }
    }

    private fun doCallGeminiAudio(apiKey: String, model: String, systemPrompt: String, wavBytes: ByteArray): String {
        val cleanModel = model.removePrefix("models/").trim()
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent"
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val jsonPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "audio/wav")
                                put("data", base64Audio)
                            })
                        })
                        put(JSONObject().apply {
                            put(
                                "text",
                                "Listen carefully to the user's spoken audio from their smartwatch microphone. " +
                                    "Reply in EXACTLY two lines:\n" +
                                    "HEARD: <exact transcription of what the user said, or UNCLEAR if silent, noisy, or unintelligible>\n" +
                                    "ANSWER: <concise 1-2 sentence plain text answer with no markdown or emojis; if HEARD is UNCLEAR, reply: Sorry, I couldn't hear that clearly. Please try again.>\n" +
                                    "Never guess or invent an unrelated topic if you cannot clearly understand the speech."
                            )
                        })
                    })
                })
            })
            if (systemPrompt.isNotBlank()) {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", systemPrompt) })
                    })
                })
            }
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 180)
                put("temperature", 0.2)
            })
        }

        val responseJson = executePost(
            endpoint,
            jsonPayload.toString(),
            extraHeaders = mapOf("x-goog-api-key" to apiKey)
        )
        val root = JSONObject(responseJson)
        val candidates = root.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val content = candidates.getJSONObject(0).optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (parts != null && parts.length() > 0) {
                return parts.getJSONObject(0).optString("text", "")
            }
        }
        val errorObj = root.optJSONObject("error")
        if (errorObj != null) {
            throw java.io.IOException("Gemini Error: " + errorObj.optString("message", "Unknown error"))
        }
        return "No response received from Gemini."
    }

    /**
     * Query ModelService.ListModels to auto-discover models enabled for this API key.
     */
    fun fetchAvailableGeminiModels(apiKey: String): List<String> {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models"
        val responseJson = executeGet(endpoint, extraHeaders = mapOf("x-goog-api-key" to apiKey))
        val root = JSONObject(responseJson)
        val modelsArray = root.optJSONArray("models") ?: return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until modelsArray.length()) {
            val modelObj = modelsArray.getJSONObject(i)
            val name = modelObj.optString("name", "").removePrefix("models/")
            val methods = modelObj.optJSONArray("supportedGenerationMethods")
            val supportsGenerateContent = methods != null && (0 until methods.length()).any {
                methods.getString(it) == "generateContent"
            }
            if (supportsGenerateContent && name.isNotBlank()) {
                result.add(name)
            }
        }
        return result
    }

    private fun executeGet(endpointUrl: String, extraHeaders: Map<String, String> = emptyMap()): String {
        val url = URL(endpointUrl)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Accept", "application/json")
            for ((k, v) in extraHeaders) {
                setRequestProperty(k, v)
            }
        }

        return readHttpResponse(conn)
    }

    /**
     * OpenAI ChatGPT REST API (Text)
     */
    private fun callOpenAiText(
        apiKey: String,
        model: String,
        systemPrompt: String,
        prompt: String,
        canSend: (() -> Boolean)?
    ): String {
        val endpoint = "https://api.openai.com/v1/chat/completions"
        val jsonPayload = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                if (systemPrompt.isNotBlank()) {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                }
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
            put("max_tokens", 120)
            put("temperature", 0.7)
        }

        val headers = mapOf("Authorization" to "Bearer $apiKey")
        val responseJson = executePost(endpoint, jsonPayload.toString(), headers, canSend)
        val root = JSONObject(responseJson)
        val choices = root.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val message = choices.getJSONObject(0).optJSONObject("message")
            return message?.optString("content", "") ?: ""
        }
        val errorObj = root.optJSONObject("error")
        if (errorObj != null) {
            throw java.io.IOException("OpenAI Error: " + errorObj.optString("message", "Unknown error"))
        }
        return "No response received from OpenAI."
    }

    /**
     * Custom Webhook REST API
     */
    private fun callCustomWebhook(endpoint: String, prompt: String, canSend: (() -> Boolean)?): String {
        val jsonPayload = JSONObject().apply {
            put("prompt", prompt)
            put("message", prompt)
        }
        val responseJson = executePost(endpoint, jsonPayload.toString(), canSend = canSend)
        return try {
            val root = JSONObject(responseJson)
            root.optString("response", root.optString("text", root.optString("message", responseJson)))
        } catch (_: Exception) {
            responseJson.trim()
        }
    }

    private fun checkTextRequestAllowed(canSend: (() -> Boolean)?) {
        if (canSend?.invoke() == false) throw CancellationException("Automatic assistant request no longer applies")
    }

    private fun executePost(
        endpointUrl: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
        canSend: (() -> Boolean)? = null
    ): String {
        val url = URL(endpointUrl)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            for ((k, v) in extraHeaders) {
                setRequestProperty(k, v)
            }
        }

        try {
            checkTextRequestAllowed(canSend)
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }

        return readHttpResponse(conn)
    }

    internal fun readHttpResponse(conn: HttpURLConnection): String = try {
        val status = conn.responseCode
        if (status !in 200..299) throw java.io.IOException("Assistant server returned HTTP $status")
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
    } finally {
        conn.disconnect()
    }

    /**
     * Strips Markdown formatting (asterisks, hashtags, code blocks) and trailing whitespace
     * so it renders smoothly on the Band's character display.
     */
    fun sanitizeForBand(text: String): String {
        var clean = text
            .replace(Regex("\\*\\*(.*?)\\*\\*"), "$1") // Bold
            .replace(Regex("\\*(.*?)\\*"), "$1")       // Italic
            .replace(Regex("`{1,3}(.*?)`{1,3}"), "$1") // Inline code
            .replace(Regex("#+\\s*"), "")              // Headers
            .replace(Regex("^[\\s*-]+", RegexOption.MULTILINE), "") // List bullets
            .trim()

        if (clean.length > 320) {
            clean = clean.take(317) + "…"
        }
        return clean
    }

    /**
     * Enriches the base system prompt with live device time, cached weather, and Band telemetry
     * so common wrist questions ("what's the weather?", "what time is it?", "how many steps?")
     * can be answered accurately without guessing.
     */
    internal fun buildSystemPromptWithContext(context: Context, basePrompt: String): String {
        val parts = mutableListOf<String>()
        val nowStr = SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm a", Locale.getDefault()).format(Date())
        parts.add("Current local date/time: $nowStr.")

        runCatching {
            val live = BandLiveTilesPreferences.load(context)
            if (live.lastWeatherSummary.isNotBlank()) {
                val loc = live.weatherLocationName.takeIf { it.isNotBlank() }?.let { " for $it" } ?: ""
                parts.add("Latest synced weather$loc: ${live.lastWeatherSummary}.")
            }
        }

        runCatching {
            val service = BandBleService.instance
            val client = service?.getBleClient()
            val steps = service?.latestStepReading?.steps
            val battery = client?.latestBatteryPercent
            val telemetry = buildList {
                if (steps != null) add("$steps steps today")
                if (battery != null && battery in 0..100) add("Band battery $battery%")
            }
            if (telemetry.isNotEmpty()) {
                parts.add("Band telemetry: ${telemetry.joinToString(", ")}.")
            }
        }

        return "$basePrompt\n\nLive context (use only when relevant to the user's question):\n${parts.joinToString("\n")}"
    }

    /**
     * Parses the two-line HEARD / ANSWER format returned by Gemini audio queries.
     * Falls back cleanly if the model returns plain text without prefixes.
     */
    internal fun parseVoiceAssistantResponse(rawText: String): VoiceAssistantReply {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var heard: String? = null
        var answer: String? = null
        for (line in lines) {
            when {
                line.startsWith("HEARD:", ignoreCase = true) -> {
                    heard = line.substringAfter(":").trim().trim('"')
                }
                line.startsWith("ANSWER:", ignoreCase = true) -> {
                    answer = line.substringAfter(":").trim()
                }
            }
        }
        val isUnclear = heard != null && (
            heard.equals("UNCLEAR", ignoreCase = true) ||
                heard.equals("NONE", ignoreCase = true) ||
                heard.equals("SILENCE", ignoreCase = true) ||
                heard.isBlank()
            )
        val finalAnswer = when {
            isUnclear -> "Sorry, I couldn't hear that clearly. Please try again."
            !answer.isNullOrBlank() -> answer
            else -> rawText.trim()
        }
        return VoiceAssistantReply(heard = heard, answer = finalAnswer, isUnclear = isUnclear)
    }

    /**
     * Conditions raw 16-bit signed little-endian mono PCM from the Band wrist microphone:
     *   - Trims any trailing odd byte to maintain strict 16-bit sample alignment
     *   - Removes DC offset
     *   - Measures duration, RMS, and peak amplitude to reject silence/accidental taps
     *   - Gently normalizes quiet speech toward -6 dBFS (capped at 8x gain) so speech recognition
     *     is reliable without amplifying pure silence into noise.
     */
    internal fun conditionVoicePcm(rawPcm: ByteArray, sampleRate: Int = 16000): ConditionedVoiceAudio {
        val evenLen = rawPcm.size and 1.inv()
        val sampleCount = evenLen / 2
        if (sampleCount == 0 || sampleRate <= 0) {
            return ConditionedVoiceAudio(
                pcmBytes = ByteArray(0),
                durationMs = 0L,
                rmsDbfs = -100.0,
                peakDbfs = -100.0,
                gainApplied = 1.0,
                isTooShort = true,
                isSilent = true
            )
        }

        val durationMs = (sampleCount * 1000L) / sampleRate
        val samples = DoubleArray(sampleCount)
        var sum = 0.0
        for (i in 0 until sampleCount) {
            val lo = rawPcm[i * 2].toInt() and 0xFF
            val hi = rawPcm[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            samples[i] = sample
            sum += sample
        }
        val mean = sum / sampleCount

        var sumSq = 0.0
        var peak = 0.0
        for (i in 0 until sampleCount) {
            val centered = samples[i] - mean
            samples[i] = centered
            sumSq += centered * centered
            val a = abs(centered)
            if (a > peak) peak = a
        }

        val rms = sqrt(sumSq / sampleCount)
        val rmsDbfs = if (rms > 0.0) 20.0 * log10(rms / 32768.0) else -100.0
        val peakDbfs = if (peak > 0.0) 20.0 * log10(peak / 32768.0) else -100.0
        val isTooShort = durationMs < MIN_VOICE_DURATION_MS
        val isSilent = rmsDbfs < SILENCE_RMS_DBFS && peakDbfs < SILENCE_PEAK_DBFS

        val gain = if (!isSilent && peak > 120.0 && peak < TARGET_PEAK_AMPLITUDE) {
            val candidate = (TARGET_PEAK_AMPLITUDE / peak).coerceAtMost(MAX_NORMALIZE_GAIN)
            if (candidate > 1.25) candidate else 1.0
        } else {
            1.0
        }

        val out = ByteArray(evenLen)
        for (i in 0 until sampleCount) {
            val scaled = (samples[i] * gain).roundToInt().coerceIn(-32768, 32767)
            out[i * 2] = (scaled and 0xFF).toByte()
            out[i * 2 + 1] = ((scaled shr 8) and 0xFF).toByte()
        }

        return ConditionedVoiceAudio(
            pcmBytes = out,
            durationMs = durationMs,
            rmsDbfs = rmsDbfs,
            peakDbfs = peakDbfs,
            gainApplied = gain,
            isTooShort = isTooShort,
            isSilent = isSilent
        )
    }

    /**
     * Wraps raw 16-bit mono PCM bytes in a 44-byte standard RIFF WAV header.
     */
    fun pcmToWav(pcmData: ByteArray, sampleRate: Int = 16000, channels: Int = 1, bitsPerSample: Int = 16): ByteArray {
        val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
        val alignedLen = (pcmData.size / (channels * bytesPerSample)) * (channels * bytesPerSample)
        val totalDataLen = alignedLen + 36
        val byteRate = sampleRate * channels * bytesPerSample

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte()
        header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0 // Subchunk1Size
        header[20] = 1; header[21] = 0 // AudioFormat (1 = PCM)
        header[22] = channels.toByte(); header[23] = 0
        header[24] = (sampleRate and 0xff).toByte()
        header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte()
        header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = (channels * bytesPerSample).toByte(); header[33] = 0
        header[34] = bitsPerSample.toByte(); header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (alignedLen and 0xff).toByte()
        header[41] = ((alignedLen shr 8) and 0xff).toByte()
        header[42] = ((alignedLen shr 16) and 0xff).toByte()
        header[43] = ((alignedLen shr 24) and 0xff).toByte()

        val output = ByteArrayOutputStream(header.size + alignedLen)
        output.write(header)
        output.write(pcmData, 0, alignedLen)
        return output.toByteArray()
    }
}


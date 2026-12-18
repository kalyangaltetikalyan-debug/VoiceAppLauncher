package com.example.voiceassistant

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

sealed interface GeminiResult {
    data class Found(val app: InstalledApp) : GeminiResult
    data object NotFound : GeminiResult
    data class Error(val cause: Throwable) : GeminiResult
}

/**
 * Sends the spoken text + installed apps list to Gemini 2.5 Flash and gets back
 * {"packageName": "...", "appName": "..."}. The returned package is always validated
 * against the real installed list, so a hallucinated package can never be launched.
 */
class GeminiAssistantHelper(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
) {

    suspend fun resolveApp(
        apiKey: String,
        spokenText: String,
        alternatives: List<String>,
        apps: List<InstalledApp>
    ): GeminiResult = withContext(Dispatchers.IO) {
        try {
            val payload = buildPayload(spokenText, alternatives, apps)
            val request = Request.Builder()
                .url(ENDPOINT)
                .header("x-goog-api-key", apiKey) // key in header, not URL (keeps it out of logs)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    parse(raw, apps)
                } else {
                    GeminiResult.Error(IOException("Gemini HTTP ${response.code}: ${extractError(raw)}"))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Gemini request failed", e)
            GeminiResult.Error(e)
        }
    }

    private fun buildPayload(spoken: String, alts: List<String>, apps: List<InstalledApp>): JSONObject {
        val appList = apps.joinToString("\n") { "${it.name} | ${it.packageName}" }
        val altText = alts.filter { it != spoken }.take(3)
            .takeIf { it.isNotEmpty() }
            ?.joinToString(prefix = "Alternative transcriptions: ", separator = " ; ")
            .orEmpty()

        val userPrompt = """
            Spoken command (speech-to-text, may contain errors): "$spoken"
            $altText

            Installed apps (AppName | packageName):
            $appList
        """.trimIndent()

        val schema = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties", JSONObject()
                    .put("packageName", JSONObject().put("type", "STRING"))
                    .put("appName", JSONObject().put("type", "STRING"))
            )
            .put("required", JSONArray().put("packageName").put("appName"))

        return JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT)))
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                )
            )
            .put(
                "generationConfig", JSONObject()
                    .put("temperature", 0)
                    .put("responseMimeType", "application/json")
                    .put("responseSchema", schema)
                    .put("thinkingConfig", JSONObject().put("thinkingBudget", 0)) // fastest response
            )
    }

    private fun parse(raw: String, apps: List<InstalledApp>): GeminiResult {
        val text = JSONObject(raw)
            .optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
            ?.optJSONObject(0)?.optString("text")
            ?.replace("```json", "")?.replace("```", "")?.trim()
            ?: return GeminiResult.Error(IOException("Empty Gemini response"))

        val obj = JSONObject(text)
        val pkg = obj.optString("packageName").trim()
        if (pkg.isEmpty()) return GeminiResult.NotFound

        val match = apps.firstOrNull { it.packageName == pkg }
        return if (match != null) GeminiResult.Found(match) else GeminiResult.NotFound
    }

    private fun extractError(raw: String): String =
        runCatching { JSONObject(raw).getJSONObject("error").getString("message") }
            .getOrDefault(raw.take(200))

    private companion object {
        const val TAG = "GeminiHelper"
        const val ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        val SYSTEM_PROMPT = """
            You are the intent-matching engine of a voice assistant that opens apps on an Android phone.
            The user speaks English, Telugu, or Tenglish (Telugu in English letters). Examples:
            "Open WhatsApp", "YouTube open chey", "Camera open cheyi", "వాట్సాప్ ఓపెన్ చేయి".
            Words like open/launch/start/chey/cheyi/cheyyi/ఓపెన్/చేయి are commands, not part of the app name.
            Speech recognition is imperfect, so tolerate mispronunciations and phonetic spellings
            (e.g. "watsapp" = WhatsApp, "utube" = YouTube).

            Pick the ONE app from the provided installed-apps list that the user wants to open.
            Respond ONLY with JSON: {"packageName": "<exact packageName from the list>", "appName": "<its name>"}.
            The packageName MUST be copied exactly from the list. If no installed app plausibly matches,
            or the request is not about opening an app, return {"packageName": "", "appName": ""}.
        """.trimIndent()
    }
}

package com.example.voiceassistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.util.Log

data class InstalledApp(val name: String, val packageName: String)

/**
 * Discovers launchable apps, launches them, and provides an offline fuzzy matcher
 * that understands English, Tenglish filler words ("open chey", "cheyi") and
 * common Telugu-script app names.
 */
class AppScanner(private val context: Context) {

    private val pm: PackageManager = context.packageManager

    /** Returns every app that has a launcher icon (name -> packageName), sorted by name. */
    fun scan(): List<InstalledApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolved
            .asSequence()
            .map { InstalledApp(it.loadLabel(pm).toString().trim(), it.activityInfo.packageName) }
            .filter { it.name.isNotEmpty() && it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.name.lowercase() }
            .toList()
    }

    /** Launches the app; returns false if it has no launch intent or start fails. */
    fun launch(packageName: String): Boolean {
        val intent = pm.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch $packageName", e)
            false
        }
    }

    /**
     * Offline fallback. [transcripts] may contain several recognizer alternatives;
     * the best-scoring app across all of them wins (null if below the threshold).
     */
    fun fuzzyMatch(transcripts: List<String>, apps: List<InstalledApp>): InstalledApp? {
        var best: InstalledApp? = null
        var bestScore = 0.0
        for (text in transcripts) {
            val tokens = tokenize(text)
            if (tokens.isEmpty()) continue
            for (app in apps) {
                val s = score(tokens, app)
                if (s > bestScore || (s == bestScore && best != null && app.name.length < best.name.length)) {
                    bestScore = s
                    best = app
                }
            }
        }
        Log.d(TAG, "Fuzzy best=${best?.name} score=$bestScore")
        return if (bestScore >= MATCH_THRESHOLD) best else null
    }

    // ---------- internals ----------

    private fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}\\p{M}]+"))
            .filter { it.isNotBlank() }
            .map { ALIASES[it] ?: it }
            .filterNot { isFiller(it) }

    private fun isFiller(token: String): Boolean =
        token in FILLERS || token.startsWith("chey") || token.startsWith("chei") ||
            token.startsWith("chesi") || token.startsWith("తెరు") || token.startsWith("తెర")

    private fun score(tokens: List<String>, app: InstalledApp): Double {
        val name = app.name.lowercase().filter { it.isLetterOrDigit() }
        if (name.isEmpty()) return 0.0
        val phrase = tokens.joinToString("")
        var best = similarity(phrase, name)

        if (phrase == name) return 1.0
        if (phrase.length >= 3 && name.contains(phrase)) best = maxOf(best, 0.88)
        if (name.length >= 3 && phrase.contains(name)) best = maxOf(best, 0.85)
        if (phrase.length >= 4 && app.packageName.lowercase().contains(phrase)) best = maxOf(best, 0.8)

        for (tok in tokens) {
            if (tok == name) best = maxOf(best, 0.97)
            else if (tok.length >= 3) best = maxOf(best, similarity(tok, name))
        }
        return best
    }

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val d = levenshtein(a, b)
        return 1.0 - d.toDouble() / maxOf(a.length, b.length)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private companion object {
        const val TAG = "AppScanner"
        const val MATCH_THRESHOLD = 0.65

        val FILLERS = setOf(
            "open", "launch", "start", "run", "please", "plz", "app", "the", "hey", "ok", "okay",
            "assistant", "can", "you", "me", "to", "naku", "nenu", "oka", "once", "ra", "ani", "kontha",
            "ఓపెన్", "చేయి", "చెయ్యి", "చేయండి", "చెయ్యండి", "తెరవండి", "తెరువు", "తెరవు",
            "యాప్", "ప్లీజ్", "నాకు", "ఒకసారి", "ఓపెన్చేయి"
        )

        /** Telugu-script spellings of popular app names -> Latin name. */
        val ALIASES = mapOf(
            "వాట్సాప్" to "whatsapp", "వాట్సప్" to "whatsapp", "యూట్యూబ్" to "youtube",
            "కెమెరా" to "camera", "కెమేరా" to "camera", "గూగుల్" to "google", "క్రోమ్" to "chrome",
            "జీమెయిల్" to "gmail", "జిమెయిల్" to "gmail", "ఫోన్" to "phone", "మెసేజెస్" to "messages",
            "గ్యాలరీ" to "gallery", "సెట్టింగ్స్" to "settings", "సెట్టింగ్స్‌" to "settings",
            "మ్యాప్స్" to "maps", "ఇన్స్టాగ్రామ్" to "instagram", "ఫేస్బుక్" to "facebook",
            "టెలిగ్రామ్" to "telegram", "స్పాటిఫై" to "spotify", "కాలిక్యులేటర్" to "calculator",
            "క్లాక్" to "clock", "కాంటాక్ట్స్" to "contacts", "ఫోటోలు" to "photos",
            "నెట్ఫ్లిక్స్" to "netflix", "ఫోన్పే" to "phonepe", "గూగుల్పే" to "gpay",
            "అమెజాన్" to "amazon", "ట్విట్టర్" to "twitter", "స్నాప్చాట్" to "snapchat",
            // common Tenglish/English mis-hearings
            "watsapp" to "whatsapp", "whatsup" to "whatsapp", "whatapp" to "whatsapp",
            "utube" to "youtube", "you" to "you"
        )
    }
}

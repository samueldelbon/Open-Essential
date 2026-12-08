package com.craft.capturespace.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Cloud AI credentials and choices, kept apart from the on-device settings.
 * Plain [SharedPreferences] by design: the person pastes their own API keys.
 *
 * [provider] is "auto" (try any provider that has a key), one of the provider ids,
 * or "local" (never call the cloud). With no keys the app falls back to the local engine.
 */
class CloudPrefs(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("cloud", Context.MODE_PRIVATE)

    data class Provider(
        val id: String,
        val label: String,
        val endpoint: String,
        val defaultModel: String,
    )

    var provider: String
        get() = prefs.getString(KEY_PROVIDER, AUTO)?.let { v ->
            if (v == AUTO || v == LOCAL || byId(v) != null) v else AUTO
        } ?: AUTO
        set(v) = prefs.edit().putString(KEY_PROVIDER, v).apply()

    fun key(p: Provider): String = prefs.getString("key_${p.id}", "") ?: ""

    fun setKey(p: Provider, value: String) =
        prefs.edit().putString("key_${p.id}", value.trim()).apply()

    /** The model to use: the person's own name when set, otherwise the provider's default. */
    fun model(p: Provider): String =
        prefs.getString("model_${p.id}", "")?.takeIf { it.isNotBlank() } ?: p.defaultModel

    fun setModel(p: Provider, value: String) =
        prefs.edit().putString("model_${p.id}", value.trim()).apply()

    fun hasKey(p: Provider): Boolean = key(p).isNotBlank()

    /** Last cloud result or HTTP error, e.g. "OK (Gemini)" or "Error Gemini HTTP 400: ...". */
    var lastStatus: String
        get() = prefs.getString(KEY_LAST_STATUS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LAST_STATUS, v).apply()

    /** Per-provider connection status; empty until checked. */
    var geminiStatus: String
        get() = prefs.getString("geminiStatus", "") ?: ""
        set(v) = prefs.edit().putString("geminiStatus", v).apply()

    var groqStatus: String
        get() = prefs.getString("groqStatus", "") ?: ""
        set(v) = prefs.edit().putString("groqStatus", v).apply()

    var openrouterStatus: String
        get() = prefs.getString("openrouterStatus", "") ?: ""
        set(v) = prefs.edit().putString("openrouterStatus", v).apply()

    fun status(p: Provider): String = when (p.id) {
        GEMINI.id -> geminiStatus
        GROQ.id -> groqStatus
        OPENROUTER.id -> openrouterStatus
        else -> ""
    }

    fun setStatus(p: Provider, value: String) = when (p.id) {
        GEMINI.id -> geminiStatus = value
        GROQ.id -> groqStatus = value
        OPENROUTER.id -> openrouterStatus = value
        else -> Unit
    }

    /**
     * Providers to try, in order. Empty when the cloud is off or no key is configured.
     * The chosen provider goes first; the rest with a key follow as fallbacks.
     */
    fun candidates(): List<Provider> {
        if (provider == LOCAL) return emptyList()
        val withKeys = PROVIDERS.filter { hasKey(it) }
        if (provider == AUTO) return withKeys
        val primary = byId(provider) ?: return withKeys
        return listOfNotNull(primary.takeIf { hasKey(it) }) + withKeys.filter { it.id != primary.id }
    }

    companion object {
        const val AUTO = "auto"
        const val LOCAL = "local"

        val GEMINI = Provider(
            id = "gemini",
            label = "Gemini",
            endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            defaultModel = "gemini-3.5-flash",
        )
        val GROQ = Provider(
            id = "groq",
            label = "Groq",
            endpoint = "https://api.groq.com/openai/v1/chat/completions",
            defaultModel = "meta-llama/llama-4-maverick-17b-128e-instruct",
        )
        val OPENROUTER = Provider(
            id = "openrouter",
            label = "OpenRouter",
            endpoint = "https://openrouter.ai/api/v1/chat/completions",
            defaultModel = "google/gemini-2.5-flash:free",
        )

        val PROVIDERS = listOf(GEMINI, GROQ, OPENROUTER)

        fun byId(id: String): Provider? = PROVIDERS.firstOrNull { it.id == id }

        private const val KEY_PROVIDER = "provider"
        private const val KEY_LAST_STATUS = "last_status"
    }
}

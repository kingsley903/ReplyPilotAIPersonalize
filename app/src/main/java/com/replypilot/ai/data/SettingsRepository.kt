package com.replypilot.ai.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.replypilot.ai.model.ContactProfile
import com.replypilot.ai.model.SupportedPlatform
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.replyPilotStore by preferencesDataStore(name = "replypilot_settings")

data class AppSettings(
    val masterEnabled: Boolean = false,
    val whatsappEnabled: Boolean = true,
    val whatsappBusinessEnabled: Boolean = true,
    val messengerEnabled: Boolean = true,
    val telegramEnabled: Boolean = true,
    val tiktokEnabled: Boolean = true,
    val whatsappGroupChatsEnabled: Boolean = true,
    val groupReplyMode: String = "ALL_MESSAGES",
    val groupTriggerKeyword: String = "",
    val apiBaseUrl: String = "https://openrouter.ai/api/v1/chat/completions",
    val apiKey: String = "",
    val modelName: String = "google/gemini-2.5-flash",
    val systemPrompt: String = "You are a helpful, natural, concise messaging assistant. Reply in the language and tone used by the sender. Do not claim to be the account owner or make commitments on their behalf. If a message requires sensitive judgment, ask the sender to wait for the account owner.",
    val replyDelayMs: Long = 2500L,
    val ignoredContactsCsv: String = "",
    val contactProfiles: List<ContactProfile> = emptyList(),
    val pendingReplies: List<PendingReply> = emptyList()
) {
    fun isPlatformEnabled(platform: SupportedPlatform): Boolean = when (platform) {
        SupportedPlatform.WHATSAPP -> whatsappEnabled
        SupportedPlatform.WHATSAPP_BUSINESS -> whatsappBusinessEnabled
        SupportedPlatform.MESSENGER -> messengerEnabled
        SupportedPlatform.TELEGRAM -> telegramEnabled
        SupportedPlatform.TIKTOK -> tiktokEnabled
    }
}

data class PendingReply(
    val id: String,
    val packageName: String,
    val notificationId: Int,
    val threadKey: String,
    val platformKey: String,
    val senderName: String,
    val incomingText: String,
    val contextLabel: String,
    val isGroup: Boolean,
    val timestampMs: Long,
    val attemptCount: Int = 0,
    val lastError: String? = null
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val master = booleanPreferencesKey("masterEnabled")
        val whatsapp = booleanPreferencesKey("whatsappEnabled")
        val business = booleanPreferencesKey("whatsappBusinessEnabled")
        val messenger = booleanPreferencesKey("messengerEnabled")
        val telegram = booleanPreferencesKey("telegramEnabled")
        val tiktok = booleanPreferencesKey("tiktokEnabled")
        val groups = booleanPreferencesKey("whatsappGroupChatsEnabled")
        val groupMode = stringPreferencesKey("groupReplyMode")
        val keyword = stringPreferencesKey("groupTriggerKeyword")
        val baseUrl = stringPreferencesKey("apiBaseUrl")
        val apiKey = stringPreferencesKey("apiKey")
        val model = stringPreferencesKey("modelName")
        val prompt = stringPreferencesKey("systemPrompt")
        val delay = longPreferencesKey("replyDelayMs")
        val ignored = stringPreferencesKey("ignoredContactsCsv")
        val contactProfiles = stringPreferencesKey("contactProfilesJson")
        val pendingReplies = stringPreferencesKey("pendingRepliesJson")
    }

    val settings: Flow<AppSettings> = context.replyPilotStore.data.map { p ->
        AppSettings(
            masterEnabled = p[Keys.master] ?: false,
            whatsappEnabled = p[Keys.whatsapp] ?: true,
            whatsappBusinessEnabled = p[Keys.business] ?: true,
            messengerEnabled = p[Keys.messenger] ?: true,
            telegramEnabled = p[Keys.telegram] ?: true,
            tiktokEnabled = p[Keys.tiktok] ?: true,
            whatsappGroupChatsEnabled = p[Keys.groups] ?: true,
            groupReplyMode = p[Keys.groupMode] ?: "ALL_MESSAGES",
            groupTriggerKeyword = p[Keys.keyword] ?: "",
            apiBaseUrl = p[Keys.baseUrl] ?: "https://openrouter.ai/api/v1/chat/completions",
            apiKey = p[Keys.apiKey] ?: "",
            modelName = p[Keys.model] ?: "google/gemini-2.5-flash",
            systemPrompt = p[Keys.prompt] ?: AppSettings().systemPrompt,
            replyDelayMs = p[Keys.delay] ?: 2500L,
            ignoredContactsCsv = p[Keys.ignored] ?: "",
            contactProfiles = decodeProfiles(p[Keys.contactProfiles] ?: "[]"),
            pendingReplies = decodePendingReplies(p[Keys.pendingReplies] ?: "[]")
        )
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.replyPilotStore.edit { prefs ->
            val old = AppSettings(
                masterEnabled = prefs[Keys.master] ?: false,
                whatsappEnabled = prefs[Keys.whatsapp] ?: true,
                whatsappBusinessEnabled = prefs[Keys.business] ?: true,
                messengerEnabled = prefs[Keys.messenger] ?: true,
                telegramEnabled = prefs[Keys.telegram] ?: true,
                tiktokEnabled = prefs[Keys.tiktok] ?: true,
                whatsappGroupChatsEnabled = prefs[Keys.groups] ?: true,
                groupReplyMode = prefs[Keys.groupMode] ?: "ALL_MESSAGES",
                groupTriggerKeyword = prefs[Keys.keyword] ?: "",
                apiBaseUrl = prefs[Keys.baseUrl] ?: "https://openrouter.ai/api/v1/chat/completions",
                apiKey = prefs[Keys.apiKey] ?: "",
                modelName = prefs[Keys.model] ?: "google/gemini-2.5-flash",
                systemPrompt = prefs[Keys.prompt] ?: AppSettings().systemPrompt,
                replyDelayMs = prefs[Keys.delay] ?: 2500L,
                ignoredContactsCsv = prefs[Keys.ignored] ?: "",
                contactProfiles = decodeProfiles(prefs[Keys.contactProfiles] ?: "[]"),
                pendingReplies = decodePendingReplies(prefs[Keys.pendingReplies] ?: "[]")
            )
            val s = transform(old)
            prefs[Keys.master] = s.masterEnabled
            prefs[Keys.whatsapp] = s.whatsappEnabled
            prefs[Keys.business] = s.whatsappBusinessEnabled
            prefs[Keys.messenger] = s.messengerEnabled
            prefs[Keys.telegram] = s.telegramEnabled
            prefs[Keys.tiktok] = s.tiktokEnabled
            prefs[Keys.groups] = s.whatsappGroupChatsEnabled
            prefs[Keys.groupMode] = s.groupReplyMode
            prefs[Keys.keyword] = s.groupTriggerKeyword
            prefs[Keys.baseUrl] = s.apiBaseUrl
            prefs[Keys.apiKey] = s.apiKey
            prefs[Keys.model] = s.modelName
            prefs[Keys.prompt] = s.systemPrompt
            prefs[Keys.delay] = s.replyDelayMs
            prefs[Keys.ignored] = s.ignoredContactsCsv
            prefs[Keys.contactProfiles] = encodeProfiles(s.contactProfiles)
            prefs[Keys.pendingReplies] = encodePendingReplies(s.pendingReplies)
        }
    }
}

private fun encodeProfiles(profiles: List<ContactProfile>): String {
    val array = JSONArray()
    profiles.forEach { profile ->
        array.put(JSONObject().put("id", profile.id)
            .put("contactName", profile.contactName)
            .put("platformKey", profile.platformKey)
            .put("tone", profile.tone)
            .put("instructions", profile.instructions)
            .put("enabled", profile.enabled))
    }
    return array.toString()
}

private fun decodeProfiles(raw: String): List<ContactProfile> = runCatching {
    val array = JSONArray(raw)
    (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        val name = item.optString("contactName").trim()
        val instructions = item.optString("instructions").trim()
        if (name.isBlank() || instructions.isBlank()) return@mapNotNull null
        ContactProfile(
            id = item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            contactName = name,
            platformKey = item.optString("platformKey", "ALL"),
            tone = item.optString("tone", "Natural"),
            instructions = instructions,
            enabled = item.optBoolean("enabled", true)
        )
    }
}.getOrDefault(emptyList())

private fun encodePendingReplies(replies: List<PendingReply>): String {
    val array = JSONArray()
    replies.forEach { r ->
        array.put(JSONObject().put("id", r.id)
            .put("packageName", r.packageName)
            .put("notificationId", r.notificationId)
            .put("threadKey", r.threadKey)
            .put("platformKey", r.platformKey)
            .put("senderName", r.senderName)
            .put("incomingText", r.incomingText)
            .put("contextLabel", r.contextLabel)
            .put("isGroup", r.isGroup)
            .put("timestampMs", r.timestampMs)
            .put("attemptCount", r.attemptCount)
            .put("lastError", r.lastError))
    }
    return array.toString()
}

private fun decodePendingReplies(raw: String): List<PendingReply> = runCatching {
    val array = JSONArray(raw)
    (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        PendingReply(
            id = item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            packageName = item.optString("packageName"),
            notificationId = item.optInt("notificationId", 0),
            threadKey = item.optString("threadKey"),
            platformKey = item.optString("platformKey", "ALL"),
            senderName = item.optString("senderName"),
            incomingText = item.optString("incomingText"),
            contextLabel = item.optString("contextLabel"),
            isGroup = item.optBoolean("isGroup", false),
            timestampMs = item.optLong("timestampMs", System.currentTimeMillis()),
            attemptCount = item.optInt("attemptCount", 0),
            lastError = item.optString("lastError").ifBlank { null }
        )
    }
}.getOrDefault(emptyList())

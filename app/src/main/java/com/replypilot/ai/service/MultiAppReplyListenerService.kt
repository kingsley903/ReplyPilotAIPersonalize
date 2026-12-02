package com.replypilot.ai.service

import android.app.Notification
import android.app.Notification.Action
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.replypilot.ai.data.AppSettings
import com.replypilot.ai.data.SettingsRepository
import com.replypilot.ai.model.SupportedPlatform
import com.replypilot.ai.network.AiReplyClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale

object ActivityFeed {
    private val lock = Any()
    private val entries = ArrayDeque<String>()
    @Volatile var listener: ((List<String>) -> Unit)? = null
    fun add(message: String) {
        val snapshot = synchronized(lock) {
            entries.addFirst("[${SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())}] $message")
            while (entries.size > 100) entries.removeLast()
            entries.toList()
        }
        listener?.invoke(snapshot)
    }
    fun snapshot(): List<String> = synchronized(lock) { entries.toList() }
}

class MultiAppReplyListenerService : NotificationListenerService() {
    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(serviceJob + Dispatchers.IO)
    private lateinit var settingsRepository: SettingsRepository
    private val aiClient = AiReplyClient()
    private val dedupe = LinkedHashMap<String, Long>()
    private val threadCooldown = mutableMapOf<String, Long>()
    private val guard = Any()

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(applicationContext)
    }

    override fun onDestroy() {
        serviceJob.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!::settingsRepository.isInitialized) return
        scope.launch {
            try {
                processNotification(sbn)
            } catch (e: Exception) {
                ActivityFeed.add("Service error: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun processNotification(sbn: StatusBarNotification) {
        val platform = SupportedPlatform.fromPackage(sbn.packageName) ?: return
        val settings = settingsRepository.settings.first()
        if (!settings.masterEnabled || !settings.isPlatformEnabled(platform)) return
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        val replyAction = notification.actions?.firstOrNull { action ->
            !action.remoteInputs.isNullOrEmpty() && action.actionIntent != null
        } ?: return
        val remoteInputs = replyAction.remoteInputs ?: return
        if (remoteInputs.isEmpty()) return
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() || text.isBlank()) return

        val titleHasGroupPattern = title.contains(": ")
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) || titleHasGroupPattern
        // MessagingStyle can expose the actual author separately from the conversation title.
        val messagingStyleSender = runCatching {
            Notification.MessagingStyle.Message.getMessagesFromBundleArray(
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            )?.lastOrNull()?.sender?.toString()?.trim().orEmpty()
        }.getOrDefault("")
        val groupName = if (titleHasGroupPattern) title.substringBefore(": ").trim() else title
        val senderName = when {
            titleHasGroupPattern -> title.substringAfter(": ").trim()
            messagingStyleSender.isNotBlank() -> messagingStyleSender
            else -> title
        }
        if (isGroup && (platform == SupportedPlatform.WHATSAPP || platform == SupportedPlatform.WHATSAPP_BUSINESS)) {
            if (!settings.whatsappGroupChatsEnabled) return
            if (settings.groupReplyMode == "ONLY_WHEN_MENTIONED") {
                val keyword = settings.groupTriggerKeyword.trim()
                if (keyword.isNotBlank() && !text.contains(keyword, ignoreCase = true)) return
                if (keyword.isBlank() && !text.contains('@')) return
            }
        }
        val ignored = settings.ignoredContactsCsv.split(',').map { it.trim() }.filter { it.isNotBlank() }
        if (ignored.any { title.contains(it, true) || text.contains(it, true) }) return

        val dedupeKey = "${sbn.packageName}|$title|$text"
        val now = System.currentTimeMillis()
        val threadKey = if (isGroup) "${platform.name}_$groupName" else "${platform.name}_$title"
        synchronized(guard) {
            val iterator = dedupe.entries.iterator()
            while (iterator.hasNext()) if (now - iterator.next().value > 30_000L) iterator.remove()
            if (dedupe.containsKey(dedupeKey)) return
            val last = threadCooldown[threadKey] ?: 0L
            if (now - last < 4_000L) return
            dedupe[dedupeKey] = now
            threadCooldown[threadKey] = now
            while (dedupe.size > 300) dedupe.remove(dedupe.entries.first().key)
        }
        val contextLabel = if (isGroup) "Group: $groupName | Sender: $senderName" else senderName
        // Prefer a platform-specific profile over an all-platform profile for the same sender.
        val contactProfile = settings.contactProfiles.firstOrNull {
            it.platformKey == platform.name && it.matches(senderName, platform)
        } ?: settings.contactProfiles.firstOrNull {
            it.platformKey == "ALL" && it.matches(senderName, platform)
        }
        val profileLabel = contactProfile?.let { " · profile: ${it.contactName} (${it.tone})" }.orEmpty()
        ActivityFeed.add("${platform.displayName} · $contextLabel$profileLabel → $text · generating reply")
        val result = aiClient.generateReply(
            settings, threadKey, platform, isGroup, contextLabel, text, senderName, contactProfile
        )
        val reply = result.getOrElse { error ->
            ActivityFeed.add("${platform.displayName} · $contextLabel · AI error: ${error.message}")
            return
        }
        delay(settings.replyDelayMs.coerceIn(0L, 60_000L))
        try {
            val intent = Intent()
            val bundle = Bundle().apply { putCharSequence(remoteInputs[0].resultKey, reply) }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            replyAction.actionIntent.send(this, 0, intent)
            ActivityFeed.add("${platform.displayName} · $contextLabel → $text → Sent: $reply")
        } catch (e: PendingIntent.CanceledException) {
            ActivityFeed.add("${platform.displayName} · Reply action expired: ${e.message}")
        } catch (e: Exception) {
            ActivityFeed.add("${platform.displayName} · Reply failed: ${e.message}")
        }
    }
}

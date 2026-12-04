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
import com.replypilot.ai.data.PendingReply
import com.replypilot.ai.data.SettingsRepository
import com.replypilot.ai.model.SupportedPlatform
import com.replypilot.ai.network.AiReplyClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.text.SimpleDateFormat
import java.util.Date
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
    private val guard = Any()

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(applicationContext)
        // Start background retry loop for pending replies
        scope.launch {
            processPendingRepliesLoop()
        }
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

    /**
     * Background loop that retries pending replies every 60 seconds.
     * Failed messages (rate limit, OpenRouter errors, network) stay queued
     * until they succeed or the user changes API settings.
     */
    private suspend fun processPendingRepliesLoop() {
        while (scope.isActive) {
            try {
                processPendingReplies()
            } catch (e: Exception) {
                ActivityFeed.add("Retry loop error: ${e.message ?: e.javaClass.simpleName}")
            }
            delay(60_000L) // retry every 60 seconds
        }
    }

    private suspend fun processPendingReplies() {
        val settings = settingsRepository.settings.first()
        if (!settings.masterEnabled || settings.pendingReplies.isEmpty()) return

        val toRetry = settings.pendingReplies.filter { it.attemptCount < 5 }
        if (toRetry.isEmpty()) return

        for (pending in toRetry) {
            if (!scope.isActive) break
            val platform = SupportedPlatform.entries.firstOrNull { it.name == pending.platformKey }
                ?: continue
            if (!settings.isPlatformEnabled(platform)) continue

            // Drop queued replies that are self messages or ignored contacts.
            if (isSelfMessage(pending.senderName) || isSelfMessage(pending.contextLabel) ||
                isIgnored(pending.senderName, settings.ignoredContactsCsv)
            ) {
                removePendingReply(pending.id)
                continue
            }

            ActivityFeed.add("RETRY · ${platform.displayName} · ${pending.senderName} → ${pending.incomingText} (attempt ${pending.attemptCount + 1})")

            val result = aiClient.generateReply(
                settings,
                pending.threadKey,
                platform,
                pending.isGroup,
                pending.contextLabel,
                pending.incomingText,
                pending.senderName,
                null
            )

            if (result.isFailure) {
                val error = result.exceptionOrNull()?.message ?: result.exceptionOrNull()?.javaClass?.simpleName ?: "Unknown error"
                ActivityFeed.add("RETRY FAILED · ${platform.displayName} · ${pending.senderName} · $error")
                updatePendingAfterFailure(pending, error)
                continue
            }

            val reply = result.getOrElse { "no reply" }
            val sbn = getNotification(pending.notificationId)
            val notification = sbn?.notification
            if (notification == null) {
                ActivityFeed.add("RETRY OK but notification gone · ${pending.senderName}")
                removePendingReply(pending.id)
                continue
            }
            sendReplyViaNotification(notification, reply, pending.senderName, platform, pending.contextLabel)
            ActivityFeed.add("RETRY SENT · ${platform.displayName} · ${pending.senderName} → $reply")
            removePendingReply(pending.id)
            delay(settings.replyDelayMs.coerceIn(0L, 60_000L))
        }
    }

    private suspend fun updatePendingAfterFailure(pending: PendingReply, error: String) {
        settingsRepository.update { current ->
            val updated = current.pendingReplies.map {
                if (it.id == pending.id) it.copy(attemptCount = it.attemptCount + 1, lastError = error) else it
            }
            current.copy(pendingReplies = updated)
        }
    }

    private suspend fun removePendingReply(id: String) {
        settingsRepository.update { current ->
            current.copy(pendingReplies = current.pendingReplies.filter { it.id != id })
        }
    }

    private suspend fun processNotification(sbn: StatusBarNotification) {
        val platform = SupportedPlatform.fromPackage(sbn.packageName) ?: return
        val settings = settingsRepository.settings.first()
        if (!settings.masterEnabled || !settings.isPlatformEnabled(platform)) return
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        // Extract reply action from this notification
        val replyAction = notification.actions?.firstOrNull { action ->
            !action.remoteInputs.isNullOrEmpty() && action.actionIntent != null
        }
        val remoteInputs = replyAction?.remoteInputs ?: return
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

        // Skip the account owner's own messages. WhatsApp marks them with a "(you)" suffix
        // in the notification title/sender (e.g. "Kingsley (you)"). The name before "(you)"
        // is dynamic, so match on the marker itself rather than a fixed name.
        if (isSelfMessage(title) || isSelfMessage(senderName)) {
            ActivityFeed.add("${platform.displayName} · skipped self message · $title")
            return
        }

        // Enforce the user's ignored contacts/groups list. Entries are matched
        // case-insensitively against the sender/title, and also as a substring so a
        // token like "you" matches "Kingsley (you)".
        if (isIgnored(senderName, settings.ignoredContactsCsv) || isIgnored(title, settings.ignoredContactsCsv)) {
            ActivityFeed.add("${platform.displayName} · skipped ignored contact · $title")
            return
        }

        // WhatsApp group chat handling
        if (isGroup && (platform == SupportedPlatform.WHATSAPP || platform == SupportedPlatform.WHATSAPP_BUSINESS)) {
            if (!settings.whatsappGroupChatsEnabled) return
            if (settings.groupReplyMode == "ONLY_WHEN_MENTIONED") {
                val keyword = settings.groupTriggerKeyword.trim()
                if (keyword.isNotBlank() && !text.contains(keyword, ignoreCase = true)) return
                if (keyword.isBlank() && !text.contains('@')) return
            }
        }

        val contextLabel = if (isGroup) "Group: $groupName | Sender: $senderName" else senderName

        // Prefer platform-specific profile over all-platform profile
        val contactProfile = settings.contactProfiles.firstOrNull {
            it.platformKey == platform.name && it.matches(senderName, platform)
        } ?: settings.contactProfiles.firstOrNull {
            it.platformKey == "ALL" && it.matches(senderName, platform)
        }
        val profileLabel = contactProfile?.let { " · profile: ${it.contactName} (${it.tone})" }.orEmpty()
        ActivityFeed.add("${platform.displayName} · $contextLabel$profileLabel → $text · generating reply")

        // NO dedupe, NO cooldown, NO ignored-text filtering — every message gets a reply attempt
        val threadKey = if (isGroup) "${platform.name}_$groupName" else "${platform.name}_$title"

        val result = aiClient.generateReply(
            settings, threadKey, platform, isGroup, contextLabel, text, senderName, contactProfile
        )

        val reply = result.getOrElse { error ->
            ActivityFeed.add("${platform.displayName} · $contextLabel · AI error: ${error.message}")
            // Save to pending queue for retry when error clears
            savePendingReply(
                packageName = sbn.packageName,
                notificationId = sbn.id,
                threadKey = threadKey,
                platformKey = platform.name,
                senderName = senderName,
                incomingText = text,
                contextLabel = contextLabel,
                isGroup = isGroup,
                errorMessage = error.message ?: error.javaClass.simpleName
            )
            return
        }

        delay(settings.replyDelayMs.coerceIn(0L, 60_000L))
        try {
            sendReplyViaNotification(notification, reply, senderName, platform, contextLabel)
            ActivityFeed.add("${platform.displayName} · $contextLabel → $text → Sent: $reply")
        } catch (e: PendingIntent.CanceledException) {
            ActivityFeed.add("${platform.displayName} · Reply action expired: ${e.message}")
            // Save for retry - the notification may still be active
            savePendingReply(
                packageName = sbn.packageName,
                notificationId = sbn.id,
                threadKey = threadKey,
                platformKey = platform.name,
                senderName = senderName,
                incomingText = text,
                contextLabel = contextLabel,
                isGroup = isGroup,
                errorMessage = "PendingIntent.CanceledException"
            )
        } catch (e: Exception) {
            ActivityFeed.add("${platform.displayName} · Reply failed: ${e.message}")
            savePendingReply(
                packageName = sbn.packageName,
                notificationId = sbn.id,
                threadKey = threadKey,
                platformKey = platform.name,
                senderName = senderName,
                incomingText = text,
                contextLabel = contextLabel,
                isGroup = isGroup,
                errorMessage = e.message ?: e.javaClass.simpleName
            )
        }
    }

    private suspend fun savePendingReply(
        packageName: String,
        notificationId: Int,
        threadKey: String,
        platformKey: String,
        senderName: String,
        incomingText: String,
        contextLabel: String,
        isGroup: Boolean,
        errorMessage: String
    ) {
        settingsRepository.update { current ->
            // Remove any existing pending for same notification+text to avoid duplicates
            val withoutExisting = current.pendingReplies.filterNot {
                it.notificationId == notificationId && it.incomingText == incomingText
            }
            val pending = PendingReply(
                id = java.util.UUID.randomUUID().toString(),
                packageName = packageName,
                notificationId = notificationId,
                threadKey = threadKey,
                platformKey = platformKey,
                senderName = senderName,
                incomingText = incomingText,
                contextLabel = contextLabel,
                isGroup = isGroup,
                timestampMs = System.currentTimeMillis(),
                attemptCount = 0,
                lastError = errorMessage
            )
            current.copy(pendingReplies = withoutExisting + pending)
        }
    }

    private suspend fun sendReplyViaNotification(
        notification: Notification,
        reply: String,
        senderName: String,
        platform: SupportedPlatform,
        contextLabel: String
    ) {
        val replyAction = notification.actions?.firstOrNull { action ->
            !action.remoteInputs.isNullOrEmpty() && action.actionIntent != null
        } ?: throw IllegalStateException("No reply action")
        val remoteInputs = replyAction.remoteInputs ?: throw IllegalStateException("No remote inputs")

        val intent = Intent()
        val bundle = Bundle().apply { putCharSequence(remoteInputs[0].resultKey, reply) }
        RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
        replyAction.actionIntent.send(this, 0, intent)
    }

    private fun getNotification(notificationId: Int): StatusBarNotification? {
        // Best effort: active notifications may not be retrievable after process restart
        return getActiveNotifications().firstOrNull { it.id == notificationId }
    }

    /** True when a notification title/sender marks the account owner's own message. */
    private fun isSelfMessage(value: String): Boolean {
        val normalized = value.trim().lowercase(Locale.getDefault())
        return normalized.contains("(you)") || normalized.contains("(me)")
    }

    /** True when [value] matches any entry in the comma-separated ignore list. */
    private fun isIgnored(value: String, csv: String): Boolean {
        val target = value.trim().lowercase(Locale.getDefault())
        if (target.isBlank()) return false
        return csv.split(',')
            .map { it.trim().lowercase(Locale.getDefault()) }
            .filter { it.isNotBlank() }
            .any { token -> target == token || target.contains(token) }
    }
}

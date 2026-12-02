package com.replypilot.ai.model

enum class SupportedPlatform(
    val displayName: String,
    val packages: Set<String>,
    val settingKey: String
) {
    WHATSAPP("WhatsApp", setOf("com.whatsapp"), "whatsappEnabled"),
    WHATSAPP_BUSINESS("WhatsApp Business", setOf("com.whatsapp.w4b"), "whatsappBusinessEnabled"),
    MESSENGER("Messenger", setOf("com.facebook.orca"), "messengerEnabled"),
    TELEGRAM("Telegram", setOf("org.telegram.messenger", "org.telegram.messenger.web"), "telegramEnabled"),
    TIKTOK("TikTok", setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"), "tiktokEnabled");

    companion object {
        fun fromPackage(packageName: String): SupportedPlatform? = entries.firstOrNull { packageName in it.packages }
    }
}

package com.replypilot.ai.model

/** A user-authored set of reply instructions for one contact on one or all platforms. */
data class ContactProfile(
    val id: String,
    val contactName: String,
    /** "ALL" or a SupportedPlatform.name value. */
    val platformKey: String = "ALL",
    val tone: String = "Natural",
    val instructions: String,
    val enabled: Boolean = true
) {
    fun matches(sender: String, platform: SupportedPlatform): Boolean {
        if (!enabled || normalize(contactName) != normalize(sender)) return false
        return platformKey == "ALL" || platformKey == platform.name
    }

    companion object {
        private fun normalize(value: String): String = value.trim()
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }
}

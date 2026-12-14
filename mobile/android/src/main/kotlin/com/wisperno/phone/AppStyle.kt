package com.wisperno.phone

/** Same idea as Wisperno Pro's per-app style: chat apps get chat-style text, code apps stay literal. */
object AppStyle {
    private val chat = listOf(
        "whatsapp", "telegram", "org.thoughtcrime.securesms", "signal", "android.apps.messaging", "samsung.android.messaging",
        "instagram", "facebook.orca", "discord", "slack", "snapchat", "com.twitter", "com.x.", "teams", "viber", "line.android",
    )
    private val code = listOf("termux", "github", "acode", "codeeditor", "spck", "jetbrains", "replit", "vscode")

    fun forPackage(pkg: String?): String {
        val p = (pkg ?: "").lowercase()
        return when {
            p.isEmpty() -> "default"
            code.any { p.contains(it) } -> "code"
            chat.any { p.contains(it) } -> "messaging"
            else -> "default"
        }
    }
}

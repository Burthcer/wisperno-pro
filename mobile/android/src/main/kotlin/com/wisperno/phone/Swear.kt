package com.wisperno.phone

/**
 * The swearing setting, for text the phone made itself (the offline recogniser). Text from the laptop is
 * handled there, by the same setting sent along with the recording. "keep" leaves everything as said.
 */
object Swear {
    private val words = Regex(
        "\\b(?:f+u+c+k\\w*|motherf\\w+|sh[i1]+t\\w*|bullshit|bitch\\w*|bastard\\w*|asshole\\w*|dickhead\\w*|cunt\\w*|piss\\w*|damn\\w*|crap\\w*)\\b",
        RegexOption.IGNORE_CASE)

    fun apply(text: String, how: String): String = when (how) {
        "mask" -> words.replace(text) { it.value.take(1) + "*".repeat(it.value.length - 1) }
        "soften", "remove" -> words.replace(text, "").replace(Regex("[ \\t]{2,}"), " ").replace(Regex("\\s+([,.!?])"), "$1").trim()
            .let { if (it.isEmpty()) it else it.replaceFirstChar { c -> c.uppercase() } }
        else -> text
    }
}

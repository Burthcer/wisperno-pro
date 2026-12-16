package com.wisperno.phone

/**
 * The swearing setting, for text the phone made itself (the offline recogniser). Text from the laptop is
 * handled there, by the same setting sent along with the recording. "keep" leaves everything as said.
 */
object Swear {
    private val words = Regex(
        "\\b(?:f+u+c+k\\w*|motherf\\w+|sh[i1]+t\\w*|bullshit|bitch\\w*|bastard\\w*|asshole\\w*|dickhead\\w*|cunt\\w*|piss\\w*|(?:god)?damn\\w*|crap\\w*)\\b",
        RegexOption.IGNORE_CASE)

    private val question = Regex("\\b(what|who|where|why|how)\\s+the\\s+(?:\\w+\\s+){0,2}?(?:fuck\\w*|hell|shit)\\b", RegexOption.IGNORE_CASE)
    private val shutUp = Regex("\\b(shut|get|go|come|stay)\\s+the\\s+(?:fuck|hell)\\s+(up|out|off|away|back)\\b", RegexOption.IGNORE_CASE)
    private val dontCare = Regex("\\b(don'?t|do not|doesn'?t|didn'?t)\\s+give\\s+a\\s+(?:fuck|shit|damn|crap)\\b", RegexOption.IGNORE_CASE)

    fun apply(text: String, how: String): String = when (how) {
        "mask" -> words.replace(text) { it.value.take(1) + "*".repeat(it.value.length - 1) }
        // "remove" is what an older setting saved; it means soften now, since deleting a word left broken sentences.
        "soften", "remove" -> soften(text)
        else -> text
    }

    /** The common angry phrases become mild ones that still read as a sentence; any swear word left over is dropped. */
    fun soften(text: String): String = text
        .replace(question, "$1 on earth")
        .replace(shutUp, "$1 $2")
        .replace(dontCare, "$1 care")
        .let { words.replace(it, "") }
        .replace(Regex("[ \\t]{2,}"), " ").replace(Regex("\\s+([,.!?])"), "$1").replace(Regex("^[,;:\\s]+"), "").trim()
        .let { if (it.isEmpty()) it else it.replaceFirstChar { c -> c.uppercase() } }
}

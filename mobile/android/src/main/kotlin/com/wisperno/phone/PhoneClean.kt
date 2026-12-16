package com.wisperno.phone

/**
 * Clean, on the phone: the same idea as the laptop's rules (src/direct_formatter.py), cut down to what matters for
 * text from the phone's own speech recogniser: ums and repeats out, "scratch that", capitals and end punctuation.
 * No AI, instant. Spoken lists and web addresses are not handled here, only on the laptop.
 */
object PhoneClean {
    private val I = RegexOption.IGNORE_CASE

    private val gluedSentence = Regex("([.!?])(?=[A-Z])")
    private val gluedClause = Regex("([:,])(?=[A-Za-z])")

    private val filler = Regex(
        """\b(?:u+h+|u+m+)\b,?\s*""" +
            """|(?<!let )(?<!lets )(?<!letting )(?<!let's )(?<!as )(?<!did )(?<!if )""" +
            """\b(?:ah|er|you know)\b(?:\s*,\s*|(?=[.!?]))""", I)
    private val fillerLike = Regex("""\blike,\s*""", I)
    private val fencedFiller = Regex(""",\s*\b(?:uh|um|ah|er|like|you know)\b\s*,\s*""", I)
    private val trailingFiller = Regex(""",\s*\b(?:you know|ah|er|u+h+|u+m+)\b(?=\s*(?:[.!?]|$))""", I)
    private val stutter = Regex("""\b(?!no\b)(\w+)(\.?)(?:\s+\1\b\.?)+""", I)
    private val phraseRepeat = Regex("""\b((?:\w+[ \t]+){1,3}\w+)(?:,?[ \t]+\1\b)+""", I)
    private val noNo = Regex("""\b(no)\s+(?=no\b)""", I)
    private val scratch = Regex(
        """(?:\b(?:actually|no|oh|wait)\b[,\s]*)*\bscratch that\b(?=\s*(?:[.,!?;]|$))[.,!?;]*\s*""", I)

    private val slashCommand = Regex("""\b(?:slash|forward slash)\s*([a-zA-Z0-9_\-]+)\b""", I)
    private val dashWord = Regex("""(?<=\w)\s+(?:dash|hyphen)\s+(?=\w)""", I)
    private val underscoreWord = Regex("""(?<=\w)\s+underscore\s+(?=\w)""", I)
    private val lowerI = Regex("""\bi\b""")
    private val sentenceStart = Regex("""(^|[.!?]\s+)(\p{L})""")
    private val sentenceGap = Regex("""(?<=[.!?])\s+""")
    private val question = Regex(
        """^(?:(?:can|could|would|will|should|shall|may|is|are|was|were|am|have|has|had)\s+""" +
            """(?:you|i|we|they|he|she|it|this|that|there|the|my|your|our|anyone|someone|everyone)\b""" +
            """|(?:do|does|did)\s+(?:you|i|we|they|he|she|the|my|your|our|anyone|someone|everyone)\b""" +
            """|(?:what|why|how|where|who|which)\b""" +
            """|when\s+(?:is|are|was|were|will|do|does|did|can|should)\b)""", I)

    fun clean(input: String): String {
        var t = input.trim()
        if (t.isEmpty()) return ""
        t = gluedSentence.replace(t, "$1 ")
        t = gluedClause.replace(t, "$1 ")
        t = scratchThat(t)
        t = stripFillers(t)
        if (t.isEmpty()) return ""
        t = lowerI.replace(t, "I")
        t = slashCommand.replace(t, "/$1")
        t = dashWord.replace(t, "-")
        t = underscoreWord.replace(t, "_")
        if (Regex("""^/[\w\-]+$""").matches(t)) return t
        return punctuate(capitalise(t))
    }

    private fun stripFillers(input: String): String {
        var t = fencedFiller.replace(input, " ")
        t = trailingFiller.replace(t, "")
        t = filler.replace(t, "")
        t = fillerLike.replace(t, "")
        t = phraseRepeat.replace(t, "$1")
        t = stutter.replace(t, "$1$2")
        t = noNo.replace(t, "$1, ")
        t = Regex("""[ \t]+([,.!?])""").replace(t, "$1")
        t = Regex("""[ \t]{2,}""").replace(t, " ")
        return t.replace(Regex("""^[,\s]+"""), "").trim()
    }

    /** Deletes what "scratch that" takes back: this sentence so far, or the sentence before it. */
    private fun scratchThat(input: String): String {
        var text = input
        while (true) {
            val m = scratch.find(text) ?: return text
            var before = text.substring(0, m.range.first)
            val after = text.substring(m.range.last + 1)
            fun cut(s: String) = maxOf(s.lastIndexOf(". "), s.lastIndexOf("! "), s.lastIndexOf("? "), s.lastIndexOf('\n'))
            val start = cut(before)
            val own = before.substring(start + 1).trim(' ', ',')
            if (own.isNotEmpty()) before = before.substring(0, start + 1)
            else {
                val prev = before.trimEnd()
                before = prev.substring(0, cut(prev.dropLast(1)) + 1)
            }
            text = (before.trimEnd() + " " + after.trimStart()).trim()
        }
    }

    private fun capitalise(t: String) = sentenceStart.replace(t) { it.groupValues[1] + it.groupValues[2].uppercase() }

    private fun punctuate(t: String): String {
        val s = t.trim(' ', ',')
        if (s.isEmpty() || s.last() in ".!?") return s
        val last = sentenceGap.split(s).last()
        return s + if (question.containsMatchIn(last)) "?" else "."
    }
}

/**
 * Simple styles that work on the phone with no laptop and no AI: rules only, so they are plain and predictable.
 * They are applied to the finished text, whoever wrote it.
 */
object PhoneRules {
    const val PREFIX = "r:"

    class Rule(val id: String, val name: String, val about: String)

    val all = listOf(
        Rule("bullets", "Bullets", "One bullet per sentence."),
        Rule("lower", "lowercase", "All lowercase, no full stop at the end."),
        Rule("short", "Short forms", "“do not” becomes “don't”, “I am” becomes “I'm”."),
        Rule("full", "Full forms", "“don't” becomes “do not”, “gonna” becomes “going to”."),
        Rule("trim", "Trim", "Cuts padding words like basically, actually, just, really."),
    )

    fun byMode(mode: String): Rule? = if (mode.startsWith(PREFIX)) all.firstOrNull { PREFIX + it.id == mode } else null

    fun apply(mode: String, text: String): String = when (byMode(mode)?.id) {
        "bullets" -> bullets(text)
        "lower" -> text.lowercase().trimEnd('.')
        "short" -> swap(text, contractions)
        "full" -> swap(text, (contractions + slang).map { (long, short) -> short to long })
        "trim" -> trim(text)
        else -> text
    }

    private fun bullets(text: String): String =
        text.split(Regex("""(?<=[.!?])\s+""")).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n") { "- $it" }

    private val contractions = listOf(
        "cannot" to "can't", "can not" to "can't", "will not" to "won't", "do not" to "don't", "does not" to "doesn't",
        "did not" to "didn't", "is not" to "isn't", "are not" to "aren't", "was not" to "wasn't", "were not" to "weren't",
        "would not" to "wouldn't", "should not" to "shouldn't", "could not" to "couldn't", "have not" to "haven't",
        "has not" to "hasn't", "had not" to "hadn't", "I am" to "I'm", "I will" to "I'll", "I have" to "I've",
        "I would" to "I'd", "you are" to "you're", "we are" to "we're", "they are" to "they're", "it is" to "it's",
        "that is" to "that's", "there is" to "there's", "let us" to "let's",
    )
    private val slang = listOf("going to" to "gonna", "want to" to "wanna", "got to" to "gotta", "kind of" to "kinda", "sort of" to "sorta")

    /** Replaces each phrase, keeping a capital letter if the phrase started with one. */
    private fun swap(text: String, pairs: List<Pair<String, String>>): String {
        var t = text
        for ((from, to) in pairs) {
            t = Regex("""(?<![\w'])${Regex.escape(from)}(?![\w'])""", RegexOption.IGNORE_CASE).replace(t) {
                if (it.value.first().isUpperCase() && !to.startsWith("I")) to.replaceFirstChar { c -> c.uppercase() } else to
            }
        }
        return t
    }

    private val padding = Regex(
        """\b(?:i just wanted to (?:let you know|say) that|i wanted to (?:let you know|say) that|as a matter of fact|""" +
            """at the end of the day|to be honest|so basically|basically|actually|literally|honestly|really|just|simply|""" +
            """quite|pretty much|kind of|sort of|i mean)\b,?\s*""", RegexOption.IGNORE_CASE)

    private fun trim(text: String): String {
        val t = padding.replace(text, "").replace(Regex("""[ \t]{2,}"""), " ").replace(Regex("""\s+([,.!?])"""), "$1").trim()
        return t.replaceFirstChar { it.uppercase() }.replace(Regex("""([.!?]\s+)(\p{L})""")) { it.groupValues[1] + it.groupValues[2].uppercase() }
    }
}

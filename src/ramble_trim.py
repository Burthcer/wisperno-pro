"""
Trim spoken padding: "...so yeah, I guess yeah this will be version 1.4 and yeah accordingly do so" ->
"...this will be version 1.4 accordingly do so".

Rule-based and deliberately narrow, like self_correction.py: it only removes a small list of phrases that carry
no meaning when they stand as an aside, trail off a sentence, or glue two thoughts ("and yeah", "so yeah"). It
never touches a word that could be an answer or an opinion ("yeah, I can do that", "I guess it works" stay), and
if a pass would delete more than 40% of the words it gives the text back unchanged.
The untouched transcript is still stored in History's raw transcript. Off via AppConfig.trim_rambling.
"""

import re

# Aside fenced in commas: "it works, I mean, mostly". Both commas go with it.
_FENCED = re.compile(
    r",\s*(?:i guess(?: yeah)?|i mean|basically|sort of|kind of|or whatever|you know what i mean)\s*,\s*", re.IGNORECASE
)
# Trails off the end of a sentence: "...done, or whatever." / "...fine, yeah." / "...fine, I guess."
_TRAILING = re.compile(
    r",?\s*\b(?:or whatever|and stuff|and yeah|so yeah|you know what i mean|if that makes sense)\b(?=\s*(?:[.!?]|$))"
    r"|,\s*(?:yeah|i guess(?: yeah)?)(?=\s*(?:[.!?]|$))",
    re.IGNORECASE,
)
# Glue between thoughts: "and yeah accordingly", "so yeah, then", "I guess yeah this".
_GLUE = re.compile(r"\b(?:(?:and|so) yeah|i guess,? yeah|yeah,? i guess)\b,?\s*", re.IGNORECASE)
# A sentence that opens with an aside: "I mean, the build is slow." / "Basically, we ship Friday."
_LEADING = re.compile(r"(^|(?<=[.!?]\s))(?:i mean|basically),\s*", re.IGNORECASE)

# Thinking out loud: "let me think", "what was I saying", "hold on", "or whatever", "blah blah"...
_META = re.compile(
    r"(?:^|(?<=[.!?,]\s))(?:let me think|what was i saying|where was i|oh yeah|oh right|oh okay|i forgot what i was (?:saying|going to say)|hold on|"
    r"give me a second|one second)\b[.,?!]?\s*"
    r"|,?\s*\b(?:you know what i mean|if that makes sense|and stuff like that|blah blah(?: blah)*)\b(?=\s*[.!?,]|$)[.,]?",
    re.IGNORECASE,
)
# A throat-clearing opener at the start of a sentence: "So basically, ..." / "Okay so ..." / "Alright so, ..."
_OPENER = re.compile(r"(^|(?<=[.!?]\s))(?:so basically|okay so|ok so|alright so|right so|so yeah),?\s+", re.IGNORECASE)

MAX_REMOVED_FRACTION = 0.4


def _drop_repeated_sentences(text: str) -> str:
    """An idea said twice in a row ("The pill looks bad. The pill does not look good.") keeps the longer sentence."""
    parts = re.split(r"(?<=[.!?])\s+", text)
    kept = []
    for sentence in parts:
        ws = set(re.findall(r"[a-z0-9']+", sentence.lower()))
        if kept and ws:
            prev = set(re.findall(r"[a-z0-9']+", kept[-1].lower()))
            subset = min(len(ws), len(prev)) >= 5 and (ws <= prev or prev <= ws)  # one sentence is inside the other
            if prev and (subset or len(ws & prev) / len(ws | prev) >= 0.8):
                if len(sentence) > len(kept[-1]):
                    kept[-1] = sentence
                continue
        kept.append(sentence)
    return " ".join(kept)


def trim_rambling(text: str) -> str:
    if not text:
        return text
    out = _FENCED.sub(" ", text)
    out = _TRAILING.sub("", out)
    out = _GLUE.sub("", out)
    out = _LEADING.sub(r"\1", out)
    out = _META.sub(" ", out)
    out = _OPENER.sub(r"\1", out)
    out = _drop_repeated_sentences(out)
    if out == text:
        return text
    out = re.sub(r"[ \t]+([,.!?])", r"\1", out)
    out = re.sub(r"[ \t]{2,}", " ", out)
    out = out.strip(" ,")
    out = out[:1].upper() + out[1:]
    out = re.sub(r"([.!?]\s+)([a-z])", lambda m: m.group(1) + m.group(2).upper(), out)  # a sentence that lost its opener
    before, after = len(text.split()), len(out.split())
    if after < 3 or (before - after) / before > MAX_REMOVED_FRACTION:
        return text  # ponytail: a blunt size guard; if real speech is ever eaten, tighten the patterns instead
    return out

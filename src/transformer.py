"""
Contextual Polish & Transformation Engine for Wisperno.
Wraps llama-cpp-python for local SLM inference (Llama 3.2 / Qwen 2.5) on NVIDIA GPU.
"""

import ctypes
import importlib.util
import os
import re
import sys
import time
from pathlib import Path
from typing import Dict, Optional, Tuple
from loguru import logger

# Ensure CUDA runtime DLLs are found on Windows (no PyTorch needed - see src/cuda_runtime.py)
if sys.platform == "win32":
    from src.cuda_runtime import add_cuda_dll_dirs

    add_cuda_dll_dirs()

    # llama-cpp-python >=0.3 split its old single llama.dll into separate
    # ggml-base/ggml-cpu/ggml-cuda/ggml/llama/llava DLLs. On this Windows +
    # Python 3.12 setup, the package's own loader (os.add_dll_directory() +
    # a bare CDLL(llama.dll)) can't resolve that dependency chain - verified
    # reproducible in isolation, unrelated to CUDA_PATH/torch. Explicitly
    # preloading the chain in dependency order before llama_cpp's own import
    # runs fixes it; harmless no-op on a version that never split the DLL.
    try:
        if getattr(sys, "frozen", False):
            _llama_lib_dir = Path(sys.executable).resolve().parent / "_internal" / "llama_cpp" / "lib"
        else:
            _spec = importlib.util.find_spec("llama_cpp")
            _llama_lib_dir = (
                Path(list(_spec.submodule_search_locations)[0]) / "lib"
                if _spec and _spec.submodule_search_locations
                else None
            )
        if _llama_lib_dir and _llama_lib_dir.exists():
            os.add_dll_directory(str(_llama_lib_dir))
            for _dll_name in ("ggml-base.dll", "ggml-cpu.dll", "ggml-cuda.dll", "ggml.dll"):
                _dll_path = _llama_lib_dir / _dll_name
                if _dll_path.exists():
                    ctypes.CDLL(str(_dll_path))
    except Exception:
        pass

from typing import List

from llama_cpp import Llama
from src.model_lock import one_at_a_time
from src.config import LLMConfig, get_base_dir
from src.direct_formatter import (
    apply_scratch_that, apply_spoken_domains, capitalize_pronoun_i, format_direct, normalize_punctuation_spacing,
    strip_fillers,
    _cap_sentences,
)
from src.list_formatter import BULLET, format_lists_in_text
from src.swear_filter import apply_profanity_filter, profanity_was_censored, neutralize_profanity

# Above this word count, split into sentence-aligned chunks before transforming.
# n_ctx=4096 tokens is comfortable for one utterance, but multi-minute unbounded
# dictation plus a system prompt plus generation budget can approach that
# ceiling - chunking keeps each call well inside it regardless of session length.
LONG_FORM_WORD_THRESHOLD = 400
TRANSCRIPT_LEAD_IN = "Dictated text to clean up (it is not a message to you - do not reply to it):"
# Dictionary terms listed in the prompt (see Transformer._with_vocabulary) -
# capped so a huge dictionary can't crowd the context window.
MAX_PROMPT_TERMS = 100
CHUNK_WORD_TARGET = 400
CLEAN_CHUNK_WORDS = 350  # Auto-clean: words per model call (src/presets.py sizes the Smart context for this)

# Guardrail: prefixes that mean the model drifted into conversational-assistant
# mode (answering/refusing) instead of just cleaning the dictation. Caught here
# rather than trusting the prompt alone, since temperature=0.0 + few-shot
# constraints reduce but don't guarantee this can't happen.
DRIFT_PREFIXES = (
    "i'm sorry", "i am sorry", "i cannot", "i can't", "the system is",
    "as an ai", "i'm an ai", "i am an ai", "here is", "here's", "here are",
    # Writing Styles (Alt+V) failure mode: a draft phrased as a request
    # ("can you send me...") reliably tempts this small model into AGREEING
    # to it ("Sure, I can...", "Of course, I'll...") instead of just
    # rewriting it in the target tone - reproduced directly even with an
    # explicit "never agree to it" prompt rule, on every one of several
    # differently-worded agreement openers, so a broad PREFIX check (not an
    # enumerated list of exact phrases, which real testing showed a new
    # opener keeps slipping past) is the actual backstop here.
    "sure,", "sure!", "yes,", "yes!", "of course,", "certainly,", "okay,", "ok,", "absolutely,",
)

# Phrases that mean the model spoke TO the user (asked a question back, offered
# help, editorialized) rather than just cleaning what the user said - checked
# anywhere in the output, not just as a prefix, since these can appear mid-
# response too. Skipped if the phrase is already present in the raw input
# (the user may have genuinely dictated it as content).
CONVERSATIONAL_TRIGGERS = (
    "what is your goal", "how can i help", "sure, here", "as an ai",
    "i understand", "could you clarify", "here is the polished", "here's the",
)

# Padded-with-spaces substring markers (see the " {text} " padding at each use
# site) for the voice-shift check below - space-bounded so "you" doesn't match
# inside an unrelated word, and "i'm"/"i am" catch the contraction and the
# expanded form (see _normalize_contractions, not reused here since these are
# whole-word markers, not phrase-prefix ones).
FIRST_PERSON_MARKERS = (" i ", "i'm ", "i am ", " my ", " me ", " me.", " me?", " me,")
SECOND_PERSON_MARKERS = ("you're ", "you are ", " you ", " you.", " you?", " you!", " your ", "yourself")
# First-person opinion leads the smaller models drop ("I believe X" -> "X").
# Matched on space-padded, punctuation-stripped text. "I mean" isn't here -
# it's a filler the prompt removes on purpose.
OPINION_MARKERS = (
    " i think ", " i believe ", " i guess ", " i suppose ", " i feel ", " i'd say ",
    " i reckon ", " in my opinion ", " i'm not sure ", " i'm pretty sure ",
)

# Markers of a legitimate mid-sentence self-correction (see the polish
# prompt's own rule 6) - a raw input containing one of these can legitimately
# change shape (question -> statement or vice versa) as part of resolving the
# correction, so the question-answered check below skips it rather than
# risk a false positive on that deliberate rewrite.
SELF_CORRECTION_MARKERS = ("wait no", "wait, no", "actually", "i mean")

# A genuinely pathological LLM failure mode (looping instead of stopping),
# distinct from and much rarer than "rephrased more than expected" - catches
# what GUARDED_WORDS/length-ratio/vocabulary-similarity were removed for
# below: this many *identical* sentences repeated back to back is never
# legitimate polish output, whereas "did the wording change" often is.
REPETITION_LOOP_THRESHOLD = 6

# Catastrophic-only over-generation ceiling: a full multi-paragraph answer to
# a short question (e.g. "can you explain python pointers to me" -> a 230-word
# technical essay - a real case found testing Turbo, caught by none of the
# other checks above since the raw input already contains both "you" and "me")
# is not a paraphrase-style disagreement the removed length-ratio check used
# to (over-eagerly) flag - it's the model answering instead of cleaning, the
# original problem this whole guardrail exists for. 4x is deliberately loose:
# every legitimate polish sample measured across this session (punctuation
# restoration, filler removal, even aggressive stutter-stripping) stays under
# ~1.5x; this only fires on genuine essay-length over-generation.
ESSAY_CEILING_RATIO = 4.0

# Catches a genuine, demonstrated defect the essay ceiling above MISSES: a
# short, direct answer to a question instead of a fabricated essay (e.g.
# Turbo turning "what is your goal for this quarter" into "Your goal ... is
# to achieve [specific target]." - only 1.3x longer than the input, well
# under the essay ceiling, yet a clear answer with a hallucinated filled-in
# placeholder). Rule 2 of the polish prompt itself mandates every dictated
# question survive as a cleaned question - this is that same invariant,
# checked in Python. "Contains '?' anywhere" (not "ends with") is deliberate:
# a correct multi-clause output like "What is the capital of Japan? I
# forgot." legitimately ends on a non-question clause. Skipped on a
# self-correction, which can legitimately change a sentence's shape.
QUESTION_STARTERS = (
    "what ", "who ", "when ", "where ", "why ", "how ",
    "is ", "are ", "do ", "does ", "did ", "can ", "could ", "would ", "will ", "should ",
    "have ", "has ",
)

# Spoken lead-ins that hide a question's first word ("um so can you ...") -
# skipped before checking QUESTION_STARTERS.
_LEADING_FILLER_RE = re.compile(r"^(?:(?:um+|uh+|er|ah+|so|okay|ok|well|like|and|hey)\b[\s,.]*)+", re.IGNORECASE)


def _is_question(text: str) -> bool:
    return _LEADING_FILLER_RE.sub("", text.strip().lower()).startswith(QUESTION_STARTERS)


_CONTRACTION_EXPANSIONS = (
    ("i'm", "i am"), ("here's", "here is"), ("it's", "it is"), ("that's", "that is"),
    ("there's", "there is"), ("can't", "cannot"), ("won't", "will not"),
    ("isn't", "is not"), ("don't", "do not"),
)


def _normalize_contractions(text: str) -> str:
    """The polish prompt's own grammar-fixing rule legitimately expands contractions
    ("here's" -> "here is") - without this, the raw-input exemption below can't tell
    that expanded output apart from genuine drift, since the exact contracted string
    the user said no longer appears in the model's grammar-corrected output."""
    for contracted, expanded in _CONTRACTION_EXPANSIONS:
        text = text.replace(contracted, expanded)
    return text


def _has_repetition_loop(text: str, threshold: int = REPETITION_LOOP_THRESHOLD) -> bool:
    """True if the same sentence appears `threshold` or more times - a real,
    pathological LLM failure (looping instead of stopping) that greedy
    decoding can still occasionally hit, unrelated to whether the wording
    changed from the input (which legitimate polishing does on purpose)."""
    sentences = [s.strip().lower() for s in re.split(r"(?<=[.!?])\s+", text) if s.strip()]
    if len(sentences) < threshold:
        return False
    counts: Dict[str, int] = {}
    for s in sentences:
        counts[s] = counts.get(s, 0) + 1
        if counts[s] >= threshold:
            return True
    return False


# Modes whose prompts explicitly mandate near-verbatim, non-summarizing output
# (see config.yaml's "MANDATORY FIDELITY RULES" for polish). bullets/
# prompt_engineer/custom Transforms-hub prompts are DESIGNED to restructure,
# condense, and drop connective words when converting prose into a list or a
# structured spec - applying a verbatim-fidelity check there is a guaranteed
# false positive on completely correct output, not a safety net.
FIDELITY_STRICT_MODES = frozenset({"polish", "code"})


# Phrases whose words look like filler to a cleanup model but carry the sentence ("just letting you know,
# the build is ready" must not lose "you know"). If the raw dictation has one and the output doesn't, the
# model damaged the sentence.
_PROTECTED_IDIOMS = re.compile(
    r"\b(?:let(?:ting|s)?|let's) (?:you|me|us|him|her|them|everyone) know\b"
    r"|\b(?:as|did|if|do) you know\b|\byou know what\b",
    re.IGNORECASE,
)


def _plain(text: str) -> str:
    return " ".join(re.sub(r"[^\w\s']", " ", text.lower()).split())


def _lost_idiom(raw: str, output: str) -> Optional[str]:
    plain_out = _plain(output)
    for match in _PROTECTED_IDIOMS.finditer(raw):
        phrase = _plain(match.group(0))
        if phrase not in plain_out:
            return phrase
    return None


def sanity_check(raw: str, output: str, mode: str = "polish", profanity_filter: str = "allow") -> Optional[str]:
    """Programmatic guardrail, independent of prompt-following: returns a
    human-readable reason `output` looks wrong for `raw`, or None if it's
    fine. Not a replacement for the prompt/DRIFT_PREFIXES check above - a
    second, cheaper line of defense that doesn't rely on the model obeying
    instructions.

    Deliberately narrow, by design and by evidence: an earlier, stricter
    version of this function also flagged word-count deviation and dropped
    "guarded words" (on/or/and/...), reasoning that legitimate polish output
    tracks the input closely. In real use this was wrong often enough to be
    the dominant source of fallbacks - both checks fired on completely
    correct output ("going to work" -> "will work" tripped the guarded-word
    check; "so wait what was I saying oh right um the deadline moved to
    friday" -> "The deadline moved to Friday." - a clean, correct filler
    removal - tripped the length check). Removed rather than re-tuned again:
    two rounds of narrowing thresholds still left real false positives,
    because there is no clean surface-level signal that distinguishes good
    paraphrase from bad paraphrase - only whether the MEANING changed, which
    word-count/vocabulary-overlap can't measure. What's left below targets
    failure modes that ARE reliably detectable this way: the model speaking
    TO the user, looping, or (for the smaller Turbo model specifically,
    see FIRST_PERSON_MARKERS below) silently changing who's being addressed.
    """
    if not output.strip():
        return None  # empty output already falls back via clean_output/DRIFT_PREFIXES's caller

    if _has_repetition_loop(output):
        return f"repetition loop ({REPETITION_LOOP_THRESHOLD}+ identical sentences)"

    lowered_out = output.lower()
    lowered_raw = raw.lower()
    normalized_raw = _normalize_contractions(lowered_raw)
    for phrase in CONVERSATIONAL_TRIGGERS:
        if phrase in lowered_out and phrase not in lowered_raw and phrase not in normalized_raw:
            return f"conversational leak (contains '{phrase}')"

    # Profanity-integrity check: only meaningful when the user's explicit
    # setting is "allow" (verbatim) - "censor"/"remove" already deterministically
    # post-process the final text regardless of what the model did, so a
    # dropped/euphemized swear word there isn't a fidelity violation. Verified
    # directly this round: despite the polish prompt's own "never censor" rule,
    # the 3B Standard model still silently dropped or substituted a real,
    # user-spoken swear word on multiple ordinary inputs ("i cannot get this
    # fucking thing to work" -> "...this thing to work.", "what the shit is
    # going on" -> "...the heck is going on") - ordinary RLHF alignment
    # overriding an explicit instruction, not a rare adversarial case. Checked
    # mode-agnostically (like the leak check above), since the user's
    # profanity preference applies regardless of which mode/prompt is active.
    # A tone / style rewrite (Polite, Professional, Casual, Concise, Emojify) is SUPPOSED to change the wording and to
    # drop swear words, so neither of the two fidelity checks below applies to it. They used to, and every rewrite that
    # removed a swear word was thrown away and replaced by the untouched original - "the transform does nothing".
    is_rewrite = mode.startswith(("tone_", "style_"))
    if profanity_filter == "allow" and not is_rewrite and profanity_was_censored(raw, output):
        return "profanity censored by the model despite 'Allow All' setting"

    lost = None if is_rewrite else _lost_idiom(raw, output)
    if lost:
        return f"cleanup dropped part of the phrase '{lost}'"

    if mode not in FIDELITY_STRICT_MODES:
        return None  # bullets/prompt_engineer/custom prompts restructure by design - leak check above still applies

    # Voice-shift check: catches a smaller model silently rewriting first-person
    # dictation into second-person address ("I am trying to..." -> "You're
    # trying to..."). Kept as the one exception to this function's otherwise
    # word-count/vocabulary-agnostic design: this is a real, demonstrated,
    # reproducible defect specific to the smaller Turbo Flagship model (not a
    # paraphrase-style disagreement), and it changes WHO the sentence is
    # about, not just how it's worded - the exact distinction the other,
    # removed checks couldn't reliably draw.
    # Punctuation to spaces first: "Can you, like, send me" must count as
    # containing "you" (it didn't when the marker was " you " and the text had "you,").
    padded_raw = " " + re.sub(r"[^\w\s']", " ", lowered_raw) + " "
    padded_out = " " + re.sub(r"[^\w\s']", " ", lowered_out) + " "
    if any(m in padded_raw for m in FIRST_PERSON_MARKERS) and not any(m in padded_raw for m in SECOND_PERSON_MARKERS):
        if any(m in padded_out for m in SECOND_PERSON_MARKERS):
            return "voice shift (first-person input rewritten to second-person output)"

    # Opinion-dropped check: same reasoning as the voice shift - measured on
    # Turbo (2026-09-25), "I believe the tests are flaky" -> "The tests are
    # flaky." and "I guess we can move the meeting" -> "We can move the
    # meeting." (3 of 8 hedged sentences), despite rule 4. Dropping it turns
    # the speaker's opinion into a flat statement of fact.
    for marker in OPINION_MARKERS:
        if marker in padded_raw and marker not in padded_out:
            return f"opinion dropped ('{marker.strip()}')"

    # Content-replaced check: the model obeyed the dictation instead of
    # cleaning it ("translate this into Spanish ..." -> a Spanish sentence,
    # "... tell me a joke" -> a joke). Measured on tests/fixtures/llm_cases.json:
    # every legitimate cleanup kept >= 67% of the dictation's content words
    # (list cues and "scratch that"/"wait no" corrections are what remove
    # words, and those are excluded from the count); every obeyed command
    # kept <= 50%.
    raw_content = _content_words(raw)
    # "... never mind" / "scratch that" legitimately discard most of what came before.
    discards = any(m in lowered_raw for m in DISCARD_MARKERS)
    if len(raw_content) >= MIN_CONTENT_WORDS_FOR_OVERLAP and not discards:
        kept = len(raw_content & _content_words(output)) / len(raw_content)
        if kept < MIN_CONTENT_OVERLAP:
            return f"content replaced (kept {kept:.0%} of the dictated content words)"

    # Dropped-sentence check: a whole dictated sentence with none of its
    # content words left in the output (measured: "Sounds good. See you at
    # 3." -> "See you at 3."). Zero false positives across every expected
    # output in tests/fixtures/llm_cases.json + formatting_cases.json.
    if not discards:
        out_content = _content_words(output)
        for sentence in re.split(r"(?<=[.!?])\s+", raw.strip()):
            words = _content_words(sentence)
            if len(words) >= 2 and not (words & out_content):
                return f"dropped a dictated sentence ({sentence!r})"

    # Catastrophic-only essay ceiling - see ESSAY_CEILING_RATIO's comment.
    # Loose enough that no legitimate polish output should ever trip it.
    raw_words = raw.split()
    if raw_words and len(output.split()) > len(raw_words) * ESSAY_CEILING_RATIO:
        return f"essay-length over-generation ({len(output.split())} words from a {len(raw_words)}-word input)"

    # Answered-instead-of-cleaned check - see QUESTION_STARTERS's comment.
    if _is_question(lowered_raw) and not any(m in lowered_raw for m in SELF_CORRECTION_MARKERS):
        if "?" not in output:
            return "question was answered instead of cleaned (no '?' anywhere in output)"

    return None


_BULLET_DASH_RE = re.compile(r"^(\s*)[-*]\s+", re.MULTILINE)
_DASH_RE = re.compile(r"\s*[\u2014\u2013]\s*|\s+--\s+")


def tidy_clean_output(text: str, raw: str = "", bullets: bool = True) -> str:
    """Auto-clean's own light post-processing. Unlike clean_output() it never re-punctuates or re-capitalizes the
    model's text (that turned "the .exe file" into "the . Exe file"); it only strips wrappers, swaps dashes for
    commas, tidies whitespace and turns "- " items into the app's bullet."""
    out = (text or "").strip()
    fence = re.match(r"^```(?:[a-zA-Z0-9_-]+)?\s*\n?(.*?)\n?```$", out, re.DOTALL)
    if fence:
        out = fence.group(1).strip()
    out = re.sub(r"^(?:Dictation|Cleaned(?: text)?|Output)\s*:\s*", "", out, flags=re.IGNORECASE)
    if len(out) >= 2 and out[0] == out[-1] == '"' and not raw.strip().startswith('"'):
        out = out[1:-1].strip()
    out = _DASH_RE.sub(", ", out).replace(",,", ",").replace(", .", ".")
    out = re.sub(r"[ \t]+\n", "\n", out)
    out = re.sub(r"\n{3,}", "\n\n", out)
    if bullets:
        out = _BULLET_DASH_RE.sub(rf"\g<1>{BULLET} ", out)
    return capitalize_pronoun_i(out.strip())


def clean_check(raw: str, output: str) -> Optional[str]:
    """Why an Auto-clean answer can't be used, or None. Only failures that are unambiguous: the model answered,
    obeyed or chatted instead of cleaning, looped, or threw most of the dictation away. Wording changes, dropped
    fillers or hedges and layout changes are the point of cleaning and are never checked."""
    if not output.strip():
        return "empty answer"
    if _has_repetition_loop(output):
        return "repetition loop"
    low_out, low_raw = output.lower(), _normalize_contractions(raw.lower())
    for p in DRIFT_PREFIXES:
        if low_out.startswith(p) and p not in raw.lower() and p not in low_raw:
            return f"answer starts like a reply ('{p}')"
    for phrase in CONVERSATIONAL_TRIGGERS:
        if phrase in low_out and phrase not in raw.lower() and _normalize_contractions(phrase) not in low_raw:
            return f"conversational leak ('{phrase}')"
    raw_n, out_n = len(raw.split()), len(output.split())
    if out_n > raw_n * 1.5 + 12:
        return f"answer is much longer than the dictation ({out_n} vs {raw_n} words)"
    raw_content = _content_words(raw)
    if len(raw_content) >= 6 and not any(m in raw.lower() for m in DISCARD_MARKERS):
        kept = len(raw_content & _content_words(output)) / len(raw_content)
        if kept < 0.5:
            return f"kept only {kept:.0%} of the dictated words"
    # Only a short, single-sentence dictation can be judged this way: "so what I want you to do is ..." starts with
    # "what" without being a question.
    one_question = (raw_n <= 20 and not re.search(r"[.!?]\s+\S", raw.strip())
                    and not re.search(r"\b(?:what|how|where|when)\s+(?:i|we|you|they)\s+(?:want|need|mean|said|think|like)\b", raw.lower()))
    if (one_question and _is_question(raw.lower()) and "?" not in output
            and not any(m in raw.lower() for m in SELF_CORRECTION_MARKERS)):
        return "a dictated question came back without a question mark"
    return None


# Wand transforms that edit the text (vs. ones that build something new from it, like Prompt Engineer).
EDIT_LABELS = frozenset({"polish", "grammar_correct", "polite", "professional", "casual", "concise"})
TONE_LABELS = frozenset({"polite", "professional", "casual", "concise"})
# An apology is a normal way for a polite rewrite to open ("I'm sorry I missed the call").
_TONE_OPENERS = ("i'm sorry", "i am sorry")
_AGREEMENT_RE = re.compile(r"^(?:sure|yes|of course|certainly|okay|ok|absolutely)\s*[,!]\s*", re.IGNORECASE)


def strip_agreement_opener(raw: str, output: str) -> str:
    """A request rewritten in a casual tone sometimes comes back agreeing to itself ("Sure, can you send me the
    report?"). The opener is dropped (unless the user wrote it); the rewrite after it is kept."""
    match = _AGREEMENT_RE.match(output)
    if not match or _AGREEMENT_RE.match(raw.strip()):
        return output
    rest = output[match.end():]
    return rest[:1].upper() + rest[1:] if rest else output


def rewrite_check(raw: str, output: str, label: str) -> Optional[str]:
    """Why a wand rewrite can't be used, or None. Only unambiguous failures: nothing came back, the model looped, or
    it replied/answered instead of rewriting. Changed wording is the whole point here and is never checked."""
    if not output.strip():
        return "empty answer"
    if _has_repetition_loop(output):
        return "repetition loop"
    low_out, low_raw = output.lower(), _normalize_contractions(raw.lower())
    tone = label.startswith(("tone_", "style_")) or label in TONE_LABELS
    for p in DRIFT_PREFIXES:
        if tone and p in _TONE_OPENERS:
            continue
        if low_out.startswith(p) and p not in raw.lower() and p not in low_raw:
            return f"answer starts like a reply ('{p}')"
    for phrase in CONVERSATIONAL_TRIGGERS:
        if phrase in low_out and phrase not in raw.lower() and _normalize_contractions(phrase) not in low_raw:
            return f"conversational leak ('{phrase}')"
    if label in EDIT_LABELS or tone:
        raw_n, out_n = len(raw.split()), len(output.split())
        if out_n > raw_n * 1.8 + 20:
            return f"answer is much longer than the text ({out_n} vs {raw_n} words)"
    return None


def basic_capitalize(text: str) -> str:
    """Fallback formatting when the LLM output fails sanity_check: capitalize
    sentence starts on the raw transcript and ensure terminal punctuation,
    instead of injecting nothing or trusting a possibly-hallucinated LLM
    output. Reuses QUESTION_STARTERS (the same heuristic sanity_check's own
    "answered instead of cleaned" check already uses) to end on "?" rather
    than "." when the raw input is clearly a dictated question - without
    this, a guardrail trip on a question-shaped utterance (more likely on a
    smaller/faster model that needs this fallback more often, e.g. Turbo
    Flagship) silently dropped the question mark Whisper itself didn't add,
    even though the whole point of this fallback is to still read as what
    the user actually said, not a flattened statement.
    """
    text = normalize_punctuation_spacing(text.strip())
    if not text:
        return text
    sentences = re.split(r"([.!?]\s+)", text)
    capitalized = "".join(
        (s[0].upper() + s[1:] if s and s[0].isalpha() else s) for s in sentences
    )
    capitalized = capitalized[0].upper() + capitalized[1:] if capitalized else capitalized
    if capitalized and capitalized[-1] not in ".!?":
        capitalized += "?" if text.lower().startswith(QUESTION_STARTERS) else "."
    return capitalize_pronoun_i(capitalized)


MIN_CONTENT_OVERLAP = 0.6
DISCARD_MARKERS = ("never mind", "nevermind", "scratch that", "forget that", "forget it", "cancel that", "delete that")
MIN_CONTENT_WORDS_FOR_OVERLAP = 4
_OVERLAP_STOPWORDS = frozenset(
    "the and for are but not you all any can had her was one our out has have him his how its let may she that "
    "this with from they them then than what when where which who why will would could should there their about "
    "into just your been were also very some more most much such only over under again once here does did doing "
    "done being".split()
)
# Words a correct cleanup is expected to remove - not evidence of lost content.
_OVERLAP_CUE_WORDS = frozenset(
    "first firstly second secondly third thirdly fourth fifth okay scratch actually wait mean like know step "
    "number point item finally lastly next um uh so".split()
)


def _content_words(text: str) -> set:
    return {
        w for w in re.findall(r"[a-z0-9']+", text.lower())
        if len(w) >= 3 and w not in _OVERLAP_STOPWORDS and w not in _OVERLAP_CUE_WORDS
    }


def _count_list_lines(text: str) -> int:
    return len(re.findall(r"^\s*(?:\d{1,2}[.)]|[-*\u2022])\s", text, re.MULTILINE))


_NUMBERED_LINE_RE = re.compile(r"^(\s*)\d{1,2}[.)]\s+", re.MULTILINE)


def _count_bullet_lines(text: str) -> int:
    return len(re.findall(rf"^\s*{BULLET}\s", text, re.MULTILINE))


def fallback_format(text: str) -> str:
    """What gets pasted when the LLM can't be used for an utterance (its output
    failed a guardrail, it raised, or no model is loaded): the same instant
    rule-based cleanup as normal dictation - fillers and stutters removed,
    spoken lists formatted, capitalization and punctuation fixed - rather than
    the bare capitalized transcript basic_capitalize() gives, which kept every
    "um". A dictated question still ends in "?"."""
    result = format_direct(text)
    if (result.endswith(".") and "\n" not in result
            and _is_question(normalize_punctuation_spacing(text))
            and not re.search(r"[.!?]\s", result)):
        result = result[:-1] + "?"
    return result


class Transformer:
    """
    Contextual text transformation engine using local GGUF models on CUDA.
    """

    adapter_active = False  # default for stand-ins built without __init__ (tests); __init__ sets the real value

    def __init__(
        self, config: Optional[LLMConfig] = None, prompts: Optional[Dict[str, str]] = None,
        profanity_filter: str = "allow", vocabulary=None,
    ):
        self.config = config or LLMConfig()
        self.prompts = prompts or {}
        # The user's dictionary (src/vocabulary.py): its spellings are given to
        # the model and restored afterwards, so polish never "corrects" them.
        self.vocabulary = vocabulary
        # Hand the model the transcript fenced off as data ("Dictated text to
        # clean up: """..."""") rather than as a bare chat message - a bare
        # message reads as something said TO the model, which is what makes it
        # answer questions or reply "Sure, ..." instead of cleaning them.
        self.wrap_transcript = True
        self.active_model_name: Optional[str] = None
        self.active_model_layers: Optional[int] = None
        self.last_fallback_applied = False  # set by _transform_chunk; read by workers.py to warn the user
        self.adapter_active = False  # a personal Auto-clean adapter is loaded (see _lora_kwargs)
        self._adapter_on = True  # ...and whether it is switched on right now (see _use_adapter)
        # Mutable, not baked into a closure: Settings can flip this live via
        # set_profanity_filter() with no engine/model restart needed - it only
        # affects a post-processing step on the final text, not inference.
        self.profanity_filter = profanity_filter
        self.llm = self._load_llm()

    def set_profanity_filter(self, mode: str) -> None:
        self.profanity_filter = mode

    @staticmethod
    def _total_layers(llm: Llama) -> Optional[int]:
        """Read the model's real decoder layer count from its own GGUF metadata (key varies by
        architecture, e.g. 'llama.block_count' vs 'qwen2.block_count') rather than hardcoding one
        model's layer count, which would silently mislabel the GPU/CPU split for any other model."""
        try:
            for key, value in llm.metadata.items():
                if key.endswith(".block_count"):
                    return int(value)
        except Exception:
            pass
        return None

    def _resolve_path(self, model_path: str) -> str:
        """Resolve a possibly-relative model path against the project root."""
        if os.path.isabs(model_path):
            return model_path
        return str(get_base_dir() / model_path)

    def _load_gguf(self, model_path: str) -> Optional[Llama]:
        """Load a single GGUF file into VRAM, returning None on any failure."""
        logger.info(
            f"Loading LLM '{os.path.basename(model_path)}' (n_gpu_layers={self.config.n_gpu_layers}, "
            f"n_ctx={self.config.n_ctx})..."
        )
        t0 = time.perf_counter()
        # Flash attention cuts attention compute/memory overhead - on by default,
        # but must be OFF for Gemma-2-family models (LLMConfig.flash_attn):
        # their attention/logit softcapping is architecturally incompatible with
        # it (llama.cpp disables it for that architecture either way, but this
        # keeps the KV-quantization kwarg below - which itself requires flash
        # attention - from being silently wired on for a model where it can't
        # actually take effect). Q8_0 KV cache quantization (type_k/type_v=8,
        # ~600MB VRAM saved) additionally requires flash_attn - verified locally,
        # not a supported combination without it in this llama-cpp-python build.
        kv_kwargs = (
            {"type_k": 8, "type_v": 8}
            if (self.config.kv_cache_quantization and self.config.flash_attn)
            else {}
        )
        try:
            llm = Llama(
                model_path=model_path,
                n_gpu_layers=self.config.n_gpu_layers,
                n_threads=self.config.n_threads,
                n_ctx=self.config.n_ctx,
                n_batch=self.config.n_batch,
                flash_attn=self.config.flash_attn,
                chat_format="gemma" if self.config.chat_style == "gemma" else None,
                **self._lora_kwargs(),
                verbose=False,
                **kv_kwargs,
            )
            load_time = (time.perf_counter() - t0) * 1000
            logger.info(f"LLM loaded into GPU memory in {load_time:.1f}ms.")
            return llm
        except Exception as e:
            logger.error(f"Failed to initialize llama-cpp LLM '{model_path}': {e}")
            return None

    def _use_adapter(self, on: bool) -> None:
        """Switch the personal adapter on for Auto-clean and off for everything else. It is trained for the light
        Auto-clean pass only; left on, it pulled Polite, Professional, Grammar Correct and every other prompt
        towards that same minimal fix, so transforms came back almost unchanged (measured: Polite, Professional and
        Grammar Correct gave the same output). Scale 0 turns it off without reloading; the cache is reset so no
        text computed under the other setting is reused."""
        adapter = getattr(self.llm, "_lora_adapter", None)
        if not self.adapter_active or adapter is None or on == self._adapter_on:
            return
        import ctypes
        import llama_cpp
        adapters = (llama_cpp.llama_adapter_lora_p_ctypes * 1)(adapter)
        scales = (ctypes.c_float * 1)(self.llm.lora_scale if on else 0.0)
        if llama_cpp.llama_set_adapters_lora(self.llm._ctx.ctx, adapters, 1, scales):
            logger.warning("Could not switch the personal adapter; leaving it as it was.")
            return
        self.llm.reset()
        self._adapter_on = on

    def _lora_kwargs(self) -> dict:
        """The personal Auto-clean adapter, if its file is installed (it is never part of a public build)."""
        path = self._resolve_path(self.config.lora_path) if self.config.lora_path else ""
        self.adapter_active = bool(path) and os.path.exists(path)
        if self.adapter_active:
            logger.info(f"Personal Auto-clean adapter: {os.path.basename(path)}")
        return {"lora_path": path} if self.adapter_active else {}

    def _load_llm(self) -> Optional[Llama]:
        """
        Load the configured GGUF model into VRAM; if its file is missing, any
        installed engine preset's model is used instead.
        """
        primary_path = self._resolve_path(self.config.model_path)
        if os.path.exists(primary_path):
            llm = self._load_gguf(primary_path)
            if llm is not None:
                self.active_model_name = os.path.basename(primary_path)
                self.active_model_layers = self._total_layers(llm)
                return llm
        else:
            logger.warning(f"Primary LLM model file not found at '{primary_path}'.")

        # Last resort: any engine preset whose model file IS installed beats having no language model at all.
        from src.presets import MODEL_PRESETS

        for name, preset in MODEL_PRESETS.items():
            candidate = self._resolve_path(preset["model_path"])
            if os.path.exists(candidate):
                logger.warning(f"Using the installed '{os.path.basename(candidate)}' ({name} preset) instead.")
                llm = self._load_gguf(candidate)
                if llm is not None:
                    self.active_model_name = os.path.basename(candidate)
                    self.active_model_layers = self._total_layers(llm)
                    return llm

        logger.warning(
            "No LLM model weights available (primary or fallback). "
            "Transformation will fall back to raw transcript until a model is downloaded."
        )
        return None

    def clean_output(self, text: str) -> str:
        """
        Remove markdown code fences, intro conversational fillers, and extraneous quotes.
        """
        if not text:
            return ""

        cleaned = text.strip()

        # Remove markdown code fences ```markdown ... ``` or ``` ... ```
        fence_match = re.match(r"^```(?:[a-zA-Z0-9_\-]+)?\s*\n?(.*?)\n?```$", cleaned, re.DOTALL)
        if fence_match:
            cleaned = fence_match.group(1).strip()

        # Remove common introductory filler patterns. The "Here(...)...:" pattern is
        # intentionally general (any wording up to the first colon) rather than an
        # exact phrase list - a narrower list previously missed "Here's *a* polished
        # version of your dictation:" (only "Here's *the* ..." was covered), which
        # then fell through to the DRIFT_PREFIXES guardrail below as a false-positive
        # "answered instead of cleaned" case even though the actual cleaning was correct.
        filler_patterns = [
            r"^Here(?:'s|\s+is|\s+are)\b[^\n:]{0,80}:\s*",
            r"^(?:Sure(?: thing)?,? here (?:is|are)[^:\n]*:?\s*)",
            r"^(?:Polished text:?\s*)",
        ]
        for pattern in filler_patterns:
            cleaned = re.sub(pattern, "", cleaned, flags=re.IGNORECASE).strip()

        # Remove trailing notes or explanations (e.g., "\n\nNote: I removed filler words...")
        cleaned = re.sub(r"\n+(?:Note|Notes|Explanation|Summary|Remarks):.*$", "", cleaned, flags=re.IGNORECASE | re.DOTALL).strip()

        # The model sometimes echoes the """ fence the transcript was sent in.
        fenced = re.match(r'^"""\s*\n?(.*?)\n?\s*"""$', cleaned, re.DOTALL)
        if fenced:
            cleaned = fenced.group(1).strip()

        # Remove surrounding quotes if model enclosed entire output in quotes
        if (cleaned.startswith('"') and cleaned.endswith('"')) or (cleaned.startswith("'") and cleaned.endswith("'")):
            if len(cleaned) >= 2:
                cleaned = cleaned[1:-1].strip()

        # Deterministic backstops, regardless of prompt-following: "I" is
        # always capitalized, punctuation fused directly to the next word
        # ("Hello.How") always gets its missing space back, and every
        # sentence start is capitalized - added specifically after real
        # testing found Gemma-2-2B (unlike Qwen2.5, which already did this
        # reliably on its own) leaving "first. second, third" lowercase after
        # the space-fix above; applying this unconditionally to every model's
        # output is strictly a no-op wherever the LLM already capitalized
        # correctly, so it can only help, never regress, existing behavior.
        cleaned = capitalize_pronoun_i(_cap_sentences(normalize_punctuation_spacing(cleaned)))
        # Same terminal-punctuation rule direct_formatter._cap_punct() already
        # uses for the zero-LLM path - Gemma-2-2B was measured leaving off the
        # final period ("First. Second, third" with no trailing "."; Qwen
        # already added one on its own) on real typography-normalization
        # samples during this preset's evaluation.
        last_line = cleaned.rsplit("\n", 1)[-1]
        if cleaned and cleaned[-1] not in ".!?:;,\"')]}" and not re.match(r"\s*(?:[-*•]|\d{1,2}[.)])\s", last_line):
            cleaned += "."  # a list item keeps the model's own choice (other items may have no period either)
        return cleaned

    @staticmethod
    def _split_into_chunks(text: str, max_words: int = CHUNK_WORD_TARGET) -> List[Tuple[str, str]]:
        """Split long text into LLM-sized chunks of up to ~`max_words`, as
        (chunk, joiner) pairs - the joiner goes before the chunk when the
        results are glued back together ("\n\n" when the chunk starts a new
        paragraph, " " when it continues one).

        Paragraph-aware: chunks break between paragraphs where possible (so
        the paragraph breaks survive), a multi-line block - an already
        formatted list - is never split across chunks, and only a single
        prose paragraph longer than max_words is cut, at sentence ends."""
        chunks: List[Tuple[str, str]] = []
        current: List[str] = []
        current_words = 0
        joiner = ""

        def flush() -> None:
            nonlocal current, current_words, joiner
            if current:
                chunks.append(("\n\n".join(current), joiner))
                current, current_words, joiner = [], 0, "\n\n"

        for para in (p.strip() for p in text.split("\n\n")):
            if not para:
                continue
            words = len(para.split())
            if current and current_words + words > max_words:
                flush()
            if words <= max_words or "\n" in para:
                current.append(para)
                current_words += words
                continue
            # One very long prose paragraph: cut at sentence ends, continuing it.
            flush()
            piece: List[str] = []
            piece_words = 0
            sentences: List[str] = []
            for s in re.split(r"(?<=[.!?])\s+", para):
                w = s.split()
                # A "sentence" with no end punctuation (a looping "I am not sure, but I am not sure, ...") is hard-cut at words.
                sentences += [" ".join(w[i:i + max_words]) for i in range(0, len(w), max_words)] if len(w) > max_words else [s]
            for sentence in sentences:
                n = len(sentence.split())
                if piece and piece_words + n > max_words:
                    chunks.append((" ".join(piece), joiner))
                    piece, piece_words, joiner = [], 0, " "
                piece.append(sentence)
                piece_words += n
            if piece:
                chunks.append((" ".join(piece), joiner))
            joiner = "\n\n"
        flush()
        return chunks

    def _with_vocabulary(self, system_prompt: str) -> str:
        """Appended (not prepended) so the long, fixed part of the prompt stays
        an identical prefix across calls and llama.cpp can reuse its cache."""
        terms = self.vocabulary.canonical_terms()[:MAX_PROMPT_TERMS] if self.vocabulary else []
        if not terms:
            return system_prompt
        return (
            f"{system_prompt}\n\nSPELLINGS: the user's own dictionary. Whenever one of these words or names "
            f"appears, spell and capitalize it exactly like this: {', '.join(terms)}."
        )

    def _transform_chunk(self, text: str, mode: str, system_prompt: str) -> str:
        """Run a single LLM call on one chunk (already known to fit the context window)."""
        t0 = time.perf_counter()
        system_prompt = self._with_vocabulary(system_prompt)
        original_text = text
        sent_a_list = False
        if mode == "polish":
            # Deterministic pre-cleaning, measured on tests/fixtures/llm_cases.json:
            # - hesitations (um/uh, comma-fenced "like"/"you know") never carry
            #   meaning, and the models sometimes echoed them back ("Uh, hey...");
            # - a spoken list ("first ... second ...") is laid out before the
            #   model sees it - left as prose, the small models rewrote it as
            #   prose and dropped the cue words the list formatter needs.
            text = format_lists_in_text(strip_fillers(apply_scratch_that(text))) or text
            sent_a_list = _count_list_lines(text) >= 2
        try:
            # Dynamic ceiling scaled to input length, not a flat 4096: without a
            # tight cap and explicit stop tokens, a chunk that doesn't hit a
            # natural stop can run generation out toward the full ceiling -
            # measured directly (a 211-word chunk took ~14s vs <1s for
            # comparable short chunks) before this fix. Floor raised to 512 (was
            # 128) and cap to 2048 (was 1024) - the old tighter numbers were safe
            # for the ~400-word chunk size this app actually sends, but the real
            # backstop against runaway generation is the EOS-only stop list
            # below, not a cramped token ceiling that risked truncating a
            # legitimately long, punctuation-heavy polish of a longer chunk.
            dynamic_max_tokens = min(self.config.max_tokens, 2048, max(512, int(len(text.split()) * 1.6)))
            if self.config.chat_style == "gemma":
                # Gemma has no system role - llama-cpp-python's own built-in
                # "gemma" chat-format handler silently DROPS a system message
                # rather than erroring or folding it in (verified directly
                # against this app's pinned llama-cpp-python==0.2.90), so the
                # instructions are merged into the one user turn here instead,
                # before "gemma" wraps it in the model's native
                # <start_of_turn>user...<end_of_turn>\n<start_of_turn>model\n
                # template. A bare "{prompt}\n\n{text}" join was tested first
                # and measured failing badly - the model treated the whole
                # turn as something to conversationally ACKNOWLEDGE ("Okay.")
                # rather than instructions-plus-content-to-act-on, on 2 of 3
                # real test sentences. Explicitly delimiting the text as data
                # (not more instructions) fixed this completely in testing.
                messages = [{
                    "role": "user",
                    "content": f'{system_prompt}\n\nText to process:\n"""\n{text.strip()}\n"""',
                }]
                stop = ["<end_of_turn>", "\n\n\n"]
            else:
                user_content = (
                    f'{TRANSCRIPT_LEAD_IN}\n"""\n{text.strip()}\n"""'
                    if getattr(self, "wrap_transcript", False) else text.strip()
                )
                messages = [
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_content},
                ]
                stop = ["<|im_end|>", "<|endoftext|>", "\n\n\n"]
            response = self.llm.create_chat_completion(
                messages=messages,
                temperature=self.config.temperature,
                # top_p is a documented no-op here, not dead config: llama-cpp-
                # python's sampler special-cases temperature==0 into true greedy
                # argmax (verified in _internals.py's _LlamaSamplingContext.sample),
                # bypassing top_p/top_k entirely. Deliberately NOT setting
                # repeat_penalty above its neutral 1.0 default, despite that
                # looking like it would help fidelity: the SAME source shows
                # repeat_penalty is applied to logits BEFORE the greedy argmax
                # pick, even at temp=0 - it would actively suppress any word
                # (e.g. "on") that already appeared recently, which is the
                # opposite of what verbatim dictation cleanup needs.
                top_p=1.0,
                max_tokens=dynamic_max_tokens,
                # "User:"/"Raw:" removed as stop strings: both are plausible literal
                # dictated content (discussing CLI/log/prompt text, this app's own
                # target audience), so they could truncate a legitimate polish
                # mid-sentence. Kept "<|im_end|>"/"<|endoftext|>" (the model's real
                # chat-template EOS markers) and "\n\n\n" (three consecutive
                # newlines essentially never occurs in real transcribed speech -
                # Whisper's own output is a single continuous line - so this only
                # catches the model inventing a fake follow-up turn, not real content).
                stop=stop,
            )
            content = response["choices"][0]["message"]["content"]
            result = self.clean_output(content)
            lowered_result = result.lower()
            lowered_raw = text.lower()
            normalized_raw = _normalize_contractions(lowered_raw)
            # Root cause of the "repeatedly falls back to raw text" defect: this
            # check used to fire on ANY output starting with e.g. "I'm sorry" or
            # "Here is" - including completely legitimate dictation that itself
            # starts that way ("I'm sorry I'm late", "Here is what I found"),
            # which is extremely common real speech, not a rare edge case
            # (reproduced on 6/6 everyday test sentences before this fix). Now
            # exempted exactly like CONVERSATIONAL_TRIGGERS already was: only a
            # drift phrase absent from the user's own raw input counts as drift.
            # normalized_raw additionally expands contractions ("here's" -> "here
            # is") so a legitimate grammar-fix doesn't defeat the exemption.
            drift_prefix = next(
                (p for p in DRIFT_PREFIXES
                 if lowered_result.startswith(p) and p not in lowered_raw and p not in normalized_raw),
                None,
            )
            if drift_prefix:
                logger.warning(
                    f"[FALLBACK_DEBUG] Reason: conversational drift prefix '{drift_prefix}' | "
                    f"Raw: {text!r} | Output: {result!r}"
                )
                result = fallback_format(text.strip())
                self.last_fallback_applied = True
            else:
                reason = sanity_check(text, result, mode=mode, profanity_filter=self.profanity_filter)
                if reason:
                    logger.warning(f"[FALLBACK_DEBUG] Reason: {reason} | Raw: {text!r} | Output: {result!r}")
                    result = fallback_format(text.strip())
                    self.last_fallback_applied = True
            if self.vocabulary:
                result = self.vocabulary.restore_term_casing(result)
            if mode == "polish":
                # Deterministic backstop for the prompt's LISTS rule: whatever
                # the model did, spoken enumerations that survived as prose
                # ("First, ... Second, ...") still become a real list.
                result = format_lists_in_text(result)
                if sent_a_list and _count_list_lines(result) < 2:
                    # The model flattened a list it was handed ("We fix the bug.
                    # We ship it.") - the instant formatter keeps it a list.
                    logger.warning(f"[FALLBACK_DEBUG] Reason: list flattened by the model | Output: {result!r}")
                    result = fallback_format(original_text.strip())
                    self.last_fallback_applied = True
                elif _count_bullet_lines(text) >= 2 and _count_bullet_lines(result) == 0:
                    # Handed "•" bullets, the model renumbered them (the prompt's
                    # LISTS rule is about numbered cues) - restore the dots.
                    result = _NUMBERED_LINE_RE.sub(rf"\g<1>{BULLET} ", result)
            elapsed_ms = (time.perf_counter() - t0) * 1000
            logger.info(f"Transformed [{mode}] ({len(text)} -> {len(result)} chars) in {elapsed_ms:.1f}ms.")
            if not result.strip() or result.strip() == text.strip():
                # Not necessarily a bug on its own (a guardrail fallback or an
                # already-clean input can legitimately produce this), but it's
                # exactly what "polish did nothing" looks like from the user's
                # side - worth a distinct, greppable line rather than burying
                # it in the [FALLBACK_DEBUG] warning above (which only fires
                # on an actual guardrail trip, not on a plain no-op).
                logger.warning(f"[POLISH] LLM output identical to (or empty vs.) raw input for mode '{mode}'.")
            return result
        except Exception as e:
            logger.error(f"Error during LLM transformation: {e}. Falling back to the instant formatter for this chunk.")
            self.last_fallback_applied = True
            return fallback_format(text.strip())

    @one_at_a_time
    def transform(self, raw_text: str, mode: str = "polish") -> str:
        """
        Transform raw transcript text according to a config.yaml-defined mode
        ("polish", "prompt_engineer", "bullets", "code", "raw").
        """
        self.last_fallback_applied = False
        if not raw_text or not raw_text.strip():
            return ""
        self._use_adapter(False)
        if mode == "raw" or self.llm is None:
            return apply_profanity_filter(raw_text.strip(), self.profanity_filter)

        system_prompt = self.prompts.get(mode, "")
        if not system_prompt:
            logger.warning(f"No prompt template found for mode '{mode}'. Returning raw text.")
            return apply_profanity_filter(raw_text.strip(), self.profanity_filter)

        separator = "\n" if mode == "bullets" else " "
        raw_text = apply_spoken_domains(raw_text)  # "dev dot to" -> "dev.to" before any model sees it
        return apply_profanity_filter(self._run(raw_text, mode, system_prompt, separator), self.profanity_filter)

    @one_at_a_time
    def clean(self, raw_text: str) -> str:
        """Auto-clean (src/clean_prompt.py): the light, careful-editor pass every dictation gets. One model call with a
        cached prompt; the instant formatter is used instead when there's no model or the answer fails clean_check()."""
        from src.clean_prompt import CLEAN_SYSTEM_PROMPT, build_messages

        self.last_fallback_applied = False
        text = apply_spoken_domains(raw_text or "").strip()
        if not text:
            return ""
        if self.llm is None:
            return apply_profanity_filter(fallback_format(text), self.profanity_filter)
        self._use_adapter(True)
        chunks = self._split_into_chunks(text, CLEAN_CHUNK_WORDS) if len(text.split()) > CLEAN_CHUNK_WORDS else []
        if len(chunks) > 1:  # >1 so a piece that can't be split further never calls clean() on itself again (RecursionError)
            # A long monologue is cleaned in sentence-aligned pieces so each call stays well inside the context window.
            parts, fell_back = [], False
            for chunk, joiner in chunks:
                parts.append((joiner if parts else "") + self.clean(chunk))
                fell_back = fell_back or self.last_fallback_applied
            self.last_fallback_applied = fell_back
            return "".join(parts)
        t0 = time.perf_counter()
        try:
            response = self.llm.create_chat_completion(
                messages=build_messages(text, self._with_vocabulary(CLEAN_SYSTEM_PROMPT), examples=not self.adapter_active),
                temperature=0.0, top_p=1.0, max_tokens=min(3072, int(len(text.split()) * 2.2) + 64),
                stop=["<|im_end|>", "<|endoftext|>", "\n\n\n\n"],
            )
            result = tidy_clean_output(response["choices"][0]["message"]["content"], text)
            if self.profanity_filter == "allow" and profanity_was_censored(text, result):
                # The model's training still pulls it towards dropping swear words now and then; one firm retry.
                messages = build_messages(text, self._with_vocabulary(CLEAN_SYSTEM_PROMPT) + (
                    "\n\nIMPORTANT: keep every swear word the user said, exactly where they said it."),
                    examples=not self.adapter_active)
                retry = self.llm.create_chat_completion(
                    messages=messages, temperature=0.0, top_p=1.0,
                    max_tokens=min(3072, int(len(text.split()) * 2.2) + 64), stop=["<|im_end|>", "<|endoftext|>"])
                second = tidy_clean_output(retry["choices"][0]["message"]["content"], text)
                if not profanity_was_censored(text, second):
                    result = second
            reason = clean_check(text, result)
        except Exception as e:
            result, reason = "", f"model error: {e}"
        if reason:
            logger.warning(f"[CLEAN] instant formatter used instead ({reason}) | Raw: {text!r} | Output: {result!r}")
            self.last_fallback_applied = True
            result = fallback_format(text)
        if self.vocabulary:
            result = self.vocabulary.restore_term_casing(result)
        logger.info(f"[CLEAN] {len(text.split())} -> {len(result.split())} words in {(time.perf_counter() - t0) * 1000:.0f}ms")
        return apply_profanity_filter(result, self.profanity_filter)

    @one_at_a_time
    def transform_with_prompt(self, raw_text: str, system_prompt: str, label: str = "custom") -> str:
        """The wand and the Transforms hub: rewrite `raw_text` with a transform's own prompt (from the database).
        One model call per ~350-word piece. If the answer is unusable (empty, a reply instead of a rewrite, a loop)
        the text is given back unchanged, which the wand reports as "nothing to change" instead of pasting junk."""
        self.last_fallback_applied = False
        if not raw_text or not raw_text.strip():
            return ""
        if self.llm is None or not system_prompt:
            return apply_profanity_filter(raw_text.strip(), self.profanity_filter)
        self._use_adapter(False)
        text = apply_spoken_domains(raw_text).strip()
        tone = label.startswith(("tone_", "style_")) or label in TONE_LABELS
        if tone:
            text = neutralize_profanity(text)  # swear words become neutral wording first, so no hole is left behind
        parts = []
        for chunk, joiner in self._split_into_chunks(text, CLEAN_CHUNK_WORDS):
            parts.append((joiner if parts else "") + self._rewrite(chunk, system_prompt, label))
        out = "".join(parts)
        if tone:
            out = apply_profanity_filter(out, "remove")  # safety net if a swear word still slips through
        return apply_profanity_filter(out, self.profanity_filter)

    def _rewrite(self, text: str, system_prompt: str, label: str) -> str:
        edit = label in EDIT_LABELS or label.startswith(("tone_", "style_"))
        messages = [
            {"role": "system", "content": self._with_vocabulary(system_prompt)},
            # A plain "Text:" label: the dictation-style lead-in made the model too timid to fix real errors
            # (measured: "he buyed fruit" came back unfixed with it, fixed without it).
            {"role": "user", "content": f"Text:\n{text}"},
        ]
        t0 = time.perf_counter()
        try:
            response = self.llm.create_chat_completion(
                messages=messages, temperature=0.0, top_p=1.0,
                max_tokens=min(3072, int(len(text.split()) * (2.2 if edit else 5.0)) + 256),
                stop=["<|im_end|>", "<|endoftext|>"],
            )
            out = tidy_clean_output(response["choices"][0]["message"]["content"], text, bullets=edit)
            out = re.sub(r'^"""\s*|\s*"""$', "", out).strip()
            out = strip_agreement_opener(text, out)
            reason = rewrite_check(text, out, label)
        except Exception as e:
            out, reason = "", f"model error: {e}"
        if reason:
            logger.warning(f"[REWRITE] '{label}' kept the original ({reason}) | Raw: {text!r} | Output: {out!r}")
            self.last_fallback_applied = True
            return text
        if self.vocabulary:
            out = self.vocabulary.restore_term_casing(out)
        logger.info(f"[REWRITE] '{label}' {len(text.split())} -> {len(out.split())} words in {(time.perf_counter() - t0) * 1000:.0f}ms")
        return out

    def _run(self, raw_text: str, label: str, system_prompt: str, separator: str) -> str:
        self.last_fallback_applied = False
        word_count = len(raw_text.split())
        if word_count <= LONG_FORM_WORD_THRESHOLD:
            return self._transform_chunk(raw_text, label, system_prompt)

        if label == "polish":
            # Lay out lists over the WHOLE dictation before chunking, so a list
            # (including one spoken across pauses) can't be cut in two by a
            # chunk boundary - each list becomes one block the chunker keeps whole.
            raw_text = format_lists_in_text(strip_fillers(apply_scratch_that(raw_text))) or raw_text
        chunks = self._split_into_chunks(raw_text)
        logger.info(
            f"Long-form dictation ({word_count} words) - splitting into {len(chunks)} chunk(s) "
            f"of ~{CHUNK_WORD_TARGET} words to stay well within the context window."
        )
        out = ""
        for chunk, joiner in chunks:
            result = self._transform_chunk(chunk, label, system_prompt) if chunk.strip() else ""
            if result:
                out += (joiner if out and separator == " " else (separator if out else "")) + result
        return out

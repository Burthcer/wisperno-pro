"""
Engine presets (the local LLM behind Polish/Transforms), shared by the
engine and the Settings UI - kept out of src/ui so the engine can use it
without importing any widget code.

One engine, around 4 GB of combined GPU memory with Whisper loaded, so the
app runs on common 6-8 GB laptop GPUs:

- Smart: Qwen3-4B-Instruct-2507 Q4_K_M. Measured on real dictation it follows
  the cleanup rules (lists, numbered answers, keeping your words) where the
  older presets mostly handed the text back unchanged or invented words.

Retired presets and why (full history in git before this module existed):
- Flagship (Qwen2.5-3B Q8_0): ~5.1 GB, above the VRAM target, and only
  matched Standard's measured fidelity (98.8%) while decoding ~30% slower.
- Eco (Qwen2.5-3B IQ4_XS, renamed wisperno-custom-v1.gguf): same model as
  Standard at a lower quant, no measured advantage over it, and needed a
  manually renamed download.
- Gemma 2 2B (Beta): measured slower than Turbo Flagship (no flash
  attention for Gemma-2) with no quality win.
- Turbo Flagship (Qwen2.5-1.5B Q8_0) and Standard (Qwen2.5-3B Q4_K_M), v1.8:
  on a private set of 60 real dictations the 1.5B's cleanup was further from a
  human edit than the raw transcript, caught 2 of 19 spoken lists, and copied
  prompt examples into the output; Smart replaced both.

A config still pointing at a retired preset is moved to a supported one on
the next launch (see migrate_removed_preset()).
"""

from typing import Dict, List, Optional

DEFAULT_PRESET = "smart"

MODEL_PRESETS: Dict[str, dict] = {
    "smart": {
        "label": "Smart (Recommended)",
        "description": "Qwen3 4B: the cleanest writing, real lists and numbered answers, and the wand's rewrites "
        "actually change the text. Around 1 second for a normal dictation on a laptop RTX GPU.",
        "badge": "Best Quality  |  Recommended",
        "tooltip": "The best cleanup and rewrites - the default.",
        "repo_id": "bartowski/Qwen_Qwen3-4B-Instruct-2507-GGUF",
        "filename": "Qwen_Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
        "model_path": "models/Qwen_Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
        # 36 layers x 8 KV heads: an f16 cache at 8192 tokens alone is ~1.2 GB, so a 4096 window (prompt + a
        # 350-word chunk + its answer fit easily) with a q8 cache (~0.3 GB) keeps the total around 4 GB.
        "kv_cache_quantization": True,
        "n_ctx": 4096, "flash_attn": True, "chat_style": "standard",
    },
}

# Measured by tests/benchmark_models.py against llama-cpp-python 0.3.26 (see
# BENCHMARKS.md). "gpu_total_mb" is whole-GPU memory in use during the run
# (pynvml), so it includes Windows and any other app on the GPU, not just
# Wisperno - the System Usage tab's "Wisperno" figure is the per-process one.
BENCHMARK_MATRIX: List[dict] = [
    {"key": "smart", "gpu_total_mb": 4150, "ram_mb": 2924, "tok_s": 61.5, "latency_100w_s": 1.05},  # RTX 4070 Laptop, 2026-12-05
]

REMOVED_PRESET_FALLBACKS = {}  # every retired preset (flagship, eco, gemma_beta, turbo, standard) moves to Smart



def apply_preset(llm_config, key: str) -> None:
    """Copy one preset's model settings onto an LLMConfig in place."""
    preset = MODEL_PRESETS[key]
    llm_config.repo_id = preset["repo_id"]
    llm_config.filename = preset["filename"]
    llm_config.model_path = preset["model_path"]
    llm_config.kv_cache_quantization = preset["kv_cache_quantization"]
    llm_config.n_ctx = preset["n_ctx"]
    llm_config.flash_attn = preset["flash_attn"]
    llm_config.chat_style = preset["chat_style"]


def migrate_removed_preset(app_config) -> Optional[str]:
    """If app_config names a preset that no longer exists, switch it to its
    replacement in place and return the new key; otherwise return None.
    The caller persists the change."""
    old = app_config.model_preset
    if old in MODEL_PRESETS:
        return None
    new = REMOVED_PRESET_FALLBACKS.get(old, DEFAULT_PRESET)
    app_config.model_preset = new
    apply_preset(app_config.llm, new)
    return new

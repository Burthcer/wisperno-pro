"""How much does each transform actually change text? Runs the real model over sentences full of mistakes.

Run: python scripts/eval_transforms.py [--adapter PATH] [--only grammar_correct,tone_polite]
Prints each input -> output and, per transform, how many of the samples came back changed.
"""
import argparse
import sys
import tempfile
import os
from pathlib import Path

BASE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(BASE))

SAMPLES = [
    "me and him was going to the office yesterday",
    "he go to store.yesterday he buyed fruit",
    "hey can u send me that report by friday kinda need it",
    "i dont think its gonna work, the thing keeps crashing and nobody knows why",
    "their going to meet we're the boss said, and its a long way",
    "give me the numbers now. this is taking forever and i am tired of waiting",
    "she dont like the new design but we has no time to change it",
    "i seen the email you sended yesterday and i will of replied sooner",
]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--adapter", default="", help="path of a LoRA adapter to load (default: the repo config, usually none)")
    ap.add_argument("--only", default="", help="comma list of transform ids")
    args = ap.parse_args()

    from src.config import load_config
    from src.database import WispernoDB
    from src.transformer import Transformer

    config = load_config()
    if args.adapter:
        config.llm.lora_path = args.adapter
    t = Transformer(config=config.llm, prompts=config.prompts)
    if t.llm is None:
        sys.exit("No model on disk.")
    print(f"adapter active: {t.adapter_active}")
    fd, path = tempfile.mkstemp(suffix=".db")
    os.close(fd)
    os.unlink(path)
    db = WispernoDB(path)
    want = {x for x in args.only.split(",") if x}
    rows = [r for r in db.list_transforms() if not want or r["id"] in want]
    for row in rows:
        label = row["id"]
        changed = 0
        print(f"\n=== {row['title']} ({label}) ===")
        for s in SAMPLES:
            out = t.transform_with_prompt(s, row["system_prompt"], label=label)
            same = out.strip().lower().rstrip(".") == s.strip().lower().rstrip(".")
            changed += not same
            print(f"{'  same' if same else '  DIFF'} | {s}\n         -> {out!r}")
        print(f"--> {changed}/{len(SAMPLES)} changed")
    db.close()


if __name__ == "__main__":
    main()

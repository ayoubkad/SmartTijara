"""Download into a resumable build cache; export only one public model revision."""
import argparse
import os
from pathlib import Path
import re
import shutil
import threading
import time

MODEL_ID = "intfloat/multilingual-e5-base"
CACHE_REPO = "models--intfloat--multilingual-e5-base"


def report_progress(cache, stop):
    started = time.monotonic()
    while not stop.wait(30):
        size = 0
        for path in cache.rglob("*"):
            try:
                if path.is_file() and not path.is_symlink():
                    size += path.stat().st_size
            except OSError:
                # A completed download may be renamed during this observation.
                continue
        print(f"Embedding cache: {size / 1024 ** 2:.1f} MiB on disk; "
              f"elapsed {time.monotonic() - started:.0f}s.", flush=True)


def export_snapshot(cache, revision, output):
    repo = cache / "hub" / CACHE_REPO
    snapshot = repo / "snapshots" / revision
    if not (snapshot / "model.safetensors").is_file():
        raise RuntimeError("Complete pinned safetensors weights are required.")
    destination = output / "hub" / CACHE_REPO
    # Dereference completed blob links. Partial downloads, other revisions,
    # locks and HF credentials never enter the runtime image.
    shutil.copytree(snapshot, destination / "snapshots" / revision,
                    symlinks=False)
    missing = repo / ".no_exist" / revision
    if missing.is_dir():
        shutil.copytree(missing, destination / ".no_exist" / revision,
                        symlinks=False)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--revision", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.revision):
        parser.error("A complete pinned model commit is required.")
    cache = Path(os.environ.get("HF_HOME", str(Path.home() / ".cache/huggingface")))
    stop = threading.Event()
    thread = threading.Thread(target=report_progress, args=(cache, stop), daemon=True)
    thread.start()
    try:
        from sentence_transformers import SentenceTransformer
        print("Preparing pinned public embedding model; cached downloads are reused.", flush=True)
        SentenceTransformer(MODEL_ID, revision=args.revision, device="cpu")
        export_snapshot(cache, args.revision, args.output)
        print("Pinned model snapshot exported for offline runtime.", flush=True)
    except Exception as error:
        # Provider errors may include temporary signed URLs; log the type only.
        print("Embedding model preparation failed:", type(error).__name__, flush=True)
        return 1
    finally:
        stop.set()
        thread.join(timeout=1)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

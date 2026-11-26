"""Verify the image export boundary without downloading or loading a model."""
from pathlib import Path
import tempfile
import unittest

from scripts.cache_embedding_model import CACHE_REPO, export_snapshot


class ModelCacheExportTests(unittest.TestCase):
    def test_export_preserves_pinned_files_without_secrets_or_partial_downloads(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = Path(directory)
            cache = folder / "cache"
            repo = cache / "hub" / CACHE_REPO
            revision = "a" * 40
            snapshot = repo / "snapshots" / revision
            snapshot.mkdir(parents=True)
            blobs = repo / "blobs"
            blobs.mkdir()
            (blobs / "complete").write_bytes(b"synthetic model")
            (blobs / "unfinished.incomplete").write_bytes(b"partial")
            (snapshot / "model.safetensors").symlink_to(blobs / "complete")
            (snapshot / "modules.json").write_text("[]")
            pooling = snapshot / "1_Pooling"
            pooling.mkdir()
            (pooling / "config.json").write_text("{}")
            missing = repo / ".no_exist" / revision
            missing.mkdir(parents=True)
            (missing / "config_sentence_transformers.json").touch()
            (cache / "token").write_text("synthetic credential must remain outside image")
            other = repo / "snapshots" / ("b" * 40)
            other.mkdir()
            (other / "model.safetensors").write_bytes(b"different model")

            output = folder / "export"
            export_snapshot(cache, revision, output)
            exported = output / "hub" / CACHE_REPO / "snapshots" / revision
            weights = exported / "model.safetensors"
            self.assertEqual(weights.read_bytes(), b"synthetic model")
            self.assertFalse(weights.is_symlink())
            self.assertTrue((exported / "1_Pooling/config.json").is_file())
            self.assertTrue((output / "hub" / CACHE_REPO / ".no_exist" / revision /
                             "config_sentence_transformers.json").is_file())
            self.assertFalse(any(path.name in {"token", "blobs", "unfinished.incomplete", "b" * 40}
                                 for path in output.rglob("*")))
            # Export never modifies the reusable download cache.
            self.assertTrue((blobs / "unfinished.incomplete").is_file())

    def test_incomplete_weights_cannot_produce_a_runtime_export(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = Path(directory)
            output = folder / "export"
            with self.assertRaises(RuntimeError):
                export_snapshot(folder / "cache", "a" * 40, output)
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()

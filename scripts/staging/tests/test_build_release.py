"""Check provenance before any image build using synthetic Git/Docker boundaries."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from validate_template import ROOT, fixture_values


class BuildProvenanceTests(unittest.TestCase):
    def test_only_clean_source_with_matching_commit_tags_can_build(self):
        with tempfile.TemporaryDirectory(prefix="smarttijara-build-proof-") as directory:
            folder = Path(directory)
            values = fixture_values()
            env_file = folder / "staging.env"
            env_file.write_text("".join(f"{key}={value}\n" for key, value in values.items()))
            env_file.chmod(0o600)
            resolved = subprocess.run(["docker", "compose", "--env-file", str(env_file), "-f",
                                       str(ROOT / "docker-compose.staging.yml"), "config", "--format", "json"],
                                      capture_output=True, text=True, check=True)
            config = json.loads(resolved.stdout)
            config_path = folder / "config.json"
            config_path.write_text(json.dumps(config))
            (folder / "git").write_text("""#!/usr/bin/env python3
import sys
from pathlib import Path
folder=Path(""" + repr(str(folder)) + """)
if 'status' in sys.argv:
    print(' M synthetic-file' if (folder/'dirty').exists() else '',end='')
elif 'rev-parse' in sys.argv:
    print('a'*40)
else:
    sys.exit(1)
""")
            (folder / "git").chmod(0o700)
            (folder / "docker").write_text("""#!/usr/bin/env python3
import sys
from pathlib import Path
folder=Path(""" + repr(str(folder)) + """)
if 'config' in sys.argv:
    print((folder/'config.json').read_text())
elif 'build' in sys.argv:
    (folder/'build-called').touch()
else:
    sys.exit(1)
""")
            (folder / "docker").chmod(0o700)
            environment = {**os.environ, "PATH": str(folder) + os.pathsep + os.environ["PATH"],
                           "STAGING_ENV_FILE": str(env_file)}

            def build():
                return subprocess.run(["bash", str(ROOT / "scripts/staging/staging.sh"), "build"],
                                      env=environment, capture_output=True, text=True)

            self.assertEqual(build().returncode, 0)
            self.assertTrue((folder / "build-called").exists())
            (folder / "build-called").unlink()
            (folder / "dirty").touch()
            self.assertNotEqual(build().returncode, 0)
            self.assertFalse((folder / "build-called").exists())
            (folder / "dirty").unlink()
            for image in ("ghcr.io/synthetic/web:" + "b" * 40,
                          "ghcr.io/synthetic/web@sha256:" + "b" * 64):
                config["services"]["web-widget"]["image"] = image
                config_path.write_text(json.dumps(config))
                with self.subTest(image=image):
                    self.assertNotEqual(build().returncode, 0)
                    self.assertFalse((folder / "build-called").exists())


if __name__ == "__main__":
    unittest.main()

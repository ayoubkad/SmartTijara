"""Regression checks for startup, existing buckets, races, and real failures."""
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "init_langfuse_bucket.sh"
AWS_STUB = r'''
import os
from pathlib import Path
import sys
root = Path(os.environ["AWS_STUB_STATE"])
args = sys.argv[1:]
if args[0] == "configure":
    raise SystemExit(0)
op = args[args.index("s3api") + 1]
with (root / "calls").open("a") as stream:
    stream.write(op + "\n")
scenario = os.environ["AWS_STUB_SCENARIO"]
if op == "list-buckets":
    marker = root / "listed"
    failed_once = marker.exists()
    marker.touch()
    raise SystemExit(1 if scenario == "unready" or (scenario == "retry" and not failed_once) else 0)
if op == "head-bucket":
    raise SystemExit(0 if (root / "bucket").exists() else 1)
if op == "create-bucket":
    if scenario == "denied":
        raise SystemExit(1)
    (root / "bucket").touch()
    raise SystemExit(1 if scenario == "race" else 0)
raise SystemExit(2)
'''


class MinioInitTests(unittest.TestCase):
    def run_init(self, scenario="create", existing=False, credentials=True):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            stub = root / "aws"
            stub.write_text(f"#!{sys.executable}\n" + AWS_STUB)
            stub.chmod(0o755)
            if existing:
                (root / "bucket").touch()
            access_key = secrets.token_hex(16)
            secret_key = secrets.token_hex(32)
            env = dict(os.environ, PATH=f"{root}{os.pathsep}{os.environ['PATH']}",
                       AWS_ACCESS_KEY_ID=access_key if credentials else "",
                       AWS_SECRET_ACCESS_KEY=secret_key,
                       MINIO_ENDPOINT="http://minio:9000", LANGFUSE_BUCKET="langfuse",
                       MINIO_INIT_MAX_ATTEMPTS="2", MINIO_INIT_RETRY_SECONDS="0",
                       AWS_STUB_STATE=str(root), AWS_STUB_SCENARIO=scenario)
            result = subprocess.run(["sh", str(SCRIPT)], env=env, capture_output=True,
                                    text=True, timeout=10)
            calls_file = root / "calls"
            calls = calls_file.read_text().splitlines() if calls_file.exists() else []
            output = result.stdout + result.stderr
            self.assertNotIn(access_key, output)
            self.assertNotIn(secret_key, output)
            return result, calls

    def test_creates_bucket_and_verifies_access(self):
        result, calls = self.run_init()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, ["list-buckets", "head-bucket", "create-bucket", "head-bucket"])

    def test_existing_bucket_is_idempotent(self):
        result, calls = self.run_init(existing=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("create-bucket", calls)

    def test_waits_for_authenticated_readiness(self):
        result, calls = self.run_init("retry")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls.count("list-buckets"), 2)

    def test_readiness_timeout_fails(self):
        result, calls = self.run_init("unready")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, ["list-buckets", "list-buckets"])

    def test_creation_errors_are_not_ignored(self):
        result, _ = self.run_init("denied")
        self.assertNotEqual(result.returncode, 0)

    def test_concurrent_creation_requires_verified_bucket(self):
        result, calls = self.run_init("race")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls[-2:], ["head-bucket", "head-bucket"])

    def test_missing_credentials_fail_before_any_request(self):
        result, calls = self.run_init(credentials=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, [])


if __name__ == "__main__":
    unittest.main()

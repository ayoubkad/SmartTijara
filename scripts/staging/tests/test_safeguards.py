import copy
import importlib.util
from pathlib import Path
import tempfile
import unittest

from validate_template import ROOT, fixture_values

spec = importlib.util.spec_from_file_location("staging_validate", ROOT / "scripts/staging/validate.py")
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)


class SafeguardTests(unittest.TestCase):
    def guard(self, **changes):
        values = fixture_values()
        values.update(changes)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "staging.env"
            path.write_text("".join(f"{key}={value}\n" for key, value in values.items()))
            path.chmod(0o600)
            return validator.read_guard_values(path)

    def test_production_and_temporary_domains_are_refused(self):
        cases = [{"STAGING_ENVIRONMENT": "production"}, {"POSTGRES_DB": "smarttijara_db"},
                 {"STAGING_HOSTNAME": "staging.trycloudflare.com"}, {"STAGING_HOSTNAME": "staging.example.invalid"},
                 {"STAGING_HOSTNAME": "app.example.com"}, {"STAGING_ALLOWED_CIDRS": "0.0.0.0/0"},
                 {"STAGING_ALLOWED_CIDRS": "::/0"}, {"STAGING_ALLOWED_CIDRS": ""}]
        for changes in cases:
            with self.subTest(changes=changes), self.assertRaises(validator.ValidationError):
                self.guard(**changes)

    def test_environment_file_permissions_are_enforced(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "staging.env"
            path.write_text("STAGING_ENVIRONMENT=staging\n")
            path.chmod(0o644)
            with self.assertRaises(validator.ValidationError):
                validator.read_guard_values(path)

    def test_only_commit_or_digest_images_are_accepted(self):
        self.assertTrue(validator.valid_image("ghcr.io/example/api:" + "a" * 40))
        self.assertTrue(validator.valid_image("ghcr.io/example/api@sha256:" + "b" * 64))
        for reference in ("api:latest", "api:main", "api:" + "a" * 7, "api:" + "a" * 40 + "\nEVIL=1"):
            self.assertFalse(validator.valid_image(reference))

    def test_host_environment_cannot_override_staging_configuration(self):
        import os
        from unittest.mock import patch
        with patch.dict(os.environ, {"POSTGRES_DB": "production", "COMPOSE_FILE": "docker-compose.prod.yml",
                                     "COMPOSE_PROJECT_NAME": "production", "IG_APP_SECRET": "synthetic"}):
            for key in ("POSTGRES_DB", "COMPOSE_FILE", "COMPOSE_PROJECT_NAME", "IG_APP_SECRET"):
                self.assertNotIn(key, validator.compose_environment())

    def test_actual_resolved_stack_rejects_exposure_and_shared_storage(self):
        import json
        import subprocess
        values = fixture_values()
        guards = self.guard()
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "staging.env"
            path.write_text("".join(f"{key}={value}\n" for key, value in values.items()))
            path.chmod(0o600)
            result = subprocess.run(["docker", "compose", "--env-file", str(path), "-f",
                                     str(ROOT / "docker-compose.staging.yml"), "config", "--format", "json"],
                                    env=validator.compose_environment(), capture_output=True, text=True, check=True)
            config = json.loads(result.stdout)
        validator.audit_config(config, guards)
        for service, mutation in [("redis", {"ports": [{"target": 6379, "published": "6379"}]}),
                                  ("api-gateway", {"container_name": "production-api"}),
                                  ("fastapi", {"privileged": True})]:
            invalid = copy.deepcopy(config)
            invalid["services"][service].update(mutation)
            with self.subTest(service=service), self.assertRaises(validator.ValidationError):
                validator.audit_config(invalid, guards)
        invalid = copy.deepcopy(config)
        invalid["volumes"]["postgres_data"]["name"] = "production_postgres_data"
        with self.assertRaises(validator.ValidationError):
            validator.audit_config(invalid, guards)


if __name__ == "__main__":
    unittest.main()

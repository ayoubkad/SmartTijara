"""Ensure optional integrations cannot break core configuration/startup graphs."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]


class ComposeProfileTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.env_path = Path(self.temp.name) / ".env"
        subprocess.run([sys.executable, str(ROOT / "scripts/infra/create_ci_env.py"), str(self.env_path)],
                       check=True, capture_output=True, text=True)
        self.env = dict(os.environ, SMARTTIJARA_CI_ENV_FILE=str(self.env_path), COMPOSE_PROFILES="")
        # Tests must not inherit developer or provider credentials from the shell.
        variables = [line.split("=", 1)[0] for line in self.env_path.read_text().splitlines()]
        for key in list(self.env):
            if key in variables or key.startswith(("LANGFUSE_", "FIRECRAWL_")):
                del self.env[key]
        self.compose = ["docker", "compose", "--env-file", str(self.env_path),
                        "-f", str(ROOT / "docker-compose.yml"),
                        "-f", str(ROOT / "docker-compose.ci.yml")]

    def model(self, extra=()):
        result = subprocess.run(self.compose + list(extra) + ["config", "--format", "json"],
                                cwd=ROOT, env=self.env, capture_output=True, text=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def test_core_configures_without_optional_credentials_or_disabled_dependencies(self):
        model = self.model()
        self.assertEqual(set(model["services"]), {"postgres", "redis", "api-gateway", "vector-index",
                                                "fastapi", "fastapi-worker", "web-widget", "evolution"})
        for name, service in model["services"].items():
            for dependency, config in service.get("depends_on", {}).items():
                self.assertTrue(dependency in model["services"] or not config.get("required", True),
                                f"{name} requires disabled {dependency}")
        self.assertEqual(model["services"]["vector-index"]["depends_on"]["api-gateway"]["condition"],
                         "service_healthy")

    def test_optional_infrastructure_waits_for_its_own_secret_check(self):
        model = self.model(["--profile", "crawl", "--profile", "observability"])
        for name in ["langfuse-postgres", "clickhouse", "langfuse-minio"]:
            self.assertEqual(model["services"][name]["depends_on"]["observability-secrets"]["condition"],
                             "service_completed_successfully")
        for name in ["firecrawl-redis", "firecrawl-rabbitmq", "firecrawl-nuq-postgres", "firecrawl-playwright"]:
            self.assertEqual(model["services"][name]["depends_on"]["crawl-secrets"]["condition"],
                             "service_completed_successfully")
        self.assertFalse(model["services"]["observability-secrets"]["environment"]["LANGFUSE_NEXTAUTH_SECRET"])

    def test_missing_core_secret_fails_configuration(self):
        self.env_path.write_text("\n".join(line for line in self.env_path.read_text().splitlines()
                                            if not line.startswith("SMARTTIJARA_INTERNAL_API_SECRET=")) + "\n")
        result = subprocess.run(self.compose + ["config", "--quiet"], cwd=ROOT, env=self.env,
                                capture_output=True, text=True, timeout=20)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("SMARTTIJARA_INTERNAL_API_SECRET must be configured", result.stderr)

    def test_production_forces_secure_cookies_and_keeps_gpu_optional(self):
        model = self.model(["-f", str(ROOT / "docker-compose.prod.yml")])
        self.assertEqual(model["services"]["api-gateway"]["environment"]["SMARTTIJARA_AUTH_COOKIE_SECURE"], "true")
        self.assertEqual(model["services"]["fastapi"]["environment"]["ENVIRONMENT"], "production")
        self.assertNotIn("vllm-server", model["services"])
        self.assertNotIn("chromadb", model["services"]["fastapi"]["depends_on"])


if __name__ == "__main__":
    unittest.main()

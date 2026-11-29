"""Exercise script state/failure boundaries with a fake Docker CLI; no deployment."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from validate_template import ROOT, fixture_values


class ReleaseFlowTests(unittest.TestCase):
    def test_rollout_rollback_and_failure_preserve_known_good_state(self):
        with tempfile.TemporaryDirectory(prefix="smarttijara-script-proof-") as directory:
            folder = Path(directory)
            env_file = folder / "staging.env"
            values = fixture_values()
            env_file.write_text("".join(f"{key}={value}\n" for key, value in values.items()))
            env_file.chmod(0o600)
            result = subprocess.run(["docker", "compose", "--env-file", str(env_file), "-f",
                                     str(ROOT / "docker-compose.staging.yml"), "config", "--format", "json"],
                                    capture_output=True, text=True, check=True)
            config_path = folder / "config.json"
            config_path.write_text(result.stdout)
            fake = folder / "docker"
            fake.write_text("""#!/usr/bin/env python3
import sys,json
from pathlib import Path
folder=Path(""" + repr(str(folder)) + """)
args=sys.argv[1:]
with (folder/'commands.log').open('a') as log: log.write(json.dumps(args)+'\\n')
if 'config' in args:
    config=json.loads((folder/'config.json').read_text())
    indices=[i for i,x in enumerate(args) if x=='--env-file']
    if len(indices)>1:
        images=dict(line.split('=',1) for line in Path(args[indices[-1]+1]).read_text().splitlines())
        for name,key in [('api-gateway','STAGING_API_IMAGE'),('fastapi','STAGING_AI_IMAGE'),('web-widget','STAGING_WEB_IMAGE')]:config['services'][name]['image']=images[key]
    print(json.dumps(config))
elif 'up' in args and (folder/'fail-up').exists():
    sys.exit(1)
elif 'exec' in args:
    if any('pg_dump' in value for value in args):print('SYNTHETIC-DUMP-ONLY')
    elif any('json_build_object' in value for value in args):print('{"user_tables":2}')
    elif any('SELECT count' in value for value in args):print('0')
    elif any('redis-cli ping' in value for value in args):print('PONG')
""")
            fake.chmod(0o700)
            environment = {**os.environ, "PATH": str(folder) + os.pathsep + os.environ["PATH"],
                           "STAGING_ENV_FILE": str(env_file), "STAGING_STATE_DIR": str(folder / "state")}

            def release(command, *args):
                return subprocess.run(["bash", str(ROOT / "scripts/staging/staging.sh"), command, *args],
                                      env=environment, capture_output=True, text=True)

            images_a = [values[key] for key in ("STAGING_API_IMAGE", "STAGING_AI_IMAGE", "STAGING_WEB_IMAGE")]
            images_b = [image.replace("a" * 40, "b" * 40) for image in images_a]
            self.assertEqual(release("deploy", *images_a).returncode, 0)
            self.assertEqual(release("deploy", *images_b).returncode, 0)
            current = folder / "state/current.images.env"
            self.assertIn("b" * 40, current.read_text())
            self.assertNotEqual(release("rollback").returncode, 0)
            self.assertEqual(release("rollback", "--schema-compatible").returncode, 0)
            self.assertIn("a" * 40, current.read_text())
            previous_content = current.read_text()
            (folder / "fail-up").touch()
            self.assertNotEqual(release("deploy", *images_b).returncode, 0)
            self.assertEqual(current.read_text(), previous_content)
            self.assertFalse((folder / "state/deploy.lock").exists())
            commands = [json.loads(line) for line in (folder / "commands.log").read_text().splitlines()]
            self.assertFalse(any("down" in command or "--volumes" in command or "prune" in command for command in commands))
            ups = [command for command in commands if "up" in command]
            self.assertTrue(ups)
            self.assertTrue(all("--remove-orphans" in command for command in ups))


if __name__ == "__main__":
    unittest.main()

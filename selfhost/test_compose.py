import json
import os
from pathlib import Path
import shutil
import subprocess
import unittest

ROOT = Path(__file__).resolve().parent.parent


def server_environment(**settings):
    """What Compose gives the server container with these `.env` settings."""
    environment = {"PATH": os.environ["PATH"], "HOME": os.environ.get("HOME", "/root"), **settings}
    result = subprocess.run(
        ["docker", "compose", "--env-file", os.devnull, "-f", str(ROOT / "compose.yaml"),
         "config", "--format", "json"],
        cwd=ROOT, env=environment, capture_output=True, text=True, check=True)
    return json.loads(result.stdout)["services"]["comma"]["environment"]


@unittest.skipUnless(shutil.which("docker"), "needs the Docker CLI")
class ComposeTest(unittest.TestCase):
    def test_computers_enroll_at_the_public_api_origin(self):
        self.assertEqual(server_environment()["COMMA_STATION_ORIGIN"], "http://localhost:8081")
        self.assertEqual(server_environment(COMMA_API_URL="https://api.example.com")["COMMA_STATION_ORIGIN"],
                         "https://api.example.com")
        self.assertEqual(
            server_environment(COMMA_API_URL="https://api.example.com",
                               COMMA_STATION_ORIGIN="https://computers.example.com")["COMMA_STATION_ORIGIN"],
            "https://computers.example.com")

    def test_a_computer_release_of_your_own_reaches_the_server(self):
        settings = {
            "COMMA_STATION_RELEASE_MANIFEST_URL": "https://releases.example.com/latest.json",
            "COMMA_STATION_RELEASE_BASE_URL": "https://releases.example.com",
            "COMMA_STATION_RELEASE_MANIFEST": '{"version":"1.0.0"}',
            "COMMA_STATION_RELAY_URLS": "https://relay.example.com./",
        }
        environment = server_environment(**settings)
        for name, value in settings.items():
            self.assertEqual(environment[name], value)


if __name__ == "__main__":
    unittest.main()

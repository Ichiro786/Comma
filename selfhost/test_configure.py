"""Configuration safety tests; run with python3 -m unittest discover -s selfhost."""
import json
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).with_name("configure.py")


class ConfigureTest(unittest.TestCase):
    def run_configure(self, directory, **environment):
        with patch.dict(os.environ, {"COMMA_CONFIG_DIR": directory, **environment}, clear=True):
            with patch("os.chown"):
                runpy.run_path(str(SCRIPT))

    def test_reconfiguration_preserves_database_and_encryption_secrets(self):
        with tempfile.TemporaryDirectory() as directory:
            self.run_configure(directory)
            root = Path(directory)
            original = (root / "secrets.json").read_bytes()
            before = json.loads((root / "config.json").read_text())
            self.run_configure(directory, COMMA_LLM_MODEL="new-model", COMMA_LLM_API_KEY="example-key")
            after = json.loads((root / "config.json").read_text())
            self.assertEqual((root / "secrets.json").read_bytes(), original)
            self.assertEqual(before["subscription_proxy"], after["subscription_proxy"])
            self.assertEqual(before["comma"]["database"], after["comma"]["database"])
            self.assertEqual(after["llm"]["default_template"]["model"], "new-model")

    def test_public_instance_requires_https_and_keeps_signup_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(SystemExit, "HTTPS"):
                self.run_configure(directory, COMMA_PUBLIC_URL="http://comma.example.com")
            self.run_configure(directory, COMMA_PUBLIC_URL="https://app.example.com",
                               COMMA_API_URL="https://api.example.com",
                               COMMA_ADMIN_URL="https://admin.example.com",
                               COMMA_SALIX_URL="https://salix.example.com",
                               COMMA_OWNER_EMAIL="owner@example.com", COMMA_SMTP_HOST="smtp.example.com")
            config = json.loads((Path(directory) / "config.json").read_text())
            self.assertFalse(config["comma"]["auth"]["auto_create_users"])
            self.assertEqual(config["comma"]["selfhost"]["owner_email"], "owner@example.com")
            self.assertEqual(config["comma"]["email"]["smtp"]["tls"], "always")

    def generate(self, **environment):
        with tempfile.TemporaryDirectory() as directory:
            self.run_configure(directory, **environment)
            return json.loads((Path(directory) / "config.json").read_text())

    def test_without_a_model_key_there_is_no_instance_model(self):
        self.assertEqual(self.generate()["llm"], {})
        # The names and limits alone do not make one: a template without a key stops provisioning.
        self.assertEqual(self.generate(COMMA_LLM_MODEL="gpt-4.1", COMMA_LLM_API_KEY="  ")["llm"], {})

    def test_a_model_key_names_the_instance_model(self):
        template = self.generate(COMMA_LLM_API_KEY="example-key", COMMA_LLM_MODEL="example-model",
                                 COMMA_LLM_BASE_URL="https://llm.example.com/v1")["llm"]["default_template"]
        self.assertEqual(template["model"], "example-model")
        self.assertEqual(template["provider_config"]["base_url"], "https://llm.example.com/v1")
        self.assertEqual(template["provider_config"]["api_key"], "example-key")

    def test_google_sign_in_is_off_until_a_client_is_set(self):
        config = self.generate()
        self.assertNotIn("google_auth", config["comma"])
        self.assertNotIn("oauth", config)

    def test_google_sign_in_takes_the_web_and_android_clients(self):
        config = self.generate(
            COMMA_GOOGLE_WEB_CLIENT_ID="web.apps.googleusercontent.com",
            COMMA_GOOGLE_ANDROID_CLIENT_IDS=" first.apps.googleusercontent.com, second.apps.googleusercontent.com ")
        self.assertEqual(config["comma"]["google_auth"], {
            "web_client_id": "web.apps.googleusercontent.com",
            "android_client_ids": ["first.apps.googleusercontent.com", "second.apps.googleusercontent.com"]})

    def test_google_sign_in_on_the_web_alone(self):
        config = self.generate(COMMA_GOOGLE_WEB_CLIENT_ID="web.apps.googleusercontent.com")
        self.assertEqual(config["comma"]["google_auth"], {"web_client_id": "web.apps.googleusercontent.com"})

    def test_android_sign_in_needs_the_web_client(self):
        with self.assertRaisesRegex(SystemExit, "COMMA_GOOGLE_WEB_CLIENT_ID"):
            self.generate(COMMA_GOOGLE_ANDROID_CLIENT_IDS="android.apps.googleusercontent.com")

    def test_the_plugin_client_returns_to_salix(self):
        config = self.generate(COMMA_GOOGLE_PLUGIN_CLIENT_ID="plugin.apps.googleusercontent.com",
                               COMMA_GOOGLE_PLUGIN_CLIENT_SECRET="example-secret")
        self.assertEqual(config["oauth"]["google"], {
            "client_id": "plugin.apps.googleusercontent.com", "client_secret": "example-secret",
            "redirect_uri": "http://localhost:4000/v1/oauth/google/callback"})

    def test_the_plugin_redirect_and_scopes_can_be_set(self):
        scope = "https://www.googleapis.com/auth/gmail.readonly"
        google = self.generate(
            COMMA_GOOGLE_PLUGIN_CLIENT_ID="plugin.apps.googleusercontent.com",
            COMMA_GOOGLE_PLUGIN_CLIENT_SECRET="example-secret",
            COMMA_GOOGLE_PLUGIN_REDIRECT_URI="https://api.example.com/v1/oauth/google/callback",
            COMMA_GOOGLE_PLUGIN_SCOPES=scope)["oauth"]["google"]
        self.assertEqual(google["redirect_uri"], "https://api.example.com/v1/oauth/google/callback")
        self.assertEqual(google["scopes"], [scope])

    def test_a_half_set_or_unusable_plugin_client_is_refused(self):
        client = {"COMMA_GOOGLE_PLUGIN_CLIENT_ID": "plugin", "COMMA_GOOGLE_PLUGIN_CLIENT_SECRET": "example-secret"}
        for environment, message in (
                ({"COMMA_GOOGLE_PLUGIN_CLIENT_ID": "plugin"}, "together"),
                ({**client, "COMMA_GOOGLE_PLUGIN_REDIRECT_URI": "http://api.example.com/v1/oauth/google/callback"},
                 "HTTPS"),
                ({**client, "COMMA_GOOGLE_PLUGIN_REDIRECT_URI": "https://api.example.com/elsewhere"}, "HTTPS"),
                ({**client, "COMMA_GOOGLE_PLUGIN_SCOPES": "email"}, "googleapis")):
            with self.assertRaisesRegex(SystemExit, message):
                self.generate(**environment)

    def test_the_github_client_returns_to_salix(self):
        config = self.generate(COMMA_GITHUB_PLUGIN_CLIENT_ID="github-client",
                               COMMA_GITHUB_PLUGIN_CLIENT_SECRET="example-secret")
        self.assertEqual(config["oauth"], {"github": {
            "client_id": "github-client", "client_secret": "example-secret",
            "redirect_uri": "http://localhost:4000/v1/oauth/github/callback"}})

    def test_github_and_google_clients_stand_together(self):
        config = self.generate(
            COMMA_GOOGLE_PLUGIN_CLIENT_ID="plugin.apps.googleusercontent.com",
            COMMA_GOOGLE_PLUGIN_CLIENT_SECRET="google-secret",
            COMMA_GITHUB_PLUGIN_CLIENT_ID="github-client",
            COMMA_GITHUB_PLUGIN_CLIENT_SECRET="github-secret",
            COMMA_GITHUB_PLUGIN_REDIRECT_URI="https://api.example.com/v1/oauth/github/callback")["oauth"]
        self.assertEqual(config["github"]["redirect_uri"], "https://api.example.com/v1/oauth/github/callback")
        self.assertEqual(config["github"]["client_secret"], "github-secret")
        self.assertEqual(config["google"]["client_secret"], "google-secret")

    def test_a_half_set_or_unusable_github_client_is_refused(self):
        client = {"COMMA_GITHUB_PLUGIN_CLIENT_ID": "github", "COMMA_GITHUB_PLUGIN_CLIENT_SECRET": "example-secret"}
        for environment, message in (
                ({"COMMA_GITHUB_PLUGIN_CLIENT_ID": "github"}, "together"),
                ({"COMMA_GITHUB_PLUGIN_CLIENT_SECRET": "example-secret"}, "together"),
                ({**client, "COMMA_GITHUB_PLUGIN_REDIRECT_URI": "http://api.example.com/v1/oauth/github/callback"},
                 "HTTPS"),
                ({**client, "COMMA_GITHUB_PLUGIN_REDIRECT_URI": "https://api.example.com/v1/oauth/google/callback"},
                 "HTTPS")):
            with self.assertRaisesRegex(SystemExit, message):
                self.generate(**environment)

    def test_corrupt_secret_store_is_not_replaced(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "secrets.json"
            path.write_text("broken")
            with self.assertRaises(json.JSONDecodeError):
                self.run_configure(directory)
            self.assertEqual(path.read_text(), "broken")

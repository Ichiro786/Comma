"""Preflight tests against a real Caddy; run with CADDY=/path/to/caddy python3 -m unittest discover -s selfhost."""
import http.server
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
from urllib.error import HTTPError
from urllib.request import Request, urlopen

CADDYFILE = Path(__file__).with_name("Caddyfile")
CADDY = os.environ.get("CADDY") or shutil.which("caddy")
WEB, ADMIN = "https://app.example.com", "https://admin.example.com"


class Api(http.server.BaseHTTPRequestHandler):
    """Stands for the Comma API, which refuses a request without a session."""

    def do_OPTIONS(self):
        self.send_response(401)
        self.end_headers()

    do_GET = do_OPTIONS

    def log_message(self, *args):
        pass


@unittest.skipUnless(CADDY, "needs the caddy binary")
class PreflightTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.api = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Api)
        threading.Thread(target=cls.api.serve_forever, daemon=True).start()
        cls.directory = tempfile.TemporaryDirectory()
        config = Path(cls.directory.name) / "Caddyfile"
        text = CADDYFILE.read_text().replace("comma:4200", "127.0.0.1:%d" % cls.api.server_port)
        config.write_text("{\n    admin off\n}\n" + text)
        cls.caddy = subprocess.Popen(
            [CADDY, "run", "--config", str(config), "--adapter", "caddyfile"],
            env={**os.environ, "COMMA_PUBLIC_URL": WEB, "COMMA_ADMIN_URL": ADMIN,
                 "XDG_DATA_HOME": cls.directory.name, "XDG_CONFIG_HOME": cls.directory.name},
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(100):
            try:
                cls.ask("GET", WEB)
                return
            except OSError:
                time.sleep(0.1)
        raise AssertionError("Caddy did not start")

    @classmethod
    def tearDownClass(cls):
        cls.caddy.terminate()
        cls.caddy.wait(timeout=10)
        cls.api.shutdown()
        cls.api.server_close()
        cls.directory.cleanup()

    @staticmethod
    def ask(method, origin, preflight=False):
        headers = {"Origin": origin}
        if preflight:
            headers["Access-Control-Request-Method"] = "POST"
            headers["Access-Control-Request-Headers"] = "content-type,x-comma-session-transport"
        request = Request("http://127.0.0.1:8081/v1/comma/me/bootstrap", method=method, headers=headers)
        try:
            with urlopen(request, timeout=5) as response:
                return response.status, response.headers
        except HTTPError as error:
            return error.code, error.headers

    def test_web_and_admin_preflights_are_answered(self):
        for origin in (WEB, ADMIN):
            status, headers = self.ask("OPTIONS", origin, preflight=True)
            self.assertEqual(status, 204)
            self.assertEqual(headers["Access-Control-Allow-Origin"], origin)
            self.assertEqual(headers["Access-Control-Allow-Credentials"], "true")
            self.assertIn("x-comma-session-transport", headers["Access-Control-Allow-Headers"])

    def test_another_origin_is_left_to_the_api(self):
        status, headers = self.ask("OPTIONS", "https://elsewhere.example", preflight=True)
        self.assertEqual(status, 401)
        self.assertIsNone(headers["Access-Control-Allow-Origin"])

    def test_a_request_that_is_not_a_preflight_reaches_the_api(self):
        self.assertEqual(self.ask("GET", WEB)[0], 401)
        self.assertEqual(self.ask("OPTIONS", WEB)[0], 401)


if __name__ == "__main__":
    unittest.main()

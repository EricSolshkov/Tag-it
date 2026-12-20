"""Exercise private pairing and check the two release ZIPs without an actual model."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from scripts.package import build
from server import launch
from server.api import WEB_FILES


class DistributionTests(unittest.TestCase):
    def test_pairing_stays_local_unless_the_owner_configures_https(self):
        with tempfile.TemporaryDirectory() as tmp:
            pair = Path(tmp) / "Pair-Tag-it.html"
            with patch.object(launch, "PAIR", pair), patch.dict(os.environ, TAG_IT_PUBLIC_URL=""):
                key = "a" * 32
                launch.pairing(key, launch.public_url())
                html = pair.read_text(encoding="utf-8")
                self.assertIn(launch.LOCAL + "/#key=" + key, html)
                self.assertIn("<section hidden>", html)
                self.assertNotIn("data:image/png", html)

                os.environ["TAG_IT_PUBLIC_URL"] = "https://tag.example.test/"
                launch.pairing(key, launch.public_url())
                html = pair.read_text(encoding="utf-8")
                self.assertIn("https://tag.example.test/#key=" + key, html)
                self.assertIn("data:image/png", html)
                self.assertNotIn("{{", html)
                for bad in ("http://tag.example.test", "https://user@example.test",
                            "https://example.test/path", "https://example.test/#key=abc"):
                    os.environ["TAG_IT_PUBLIC_URL"] = bad
                    with self.assertRaises(ValueError):
                        launch.public_url()

    def test_web_shell_and_license_match_in_both_packages(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            with ZipFile(build("server", out)) as server, ZipFile(build("web", out)) as web:
                self.assertEqual(set(web.namelist()), set(WEB_FILES) | {"LICENSE"})
                self.assertEqual(server.read("LICENSE"), (ROOT / "LICENSE").read_bytes())
                self.assertEqual(web.read("LICENSE"), server.read("LICENSE"))
                self.assertIn("server/launch.py", server.namelist())
                self.assertIn("server/pair-template.html", server.namelist())
                self.assertIn("server/requirements.txt", server.namelist())
                for name in server.namelist():
                    self.assertFalse(name.startswith(("data/", "vendor/", "android/", ".")), name)
                    self.assertFalse(name.endswith((".key", ".local.bat", ".sqlite3", ".p12")), name)
                for name in WEB_FILES:
                    self.assertEqual(web.read(name), server.read("web/" + name))
                self.assertRegex(web.read("sw.js"), rb"tag-it-shell-[0-9a-f]{16}'")

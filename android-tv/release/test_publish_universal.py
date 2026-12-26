import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import publish_universal as pub


class PublishUniversalTests(unittest.TestCase):
    def setUp(self):
        self.data = b"fixture apk"
        self.badging = (
            "package: name='club.netcraze.lumi.beta' versionCode='20' versionName='0.9.0-beta2'\n"
            "launchable-activity: name='phone'\nleanback-launchable-activity: name='tv'\n"
        )
        self.certificate = "Signer #1 certificate SHA-256 digest: " + pub.CERT
        self.info = pub.describe(self.badging, self.certificate, pub.digest(self.data), "Notes")
        self.manifest = json.dumps(self.info).encode()
        self.writes = []

    def test_only_the_universal_signed_artifact_is_publishable(self):
        for badging, cert in (
            (self.badging + "application-debuggable\n", self.certificate),
            (self.badging.replace(".beta'", "'"), self.certificate),
            (self.badging.replace("leanback-launchable-activity", "missing"), self.certificate),
            (self.badging.replace("versionCode='20'", "versionCode='19'"), self.certificate),
            (self.badging, self.certificate.replace(pub.CERT, "f" * 64))
        ):
            with self.assertRaises(ValueError):
                pub.describe(badging, cert, "a" * 64, "Notes")

    def test_cannot_downgrade_or_substitute_the_same_code(self):
        for previous in (dict(self.info, versionCode=21), dict(self.info, sha256="other"),
                         dict(self.info, applicationId="club.netcraze.lumi")):
            with self.assertRaises(ValueError):
                pub.validate_previous(previous, self.info)
        pub.validate_previous(self.info, self.info)
        pub.validate_previous(None, self.info)

    def simulate(self, bad_asset=False, already_published=False):
        tag = "android-v" + self.info["versionName"]
        artifact = self.info["url"].split("/")[-1]
        def api(path, payload=None):
            if path == "releases/tags/" + tag:
                return dict(draft=False, prerelease=True, html_url="fixture", assets=[
                    dict(name=artifact, browser_download_url=self.info["url"]), dict(name="tv-version.json")])
            if path == "commits/" + tag:
                return {"sha": "abc"}
            if path == "contents/android/version.json":
                self.writes.append(payload)
                return {}
            raise AssertionError(path)

        def run(*cmd):
            if cmd[:3] == ("gh", "release", "list"):
                return json.dumps([{"tagName": tag}]).encode()
            if cmd[:3] == ("gh", "release", "download"):
                if artifact in cmd:
                    return b"other" if bad_asset else self.data
                return self.manifest
            raise AssertionError(cmd)

        first = self.info if already_published else dict(self.info, versionCode=19)
        with tempfile.TemporaryDirectory() as work, patch.object(pub, "api", api), \
                patch.object(pub, "run", run), patch.object(pub, "source_commit", return_value="abc"), \
                patch.object(pub, "current", side_effect=[(first, "previous-sha"), (self.info, "new-sha")]):
            pub.publish(Path(work) / "fixture.apk", self.info, self.manifest)

    def test_only_verified_downloads_can_change_the_manifest(self):
        with self.assertRaises(ValueError):
            self.simulate(bad_asset=True)
        self.assertEqual(self.writes, [])

    def test_publish_only_touches_the_new_feed_once(self):
        self.simulate()
        self.assertEqual(len(self.writes), 1)
        self.assertEqual(self.writes[0]["branch"], "tv-updates")
        self.assertEqual(self.writes[0]["sha"], "previous-sha")
        self.simulate(already_published=True)
        self.assertEqual(len(self.writes), 1)


if __name__ == "__main__":
    unittest.main()

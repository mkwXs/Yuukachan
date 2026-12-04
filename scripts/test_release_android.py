import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from release_android import (
    browser_download_url, check_previous, check_remote_assets, expected_certificate, find_draft,
    gradle_version, inspect_apk, metadata, project_property, publish, signer, version, write_metadata,
)


BADGING = "package: name='com.smartledger.prototype' versionCode='37' versionName='1.1.0' platformBuildVersionName='15'"
CERT = "a" * 64
SIGNER = f"Verified using v2 scheme (APK Signature Scheme v2): true\nSigner #1 certificate SHA-256 digest: {CERT}\n"


class ReleaseTests(unittest.TestCase):
    def test_stable_tag_only(self):
        self.assertEqual((1, 10, 0), version("v1.10.0"))
        for tag in ("1.1.0", "v1.1", "v1.1.0-beta", "v01.1.0", "v1.1.0+1"):
            with self.assertRaises(ValueError):
                version(tag)

    def test_tag_and_release_package(self):
        self.assertEqual(("com.smartledger.prototype", 37, "1.1.0"), inspect_apk(BADGING, "v1.1.0"))
        with self.assertRaises(ValueError):
            inspect_apk(BADGING, "v1.1.1")
        with self.assertRaises(ValueError):
            inspect_apk(BADGING + "\napplication-debuggable", "v1.1.0")

    def test_signer_enforces_expected_certificate_including_the_historical_debug_dn(self):
        self.assertEqual(CERT, signer(SIGNER, CERT.upper()))
        self.assertEqual(CERT, signer(SIGNER + "Signer #1 certificate DN: CN=Android Debug, O=Android, C=US\n", CERT))
        self.assertEqual(CERT, signer(SIGNER + "Verified using v3 scheme (APK Signature Scheme v3): true\n",
                                      CERT, require_v3=True))
        with self.assertRaises(ValueError):
            signer(SIGNER, CERT, require_v3=True)
        for report, digest in (
            (SIGNER, "b" * 64),
            (SIGNER.replace("true", "false"), CERT),
            (SIGNER + f"Signer #2 certificate SHA-256 digest: {CERT}\n", CERT),
        ):
            with self.assertRaises(ValueError):
                signer(report, digest)

    def test_repository_variable_cannot_change_the_pinned_historical_fingerprint(self):
        pinned = project_property("yuukachanReleaseCertificateSha256")
        decorated = ":".join(pinned[index:index + 2] for index in range(0, len(pinned), 2))
        with patch.dict(os.environ, {"ANDROID_CERT_SHA256": decorated}):
            self.assertEqual(pinned.lower(), expected_certificate())
        for wrong in ("", "b" * 64):
            with patch.dict(os.environ, {"ANDROID_CERT_SHA256": wrong}), self.assertRaises(ValueError):
                expected_certificate()

    def test_gradle_source_version_is_read_before_build(self):
        self.assertEqual(("1.1.0", 37), gradle_version('    versionName = "1.1.0"\n    versionCode = 37\n'))
        with self.assertRaises(ValueError):
            gradle_version('versionName = "1.1.0"\nversionCode = 0\n')

    def test_metadata_is_generated_from_apk_bytes_and_tag(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "signed.apk"
            apk.write_bytes(b"apk test bytes")
            info = metadata(apk, "example/public-release", "v1.1.0", BADGING, CERT, "Git subject\n")
            self.assertEqual(37, info["versionCode"])
            self.assertEqual("Yuukachan-1.1.0.apk", info["apkFileName"])
            self.assertEqual(hashlib.sha256(apk.read_bytes()).hexdigest(), info["sha256"])
            self.assertEqual(apk.stat().st_size, info["apkSizeBytes"])
            self.assertEqual("https://github.com/example/public-release/releases/tag/v1.1.0", info["releaseUrl"])

    def test_continuity_uses_code_cert_and_package(self):
        old = {"versionName": "1.9.0", "versionCode": 54, "signerSha256": CERT, "applicationId": "com.example"}
        new = {**old, "versionName": "1.10.0", "versionCode": 55}
        check_previous(old, new)
        for changes in (
            {"versionCode": 54}, {"signerSha256": "b" * 64}, {"applicationId": "com.other"}, {"versionName": "1.8.0"},
        ):
            with self.assertRaises(ValueError):
                check_previous(old, {**new, **changes})

    def test_partial_or_mismatched_assets_cannot_publish(self):
        with tempfile.TemporaryDirectory() as directory:
            asset = Path(directory) / "update.json"
            asset.write_bytes(b"12345")
            remote_asset = {"name": asset.name, "state": "uploaded", "size": 5,
                            "digest": f"sha256:{hashlib.sha256(asset.read_bytes()).hexdigest()}"}
            check_remote_assets({"draft": True, "assets": [remote_asset]}, [asset])
            for remote in (
                {"draft": True, "assets": []},
                {"draft": False, "assets": [remote_asset]},
                {"draft": True, "assets": [{**remote_asset, "digest": "sha256:invalid"}]},
            ):
                with self.assertRaises(ValueError):
                    check_remote_assets(remote, [asset])

    def test_tag_lookup_includes_unpublished_drafts_on_later_pages(self):
        draft = {"tag_name": "v1.1.0", "id": 9, "draft": True}
        pages = [[{"tag_name": "v1.0.0", "id": 5}], [draft]]
        with patch("release_android.gh", return_value=json.dumps(pages)) as api:
            self.assertEqual(draft, find_draft({}, "repos/example/release/releases", "v1.1.0"))
            api.assert_called_once_with({}, "api", "repos/example/release/releases?per_page=100", "--paginate", "--slurp")

    def test_metadata_uses_only_the_uploaded_attachments_browser_url(self):
        target, tag, name = "example/public-release", "v1.1.0", "Yuukachan-1.1.0.apk"
        url = "https://github.com/example/public-release/releases/download/v1.1.0/Yuukachan-1.1.0.apk"
        self.assertEqual(url, browser_download_url({"browser_download_url": url}, target, tag, name))
        draft_url = "https://github.com/example/public-release/releases/tag/untagged-123abc"
        draft_asset = {"browser_download_url": url.replace(tag, "untagged-123abc")}
        self.assertEqual(url, browser_download_url(draft_asset, target, tag, name, draft_url=draft_url))
        with self.assertRaises(ValueError):
            browser_download_url(draft_asset, target, tag, name, draft_url=draft_url.replace("123abc", "456def"))
        for invalid in ({}, {"browser_download_url": url.replace("v1.1.0", "v1.0.0")},
                        {"browser_download_url": url.replace("github.com", "other.example")}):
            with self.assertRaises(ValueError):
                browser_download_url(invalid, target, tag, name)

    def test_publish_waits_for_all_three_uploaded_assets(self):
        target, tag = "example/public-release", "v1.1.0"
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)
            apk = out / "Yuukachan-1.1.0.apk"
            apk.write_bytes(b"checked APK bytes")
            info = metadata(apk, target, tag, BADGING, CERT, "One commit\n")
            write_metadata(out / "prepared.json", info)
            (out / "SHA256SUMS.txt").write_text(f'{info["sha256"]}  {apk.name}\n', encoding="ascii")
            (out / "release-notes.md").write_text(info["releaseNotes"], encoding="utf-8")
            url = f"https://github.com/{target}/releases/download/{tag}/{apk.name}"
            draft_url = f"https://github.com/{target}/releases/tag/untagged-123abc"
            timeline = []
            draft = None

            def uploaded(file):
                return {"name": file.name, "size": file.stat().st_size, "state": "uploaded",
                        "digest": "sha256:" + hashlib.sha256(file.read_bytes()).hexdigest(),
                        "browser_download_url": url.replace(tag, "untagged-123abc")}

            def github(_env, *args):
                nonlocal draft
                if args == ("api", f"repos/{target}"):
                    return json.dumps({"visibility": "public"})
                if args[0:2] == ("api", f"repos/{target}/releases?per_page=100"):
                    return json.dumps([[draft] if draft else []])
                if args[:3] == ("release", "create", tag):
                    self.assertIn("--verify-tag", args)
                    self.assertEqual(str(apk), args[-1])
                    self.assertFalse((out / "update.json").exists())
                    timeline.append("create draft with APK")
                    draft = {"tag_name": tag, "id": 42, "draft": True, "html_url": draft_url,
                             "assets": [uploaded(apk)]}
                    return ""
                if args[:3] == ("release", "upload", tag):
                    self.assertEqual(url, json.loads((out / "update.json").read_text(encoding="utf-8"))["browser_download_url"])
                    timeline.append("upload metadata and checksum")
                    draft["assets"].extend(uploaded(out / name) for name in ("update.json", "SHA256SUMS.txt"))
                    return ""
                if args[:2] == ("api", f"repos/{target}/releases/42"):
                    self.assertEqual(3, len(draft["assets"]))
                    timeline.append("publish verified draft")
                    assets = [{**asset, "browser_download_url": url} for asset in draft["assets"]]
                    return json.dumps({**draft, "draft": False, "assets": assets})
                raise AssertionError(f"Unexpected mocked GitHub command {args}")

            with (
                patch("release_android.repository", return_value=target),
                patch("release_android.expected_certificate", return_value=CERT),
                patch("release_android.validate_project_version", return_value=37),
                patch("release_android.gh", side_effect=github),
                patch("builtins.print"),
                patch.dict(os.environ, {"GITHUB_REPOSITORY": target, "SOURCE_RELEASE_TOKEN": "test fixture"}),
            ):
                publish(SimpleNamespace(tag=tag, out=out))
            self.assertEqual(["create draft with APK", "upload metadata and checksum", "publish verified draft"], timeline)


if __name__ == "__main__":
    unittest.main()

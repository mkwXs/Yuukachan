import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.parse import urlsplit


TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
REPOSITORY = re.compile(r"[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")
SHA256 = re.compile(r"[0-9a-f]{64}")
APK_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,110}\.apk")
APK_LIMIT = 512 * 1024 * 1024
ROOT = Path(__file__).resolve().parents[1]


def version(tag):
    match = TAG.fullmatch(tag)
    if not match:
        raise ValueError("A stable tag must use the format vMAJOR.MINOR.PATCH.")
    return tuple(map(int, match.groups()))


def project_property(name):
    key = f"{name}="
    lines = (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
    targets = [line.removeprefix(key).strip() for line in lines if line.startswith(key)]
    if len(targets) != 1:
        raise ValueError(f"Configure one {name} in gradle.properties.")
    return targets[0]


def repository():
    target = project_property("yuukachanReleaseRepository")
    if not REPOSITORY.fullmatch(target):
        raise ValueError("Configure one valid yuukachanReleaseRepository in gradle.properties.")
    return target


def expected_certificate():
    pinned = project_property("yuukachanReleaseCertificateSha256").lower()
    configured = os.environ.get("ANDROID_CERT_SHA256", "").replace(":", "").strip().lower()
    if not SHA256.fullmatch(pinned) or configured != pinned:
        raise ValueError("ANDROID_CERT_SHA256 must match the project's historical certificate fingerprint.")
    return pinned


def gradle_version(build_file):
    names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', build_file, re.M)
    codes = re.findall(r"^\s*versionCode\s*=\s*([0-9]+)\s*$", build_file, re.M)
    if len(names) != 1 or len(codes) != 1 or not 0 < int(codes[0]) <= 2_100_000_000:
        raise ValueError("Unable to determine one versionName and versionCode from app/build.gradle.kts.")
    return names[0], int(codes[0])


def validate_project_version(tag):
    name, code = gradle_version((ROOT / "app/build.gradle.kts").read_text(encoding="utf-8"))
    if f"v{name}" != tag:
        raise ValueError(f"Tag {tag} does not match Gradle versionName {name}.")
    return code


def signer(report, expected, require_v3=False):
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)$", report, re.M | re.I)
    expected = expected.replace(":", "").strip().lower()
    if not SHA256.fullmatch(expected) or [value.lower() for value in fingerprints] != [expected]:
        raise ValueError("The APK signer does not match ANDROID_CERT_SHA256.")
    if not re.search(r"^Verified using v2 scheme .*: true$", report, re.M):
        raise ValueError("APK Signature Scheme v2 verification failed.")
    if require_v3 and not re.search(r"^Verified using v3 scheme .*: true$", report, re.M):
        raise ValueError("APK Signature Scheme v3 verification failed.")
    return expected


def inspect_apk(badging, tag):
    version(tag)
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    if not match or f"v{match[3]}" != tag or "application-debuggable" in badging:
        raise ValueError("The signed APK version does not match the tag or is debuggable.")
    if not 0 < int(match[2]) <= 2_100_000_000:
        raise ValueError("Invalid APK versionCode.")
    return match[1], int(match[2]), match[3]


def checksum(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def metadata(apk, target, tag, badging, fingerprint, notes, now=None):
    package, code, name = inspect_apk(badging, tag)
    length = apk.stat().st_size
    if not 0 < length <= APK_LIMIT:
        raise ValueError("Unexpected APK size.")
    return {
        "applicationId": package,
        "versionName": name,
        "versionCode": code,
        "apkFileName": f"Yuukachan-{name}.apk",
        "apkSizeBytes": length,
        "sha256": checksum(apk),
        "signerSha256": fingerprint,
        "releaseNotes": notes,
        "publishedAt": (now or datetime.now(timezone.utc)).isoformat(timespec="seconds").replace("+00:00", "Z"),
        "releaseUrl": f"https://github.com/{target}/releases/tag/{tag}",
    }


def git(*args):
    command = ["git", "-c", f"safe.directory={ROOT.as_posix()}", *args]
    return subprocess.run(command, cwd=ROOT, check=True, capture_output=True, encoding="utf-8").stdout


def release_notes(tag):
    previous = [
        label for label in git("tag", "--merged", tag).splitlines()
        if TAG.fullmatch(label) and version(label) < version(tag)
    ]
    base = max(previous, key=version) if previous else None
    revision = f"{base}..{tag}" if base else tag
    changes = git("log", "-50", "--format=- %s (%h)", revision).strip()
    if not changes:
        return "此版本区间没有新的 Git 提交记录。\n"
    # Match the client's UTF-16 length limit while keeping the original commit subjects.
    return changes.encode("utf-16-le")[:30_000].decode("utf-16-le", errors="ignore") + "\n"


def prepare(args):
    target = repository()
    code = validate_project_version(args.tag)
    fingerprint = signer(args.signer_report.read_text(encoding="utf-8"), expected_certificate(), require_v3=True)
    badging = subprocess.run([str(args.aapt), "dump", "badging", str(args.apk)],
                             check=True, capture_output=True, encoding="utf-8").stdout
    notes = release_notes(args.tag)
    info = metadata(args.apk, target, args.tag, badging, fingerprint, notes)
    if info["versionCode"] != code:
        raise ValueError("The signed APK versionCode does not match Gradle.")
    args.out.mkdir(parents=True, exist_ok=False)
    shutil.copyfile(args.apk, args.out / info["apkFileName"])
    write_metadata(args.out / "prepared.json", info)
    (args.out / "SHA256SUMS.txt").write_text(f'{info["sha256"]}  {info["apkFileName"]}\n', encoding="ascii")
    (args.out / "release-notes.md").write_text(notes, encoding="utf-8")
    print(f'Verified {info["apkFileName"]} versionCode={info["versionCode"]} SHA-256={info["sha256"]}')


def write_metadata(path, info):
    path.write_text(json.dumps(info, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def gh(env, *args):
    result = subprocess.run(["gh", *args], env=env, capture_output=True, text=True, encoding="utf-8")
    if result.returncode:
        raise ValueError(result.stderr.strip() or f"GitHub CLI failed: {args[0]}")
    return result.stdout


def check_previous(previous, current):
    if version(f'v{previous["versionName"]}') >= version(f'v{current["versionName"]}'):
        raise ValueError("A stable release must advance the tag.")
    if type(previous.get("versionCode")) is not int or previous["versionCode"] >= current["versionCode"]:
        raise ValueError("versionCode must increase from the last stable release.")
    if previous.get("signerSha256") != current["signerSha256"]:
        raise ValueError("The signing certificate differs from the last automated stable release.")
    if previous.get("applicationId") != current["applicationId"]:
        raise ValueError("The applicationId differs from the last automated stable release.")


def check_remote_assets(remote, files, *, draft=True):
    assets = remote.get("assets", [])
    by_name = {asset["name"]: asset for asset in assets}
    if remote["draft"] != draft or len(assets) != len(files) or set(by_name) != {file.name for file in files}:
        raise ValueError("The release is missing its verified artifact set.")
    for file in files:
        asset = by_name[file.name]
        digest = asset.get("digest")
        if (asset["state"] != "uploaded" or asset["size"] != file.stat().st_size or
                digest != f"sha256:{checksum(file)}"):
            raise ValueError(f"Remote integrity check failed for {file.name}.")
    return by_name


def all_releases(env, endpoint):
    pages = json.loads(gh(env, "api", f"{endpoint}?per_page=100", "--paginate", "--slurp"))
    return [release for page in pages for release in page]


def find_draft(env, endpoint, tag):
    matches = [release for release in all_releases(env, endpoint) if release["tag_name"] == tag]
    if len(matches) != 1 or type(matches[0].get("id")) is not int or not matches[0]["draft"]:
        raise ValueError("Could not uniquely identify the release draft.")
    return matches[0]


def browser_download_url(asset, target, tag, file_name, *, draft_url=None):
    value = asset.get("browser_download_url")
    if not isinstance(value, str):
        raise ValueError("GitHub did not supply a browser download URL for the uploaded APK.")
    url = urlsplit(value)
    if url.scheme != "https" or url.netloc != "github.com" or url.query or url.fragment:
        raise ValueError("GitHub returned a browser download URL for a different asset.")
    prefix = f"/{target}/releases/download/"
    if url.path == f"{prefix}{tag}/{file_name}":
        return value
    # GitHub exposes an untagged identifier in draft links until publication.
    draft = re.fullmatch(rf"https://github\.com/{re.escape(target)}/releases/tag/(untagged-[0-9a-f]+)",
                         draft_url or "")
    if draft and url.path == f"{prefix}{draft[1]}/{file_name}":
        return url._replace(path=f"{prefix}{tag}/{file_name}").geturl()
    raise ValueError("GitHub returned a browser download URL for a different asset.")


def check_release_history(env, target, releases, info, args):
    for release in releases:
        tag = release["tag_name"]
        if release["draft"] or release["prerelease"] or not TAG.fullmatch(tag):
            continue
        if version(tag) >= version(args.tag):
            raise ValueError("A stable release must advance the tag.")
        uploaded = {asset["name"]: asset for asset in release["assets"] if asset["state"] == "uploaded"}
        with tempfile.TemporaryDirectory() as directory:
            if "update.json" in uploaded:
                gh(env, "release", "download", tag, "--repo", target, "--pattern", "update.json", "--dir", directory)
                previous = json.loads((Path(directory) / "update.json").read_text(encoding="utf-8"))
                if f'v{previous["versionName"]}' != tag:
                    raise ValueError(f"Published update.json does not match the tag {tag}.")
            else:
                apks = [name for name in uploaded if APK_NAME.fullmatch(name)]
                if len(apks) != 1:
                    raise ValueError(f"Cannot establish versionCode for historical release {tag}.")
                gh(env, "release", "download", tag, "--repo", target, "--pattern", apks[0], "--dir", directory)
                apk = Path(directory) / apks[0]
                asset = uploaded[apk.name]
                digest = asset.get("digest")
                if apk.stat().st_size != asset["size"] or (digest and digest != f"sha256:{checksum(apk)}"):
                    raise ValueError(f"The downloaded historical APK did not match the GitHub attachment for {tag}.")
                badging = tool_output(args.aapt, "dump", "badging", str(apk))
                package, code, name = inspect_apk(badging, tag)
                fingerprint = signer(tool_output(args.apksigner, "verify", "--verbose", "--print-certs", str(apk)),
                                     info["signerSha256"])
                previous = {"applicationId": package, "versionCode": code, "versionName": name,
                            "signerSha256": fingerprint}
            check_previous(previous, info)


def tool_output(tool, *args):
    return subprocess.run([str(tool), *args], check=True, capture_output=True, encoding="utf-8").stdout


def publish(args):
    version(args.tag)
    target = repository()
    source = os.environ.get("GITHUB_REPOSITORY", "")
    same = target.casefold() == source.casefold()
    token = os.environ.get("SOURCE_RELEASE_TOKEN" if same else "RELEASE_REPOSITORY_TOKEN")
    if not token or not REPOSITORY.fullmatch(source):
        raise ValueError("Release target write access is not configured.")
    env = {**os.environ, "GH_TOKEN": token, "GH_PROMPT_DISABLED": "1"}
    repo = json.loads(gh(env, "api", f"repos/{target}"))
    if repo.get("visibility") != "public":
        raise ValueError("The configured update repository must be public.")
    endpoint = f"repos/{target}/releases"
    releases = all_releases(env, endpoint)
    existing = [release for release in releases if release["tag_name"] == args.tag]
    resume_id = getattr(args, "resume_draft_id", None)
    if resume_id is not None and (len(existing) != 1 or existing[0]["id"] != resume_id or not existing[0]["draft"]):
        raise ValueError("The requested draft ID does not match an unpublished version.")
    if existing and resume_id is None:
        raise ValueError("This release already exists. Inspect any draft before retrying.")

    manifest = args.out / "update.json"
    info = json.loads((args.out / "prepared.json").read_text(encoding="utf-8"))
    if (info["releaseUrl"] != f"https://github.com/{target}/releases/tag/{args.tag}" or
            info["signerSha256"] != expected_certificate() or info["versionCode"] != validate_project_version(args.tag)):
        raise ValueError("Prepared assets belong to a different release.")
    apk = args.out / info["apkFileName"]
    if apk.stat().st_size != info["apkSizeBytes"] or checksum(apk) != info["sha256"]:
        raise ValueError("Prepared APK changed before publishing.")
    sums = args.out / "SHA256SUMS.txt"
    if sums.read_text(encoding="ascii") != f'{info["sha256"]}  {apk.name}\n':
        raise ValueError("Prepared SHA256SUMS.txt does not match the signed APK.")
    check_release_history(env, target, releases, info, args)

    notes = args.out / "release-notes.md"
    target_args = ["--verify-tag"] if same else ["--target", repo["default_branch"]]
    if not existing:
        gh(env, "release", "create", args.tag, "--repo", target, "--draft",
           "--title", f'Yuukachan {args.tag}', "--notes-file", str(notes), *target_args, str(apk))
    draft = find_draft(env, endpoint, args.tag)
    if resume_id is not None and draft["id"] != resume_id:
        raise ValueError("Release draft changed before it could be resumed.")
    uploaded_apk = check_remote_assets(draft, [apk])[apk.name]
    info["browser_download_url"] = browser_download_url(uploaded_apk, target, args.tag, apk.name,
                                                        draft_url=draft.get("html_url"))
    write_metadata(manifest, info)
    gh(env, "release", "upload", args.tag, str(manifest), str(sums), "--repo", target)
    final_draft = find_draft(env, endpoint, args.tag)
    if final_draft["id"] != draft["id"]:
        raise ValueError("Release draft changed before publication.")
    assets = check_remote_assets(final_draft, [apk, manifest, sums])
    if browser_download_url(assets[apk.name], target, args.tag, apk.name,
                            draft_url=final_draft.get("html_url")) != info["browser_download_url"]:
        raise ValueError("APK download URL changed before publication.")
    published = json.loads(gh(env, "api", f'{endpoint}/{draft["id"]}', "--method", "PATCH",
                             "-F", "draft=false", "-f", "make_latest=true"))
    if published["draft"] or published["tag_name"] != args.tag:
        raise ValueError("GitHub did not confirm publication of the expected release.")
    published_assets = check_remote_assets(published, [apk, manifest, sums], draft=False)
    if browser_download_url(published_assets[apk.name], target, args.tag, apk.name) != info["browser_download_url"]:
        raise ValueError("GitHub published a download URL that differs from update.json.")
    print(info["releaseUrl"])


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("validate", "prepare", "publish"):
        command = commands.add_parser(name)
        command.add_argument("--tag", required=True)
        if name != "validate":
            command.add_argument("--out", type=Path, required=True)
        if name == "validate":
            command.add_argument("--require-checked-out-tag", action="store_true")
            command.add_argument("--certificate", action="store_true")
        if name == "prepare":
            for field in ("apk", "aapt", "signer-report"):
                command.add_argument(f"--{field}", type=Path, required=True)
        if name == "publish":
            command.add_argument("--aapt", type=Path, required=True)
            command.add_argument("--apksigner", type=Path, required=True)
            command.add_argument("--resume-draft-id", type=int)
    args = parser.parse_args()
    try:
        version(args.tag)
        if args.command == "validate":
            code = validate_project_version(args.tag)
            if args.require_checked_out_tag:
                tag_commit = git("rev-parse", "--verify", f"refs/tags/{args.tag}^{{commit}}").strip()
                if tag_commit != git("rev-parse", "HEAD").strip():
                    raise ValueError("The checked out commit does not match the requested tag.")
            if args.certificate:
                expected_certificate()
            print(f"Verified project version {args.tag} (versionCode {code}).")
        elif args.command == "prepare":
            prepare(args)
        elif args.command == "publish":
            publish(args)
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as failure:
        parser.exit(1, f"{failure}\n")


if __name__ == "__main__":
    main()

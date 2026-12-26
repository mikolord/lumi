"""Verify a signed Lumi universal beta, then publish its release and independent update feed.

Dry-run unless --publish is passed. Requires gh, git, aapt2 and apksigner on PATH.
The stable TV manifest, existing APKs and the server's latest release are never replaced.
"""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

REPO = "mikolord/lumi"
APP_ID = "club.netcraze.lumi.beta"
# Public signing certificate fingerprint shared by the first beta and future updates.
CERT = "1d11a2f6b1c108841ce7a89051ecbef58af6d60b72a899a50292c9327fdd563e"
BRANCH = "tv-updates"
FEED = "android/version.json"
ROOT = Path(__file__).resolve().parents[1]
API = "repos/" + REPO


def run(*cmd, data=None):
    return subprocess.run(cmd, check=True, input=data, stdout=subprocess.PIPE, cwd=ROOT).stdout


def api(path, payload=None):
    args = ["gh", "api", API + "/" + path]
    if payload is None:
        return json.loads(run(*args))
    return json.loads(run(*args, "--method", "PUT", "--input", "-", data=json.dumps(payload).encode()))


def digest(data):
    return hashlib.sha256(data).hexdigest()


def describe(badging, certs, sha, notes):
    package = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    if not package or package[1] != APP_ID or "application-debuggable" in badging:
        raise ValueError("Expected a non-debug Lumi Beta APK")
    if not all(re.search("^" + key + ":", badging, re.M)
               for key in ("launchable-activity", "leanback-launchable-activity")):
        raise ValueError("Both Android and TV launchers are required")
    if re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]{64})$", certs, re.M) != [CERT]:
        raise ValueError("Wrong signing certificate for the universal channel")
    code, name = int(package[2]), package[3]
    if code <= 19 or not re.fullmatch(r"\d+\.\d+\.\d+-beta\d+", name):
        raise ValueError("Expected a newer, numbered Android beta")
    if not notes.strip() or len(notes) > 500:
        raise ValueError("Provide 1 to 500 characters of release notes")
    link = f"https://github.com/{REPO}/releases/download/android-v{name}/lumi-android-{name}.apk"
    return dict(versionCode=code, versionName=name, applicationId=APP_ID, url=link,
                sha256=sha, notes=notes.strip())


def validate_previous(previous, info):
    if previous is None:
        return
    if previous.get("applicationId") != APP_ID or previous["versionCode"] > info["versionCode"]:
        raise ValueError("Never downgrade or replace another update channel")
    if previous["versionCode"] == info["versionCode"] and previous != info:
        raise ValueError("Version code already published with different data")


def current():
    # Resolve first, then read the blob at that exact revision. A failed request is
    # never interpreted as an empty channel. The Contents API guards concurrent edits.
    tree = api(f"git/trees/{BRANCH}?recursive=1")
    if tree.get("truncated"):
        raise ValueError("Cannot verify update branch")
    entry = next((x for x in tree["tree"] if x["path"] == FEED), None)
    if not entry:
        return None, None
    content = api("git/blobs/" + entry["sha"])
    return json.loads(base64.b64decode(content["content"])), entry["sha"]


def source_commit(info):
    urls = run("git", "remote", "get-url", "origin").decode().strip()
    if urls not in (f"https://github.com/{REPO}.git", f"git@github.com:{REPO}.git"):
        raise ValueError("Unexpected origin")
    if run("git", "status", "--porcelain", "--", "."):
        raise ValueError("Commit Android sources before publishing")
    commit = run("git", "rev-parse", "HEAD").decode().strip()
    if api("commits/main")["sha"] != commit:
        raise ValueError("Publish the reviewed source commit to main first")
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    for value in (f'versionName = "{info["versionName"]}"', f'versionCode = {info["versionCode"]}'):
        if value not in {line.strip() for line in gradle.splitlines()}:
            raise ValueError("APK version does not match the Android sources")
    return commit


def publish(apk, info, manifest):
    commit = source_commit(info)
    previous, base = current()
    validate_previous(previous, info)
    name = info["versionName"]
    tag = "android-v" + name
    asset = info["url"].split("/")[-1]
    matches = json.loads(run("gh", "release", "list", "--repo", REPO, "--limit", "250", "--json", "tagName"))
    if not any(row["tagName"] == tag for row in matches):
        body = (info["notes"] + "\n\nОдин APK для телефонов, планшетов и Android TV. "
                "На ТВ доступен только просмотр. Нужен свой сервер Lumi.\n\n"
                "При первой установке скачай APK ниже. Дальше Lumi сама предложит новые версии. "
                "При переходе с Lumi Beta 0.9.0-beta1 данные сохранятся. "
                "Сборки 0.7.x и 0.8.x используют прежнюю подпись. Перед их удалением "
                "проверь вход и заверши очередь загрузки.")
        with tempfile.TemporaryDirectory(prefix="lumi-publish-") as work:
            folder = Path(work)
            shutil.copyfile(apk, folder / asset)
            (folder / "tv-version.json").write_bytes(manifest)
            if digest((folder / asset).read_bytes()) != info["sha256"]:
                raise ValueError("APK changed during publication")
            run("gh", "release", "create", tag, str(folder / asset), str(folder / "tv-version.json"),
                "--repo", REPO, "--target", commit, "--prerelease", "--latest=false",
                "--title", "Lumi для Android и Android TV " + name, "--notes", body)
    release = api("releases/tags/" + tag)
    if release["draft"] or not release["prerelease"] or api("commits/" + tag)["sha"] != commit:
        raise ValueError("Unexpected release or source commit")
    assets = {x["name"]: x for x in release["assets"]}
    if set(assets) != {asset, "tv-version.json"} or assets[asset]["browser_download_url"] != info["url"]:
        raise ValueError("Unexpected release assets")
    for filename, expected in ((asset, info["sha256"]), ("tv-version.json", digest(manifest))):
        data = run("gh", "release", "download", tag, "--repo", REPO, "--pattern", filename, "--output", "-")
        if digest(data) != expected:
            raise ValueError("Published asset verification failed: " + filename)
    if previous != info:
        payload = dict(message="Update universal Android channel to " + name,
                       content=base64.b64encode(manifest).decode(), branch=BRANCH)
        if base:
            payload["sha"] = base
        api("contents/" + FEED, payload)
    if current()[0] != info:
        raise ValueError("Update feed verification failed")
    print("Published and verified", release["html_url"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--notes", required=True)
    parser.add_argument("--publish", action="store_true")
    args = parser.parse_args()
    apk = args.apk.resolve(strict=True)
    sha = digest(apk.read_bytes())
    certs = run("apksigner", "verify", "--print-certs", str(apk)).decode()
    badging = run("aapt2", "dump", "badging", str(apk)).decode()
    info = describe(badging, certs, sha, args.notes)
    manifest = (json.dumps(info, ensure_ascii=False, indent=2) + "\n").encode()
    if not args.publish:
        print(manifest.decode(), end="")
        return
    publish(apk, info, manifest)


if __name__ == "__main__":
    main()

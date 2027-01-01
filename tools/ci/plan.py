"""One immutable input for local, primary and offline packaging. No network or builds."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
LEDGER = ROOT / "tools/ci/versions.json"
MAX_CODE = 2_100_000_000
TARGETS = ("Server", "Windows", "Android", "All")
ARCHES = ("amd64", "arm64")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def version(v):
    require(isinstance(v, str) and len(v) <= 80 and re.fullmatch(
        r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}(?:-[a-zA-Z0-9]+(?:[.-][a-zA-Z0-9]+)*)?", v),
        "Invalid version")
    return v


def fingerprint(name):
    return isinstance(name, str) and re.fullmatch(r"[a-f0-9]{64}", name) is not None


def android_entry(data):
    require(data["applicationId"] == "com.lotus.homedrop", "Unexpected Android package")
    require(fingerprint(data["trustedSignerSha256"]), "Original Android signer is not pinned")
    last = data["highestPriorCode"]
    require(type(last) is int and 0 < last < MAX_CODE, "Confirm highest prior Android code")
    entries = data["releases"]
    require(isinstance(entries, list) and entries, "Allocate Android version centrally first")
    names = set()
    for entry in entries:
        name, code = version(entry["versionName"]), entry["versionCode"]
        require(type(code) is int and last < code <= MAX_CODE, "Non-increasing Android code")
        require(name not in names and fingerprint(entry["sourceSha256"]), "Invalid release binding")
        names.add(name)
        last = code
    return entries[-1]


def validate_extension(previous, proposed):
    """Review hook for the owner-maintained ledger. A build worker never allocates."""
    old, new = previous["android"], proposed["android"]
    for field in ("applicationId", "highestPriorCode", "trustedSignerSha256"):
        if old[field] is not None:
            require(old[field] == new[field], "Refusing to replace established Android identity or floor")
    prefix = old["releases"]
    require(new["releases"][:len(prefix)] == prefix, "Cannot rewrite allocation history")
    return android_entry(new)


def client_digest(root, platform, files):
    # The full set includes resources, manifests, build files and signing configuration.
    expected = {p: s for p, s in files.items() if p.startswith(platform + "/")}
    require(bool(expected), "Missing client manifest")
    for path, checksum in expected.items():
        f = root / path
        require(f.is_file() and not f.is_symlink() and digest(f.read_bytes()) == checksum,
                f"Frozen client baseline missing or changed: {path}")
    return digest("".join(f"{sha}  {path}\n" for path, sha in sorted(expected.items())).encode())


def client_sources(root):
    combined = {}
    for platform in ("android", "windows"):
        manifest = read(root / "docs/r5" / (platform + ".sha256.json"))
        require(manifest and all(
            path.startswith(platform + "/") and ".." not in Path(path).parts and
            "\\" not in path and fingerprint(sha) for path, sha in manifest.items()),
            "Invalid client input manifest")
        combined.update(manifest)
    return combined


def plan(root, target, requested="", arch="amd64"):
    require(target in TARGETS and arch in ARCHES, "Unexpected target or architecture")
    metadata = read(root / "tools/ci/versions.json")
    require(metadata["schema"] == 1, "Unsupported version ledger")
    if target in ("Android", "All"):
        require(digest((root / "tools/ci/versions.json").read_bytes()) == os.getenv("ANDROID_LEDGER_SHA256"),
                "Android ledger does not match the authorized snapshot")
    frozen = client_sources(root)
    values = {}
    if target in ("Server", "All"):
        v = version(metadata["server"])
        src = (root / "server/cmd/server/main.go").read_text(encoding="utf-8")
        require(re.findall(r'^var version = "([^"]+)"$', src, re.M) == [v], "Unexpected server version")
        values.update(server=v, arch=arch)
    if target in ("Android", "All"):
        entry = android_entry(metadata["android"])
        require(client_digest(root, "android", frozen) == entry["sourceSha256"],
                "Android allocation belongs to different source")
        require(metadata["androidVersion"] == entry["versionName"], "Version/tag mismatch")
        values.update(android=entry["versionName"], code=str(entry["versionCode"]))
    if target in ("Windows", "All"):
        client_digest(root, "windows", frozen)
        conf = read(root / "windows/src-tauri/tauri.conf.json")
        require(conf["version"] == read(root / "windows/package.json")["version"] == metadata["windows"],
                "Windows package version differs from the ledger")
        key = conf["plugins"]["updater"]["pubkey"]
        require(digest(key.encode()) == metadata["windowsUpdaterPublicKeySha256"],
                "Unexpected Tauri updater public key")
        values["windows"] = version(metadata["windows"])

    # Never silently override an allocation. All uses a client tag and the separate server version.
    selected = values["android" if target == "All" else target.lower()]
    if requested:
        require(version(requested) == selected, "Requested version differs from the shared ledger")
    return values


def authorize():
    require(os.getenv("BELLA_DO_IT") == "true", "Bella Do It was not granted")
    if os.getenv("GITHUB_ACTIONS") == "true":
        require(os.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch", "Manual dispatch only")
        require(os.getenv("GITHUB_REF") == "refs/heads/main", "Ref must be main")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("target", choices=TARGETS)
    parser.add_argument("--version", default="")
    parser.add_argument("--arch", choices=ARCHES, default="amd64")
    parser.add_argument("--github-output", action="store_true")
    args = parser.parse_args()
    try:
        if args.github_output:
            authorize()
        result = plan(ROOT, args.target, args.version, args.arch)
        if args.github_output:
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
                for key, value in result.items():
                    print(f"{key}={value}", file=out)
        print(json.dumps(result, sort_keys=True))
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit(f"Preflight refused: {exc}")

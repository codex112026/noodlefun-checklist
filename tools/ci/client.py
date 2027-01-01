"""Package an approved, already synchronized client snapshot in a clean working directory."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from plan import client_sources, LEDGER, ROOT, authorize, digest, plan, read, require


def file_sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def command(argv, cwd, env, capture=False):
    return subprocess.run(argv, cwd=cwd, env=env, check=True, text=True,
                          stdout=subprocess.PIPE if capture else None).stdout


def stage(root, directory, platform, expected):
    for name, checksum in expected.items():
        if not name.startswith(platform + "/"):
            continue
        rel = Path(name)
        require(not rel.is_absolute() and ".." not in rel.parts, "Invalid source path")
        target = directory / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(root / rel, target)
        require(file_sha(target) == checksum, "Source changed after preflight")
    return directory / platform


def stage_android_ledger(directory, env):
    snapshot = LEDGER.read_bytes()
    require(digest(snapshot) == env.get("ANDROID_LEDGER_SHA256"), "Unapproved Android ledger")
    target = directory / "tools/ci/versions.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open("xb") as stream:
        stream.write(snapshot)
    return json.loads(snapshot)["android"]


def android(src, dst, values, env):
    require(all(env.get("ANDROID_" + k) for k in ("KEYSTORE_PATH", "KEYSTORE_PASSWORD",
                "KEY_ALIAS", "KEY_PASSWORD")), "Original Android keystore is required")
    require(Path(env["ANDROID_KEYSTORE_PATH"]).is_absolute(), "Use an absolute keystore path")
    config = stage_android_ledger(src.parent, env)
    env.update(HOMEDROP_SIGNER_PIN=config["trustedSignerSha256"], HOMEDROP_VERSION_NAME=values["android"], HOMEDROP_VERSION_CODE=values["code"])
    command(["gradle", "--no-daemon", ":app:assembleRelease"], src, env)
    apk = dst / "homedrop-android.apk"
    shutil.copyfile(src / "app/build/outputs/apk/release/app-release.apk", apk)
    sdk = Path(env["ANDROID_HOME"]) / "build-tools/35.0.0"
    certs = command([sdk / "apksigner", "verify", "--print-certs", apk], src, env, True)
    digests = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", certs, re.M)
    require([d.lower() for d in digests] == [config["trustedSignerSha256"]], "Android signer mismatch")
    info = command([sdk / "aapt2", "dump", "badging", apk], src, env, True).splitlines()[0]
    for key, expected in (("name", config["applicationId"]), ("versionCode", values["code"]),
                          ("versionName", values["android"])):
        require(f" {key}='{expected}'" in info, "APK metadata mismatch")
    return apk, {"versionName": values["android"], "versionCode": int(values["code"])}


def windows(src, dst, values, env, preview=False):
    require(os.name == "nt", "Windows native host is required")
    require(preview or all(env.get(k) for k in ("TAURI_SIGNING_PRIVATE_KEY", "TAURI_SIGNING_PRIVATE_KEY_PASSWORD")),
            "Original Tauri signer is required")
    v = values["windows"]
    tauri = src / "src-tauri"
    for path in (src / "package.json", tauri / "tauri.conf.json"):
        obj = read(path)
        obj["version"] = v
        path.write_text(json.dumps(obj, ensure_ascii=False), encoding="utf-8")
    cargo = tauri / "Cargo.toml"
    content, count = re.subn(r'^version\s*=\s*"[^"]+"', f'version = "{v}"',
                             cargo.read_text(encoding="utf-8"), count=1, flags=re.M)
    require(count == 1, "Missing package version")
    cargo.write_text(content, encoding="utf-8")
    cfg = src / "updater-config.json"
    cfg.write_text(json.dumps({"bundle": {"createUpdaterArtifacts": not preview}}), encoding="utf-8")
    public_env = {k: v for k, v in env.items() if not k.startswith("TAURI_SIGNING_")}
    command(["npm.cmd", "ci", "--no-audit", "--no-fund"], src, public_env)
    command(["npm.cmd", "run", "tauri", "--", "build", "--bundles", "nsis", "--config", cfg.name],
            src, public_env if preview else env)
    (exe,) = (tauri / "target/release/bundle/nsis").glob("*-setup.exe")
    if preview:
        dest = dst / "homedrop-windows-test-setup.exe"
        shutil.copyfile(exe, dest)
        return dest, {"version": v, "updaterSigned": False, "buildType": "test", "productionUpdate": False}
    dest = dst / "homedrop-windows-setup.exe"
    sig = dst / (dest.name + ".sig")
    shutil.copyfile(exe, dest)
    shutil.copyfile(str(exe) + ".sig", sig)
    public = read(tauri / "tauri.conf.json")["plugins"]["updater"]["pubkey"]
    require(digest(public.encode()) == read(LEDGER)["windowsUpdaterPublicKeySha256"], "Public key changed")
    # Tauri transports the Minisign text envelopes in base64. Only the verifier consumes decoded copies.
    for path, data in ((src / "original.pub", public), (src / "installer.minisig", sig.read_text().strip())):
        path.write_bytes(base64.b64decode(data, validate=True))
    command(["minisign", "-Vm", dest, "-p", src / "original.pub", "-x", src / "installer.minisig"],
            src, public_env)
    return dest, {"version": v, "updaterSigned": True}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("target", choices=("Android", "Windows"))
    parser.add_argument("--version", default="")
    parser.add_argument("--preview", action="store_true")
    args = parser.parse_args()
    require(not args.preview or args.target == "Windows", "Preview is Windows only")
    authorize()
    values = plan(ROOT, args.target, args.version)
    key = args.target.lower()
    frozen = client_sources(ROOT)
    final = ROOT / "out" / ("windows-test" if args.preview else key)
    require(not final.exists(), "Use a clean artifact directory")
    final.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=final.parent) as work:
        temp = Path(work)
        src = stage(ROOT, temp, key, frozen)
        require(plan(ROOT, args.target, args.version) == values, "Release plan changed while staging")
        dst = temp / "verified"
        dst.mkdir()
        package = android if key == "android" else windows
        env = {k: v for k, v in os.environ.items()
               if not k.startswith(("ACTIONS_", "GITHUB_", "GH_TOKEN", "HOMEDROP_GITHUB_"))}
        if key == "windows":
            env = {k: v for k, v in env.items() if not k.startswith("ANDROID_KEY")}
        else:
            env = {k: v for k, v in env.items() if not k.startswith("TAURI_SIGNING_")}
        artifact, meta = windows(src, dst, values, env, preview=True) if args.preview else package(src, dst, values, env)
        require(plan(ROOT, args.target, args.version) == values, "Release plan changed during packaging")
        require(artifact.stat().st_size > 0, "Empty installer")
        meta.update(size=artifact.stat().st_size, sha256=file_sha(artifact))
        (dst / ("homedrop-windows-test.json" if args.preview else f"homedrop-{key}.json")).write_bytes((json.dumps(meta) + "\n").encode())
        sums = "".join(f"{file_sha(p)}  {p.name}\n" for p in sorted(dst.iterdir()))
        (dst / "SHA256SUMS.txt").write_bytes(sums.encode())
        dst.rename(final)


if __name__ == "__main__":
    main()

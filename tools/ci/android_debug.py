"""Offline-only test package. Never produces production update assets."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

from client import command, file_sha, stage, stage_android_ledger
from plan import ROOT, authorize, client_sources, plan, require


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", default="")
    parser.add_argument("--parallel", action="store_true", help="Separate test application for existing debug users")
    args = parser.parse_args()
    variant = "preview" if args.parallel else "debug"
    authorize()
    values = plan(ROOT, "Android", args.version)
    final = ROOT / "out" / ("android-" + variant)
    require(not final.exists(), "Use a clean debug artifact directory")
    final.parent.mkdir(exist_ok=True)
    env = {k: v for k, v in os.environ.items()
           if not k.startswith(("ANDROID_KEY", "TAURI_SIGNING_", "ACTIONS_", "GITHUB_", "GH_TOKEN", "HOMEDROP_GITHUB_", "HOMEDROP_SIGNER"))}
    env.update(HOMEDROP_VERSION_NAME=values["android"], HOMEDROP_VERSION_CODE=values["code"])
    with tempfile.TemporaryDirectory(dir=final.parent) as work:
        temp = Path(work)
        src = stage(ROOT, temp, "android", client_sources(ROOT))
        config = stage_android_ledger(temp, env)
        require(plan(ROOT, "Android", args.version) == values, "Debug plan changed")
        command(["gradle", "--no-daemon", "-PhomeDropPreview=" + str(args.parallel).lower(), ":app:assembleDebug"], src, env)
        dst = temp / "verified"
        dst.mkdir()
        apk = dst / f"homedrop-android-{variant}.apk"
        shutil.copyfile(src / "app/build/outputs/apk/debug/app-debug.apk", apk)
        sdk = Path(env["ANDROID_HOME"]) / "build-tools/35.0.0"
        certs = command([sdk / "apksigner", "verify", "--print-certs", apk], src, env, True)
        signers = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", certs, re.M)
        require(len(signers) == 1 and signers[0].lower() != config["trustedSignerSha256"],
                "Expected a distinct debug signer")
        badging = command([sdk / "aapt2", "dump", "badging", apk], src, env, True)
        info = badging.splitlines()[0]
        package = config["applicationId"] + "." + variant
        for key, expected in (("name", package), ("versionCode", values["code"]),
                              ("versionName", values["android"])):
            require(f" {key}='{expected}'" in info, "Debug APK metadata mismatch")
        require("application-debuggable" in badging, "Expected debuggable APK")
        require(plan(ROOT, "Android", args.version) == values, "Debug plan changed during packaging")
        require(apk.stat().st_size > 0, "Empty debug installer")
        meta = {"versionName": values["android"], "versionCode": int(values["code"]),
                "applicationId": package, "buildType": "debug", "productionInstallable": False,
                "size": apk.stat().st_size, "sha256": file_sha(apk),
                "signerSha256": signers[0].lower()}
        (dst / f"homedrop-android-{variant}.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        (dst / "SHA256SUMS.txt").write_text("".join(f"{file_sha(p)}  {p.name}\n" for p in sorted(dst.iterdir())), encoding="utf-8")
        dst.rename(final)
        print("Verified debug-only package:", package, values["android"], values["code"])


if __name__ == "__main__":
    main()

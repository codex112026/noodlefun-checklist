"""Offline baseline and workflow checks. Does not launch a toolchain or an Actions job."""
import itertools
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import yaml
from allocate import append
from client import stage, stage_android_ledger
from offline import offline
from plan import (ROOT, LEDGER, MAX_CODE, TARGETS, android_entry, authorize, client_digest,
                  digest, plan, read, validate_extension, version)

MANIFEST = read(ROOT / "docs/r5/baseline.json")
FROZEN = MANIFEST["frozenClients"]
B = (ROOT / ".github/workflows/homedrop-manual.yml").read_text(encoding="utf-8")
A = offline(B) if "# BEGIN MANUAL ONLY" in B else B
PIN = "a" * 64  # synthetic test digest, never accepted by the real ledger


def empty_ledger():
    return dict(read(LEDGER), android={"applicationId": "com.lotus.homedrop",
                "trustedSignerSha256": None, "highestPriorCode": None, "releases": []})


class UniqueLoader(yaml.BaseLoader):
    def construct_mapping(self, node, deep=False):
        keys = [k.value for k, _ in node.value]
        if len(set(keys)) != len(keys):
            raise ValueError("Duplicate key in workflow")
        return super().construct_mapping(node, deep=deep)


def parse(text):
    return yaml.load(text, Loader=UniqueLoader)


def hashes(subdir):
    result = {}
    for folder, dirs, files in os.walk(ROOT / subdir):
        dirs[:] = sorted(set(dirs) - {"build", ".gradle", ".kotlin", "dist", "node_modules", "gen", "target", "__pycache__"})
        for name in files:
            path = Path(folder) / name
            if name != "local.properties":
                result[path.relative_to(ROOT).as_posix()] = digest(path.read_bytes())
    return result


class Baseline(unittest.TestCase):
    def test_exact_server(self):
        self.assertEqual(read(ROOT / "docs/r5/server.sha256.json"), hashes("server"))

    def test_clients_match_active_manifests(self):
        self.assertEqual(hashes("android"), read(ROOT / "docs/r5/android.sha256.json"))
        self.assertEqual(hashes("windows"), read(ROOT/"docs/r5/windows.sha256.json"))

    def test_pr_inclusion(self):
        affected = MANIFEST["pr11Affected"]
        self.assertEqual(len(affected), 17)
        self.assertTrue(all(v["main"] != v["local"] for v in affected.values()))
        self.assertEqual(sum(v["local"] == v["pr11"] for v in affected.values()), 6)

    @patch.dict(os.environ, {"ANDROID_LEDGER_SHA256": ""})
    def test_mismatched_clients_block_build(self):
        for target in ("Android", "Windows", "All"):
            if target == "Windows":
                self.assertEqual(plan(ROOT, target)["windows"], read(LEDGER)["windows"])
            else:
                with self.assertRaises(ValueError):
                    plan(ROOT, target)

    def test_staging_excludes_untracked_inputs(self):
        with tempfile.TemporaryDirectory() as d:
            src = Path(d)
            (src / "android").mkdir()
            (src / "android/a").write_bytes(b"ok")
            (src / "android/unlisted").write_bytes(b"extra")
            manifest = {"android/a": digest(b"ok")}
            client_digest(src, "android", manifest)
            result = stage(src, src / "staging", "android", manifest)
            self.assertEqual([p.name for p in result.iterdir()], ["a"])
            (src / "android/a").write_bytes(b"changed")
            with self.assertRaises(ValueError):
                stage(src, src / "staging2", "android", manifest)

    def test_server_plan(self):
        for arch in ("amd64", "arm64"):
            self.assertEqual(plan(ROOT, "Server", arch=arch), {"server": "0.6.0-alpha.14", "arch": arch})
        for args in [("Server", "0.0.1"), ("Server", "", "invalid"), ("server", "")]:
            with self.assertRaises(ValueError):
                plan(ROOT, *args)


class Versions(unittest.TestCase):
    def test_authorized_snapshot(self):
        data = read(LEDGER)
        android = data["android"]
        entry = android_entry(android)
        self.assertEqual(android["highestPriorCode"], 1032)
        self.assertEqual(android["trustedSignerSha256"],
                         "124edbc03506f0585e4250968c890264cb72ce031f5b3ab61e8a823c8854e738")
        self.assertEqual(android["releases"][0]["versionCode"], 1033)
        self.assertEqual(android["releases"][1]["versionCode"], 1034)
        self.assertEqual(android["releases"][2]["versionCode"], 1035)
        self.assertEqual((android["releases"][3]["versionCode"],android["releases"][3]["versionName"]), (1036,"0.5.0-alpha.4"))
        self.assertEqual((android["releases"][-2]["versionCode"],android["releases"][-2]["versionName"]), (1047,"0.5.0-alpha.15"))
        self.assertEqual((entry["versionCode"],entry["versionName"]), (1048,"0.5.0-alpha.16"))
        self.assertEqual(data["windows"], "0.5.0-alpha.13")
        self.assertEqual(android["releases"][0]["versionName"], "0.5.0-alpha.1")
        with patch.dict(os.environ, {"ANDROID_LEDGER_SHA256": digest(LEDGER.read_bytes())}):
            expected = {"android": entry["versionName"], "code": str(entry["versionCode"])}
            self.assertEqual(plan(ROOT, "Android", data["androidVersion"]), expected)
            self.assertEqual(plan(ROOT, "All"), dict(expected, windows=data["windows"],
                                                    server=data["server"], arch="amd64"))

    def test_windows_lock(self):
        src = ROOT / "windows"
        v = read(LEDGER)["windows"]
        self.assertEqual(read(src/"package-lock.json")["packages"][""]["version"], v)
        self.assertIn('version = "' + v + '"', (src/"src-tauri/Cargo.toml").read_text().split("[build-dependencies]")[0])
        self.assertIn('name = "homedrop"\nversion = "'+v+'"', (src/"src-tauri/Cargo.lock").read_text())
        self.assertIn('"npm.cmd", "ci"', (ROOT/"tools/ci/client.py").read_text())
        manifest = read(ROOT/"docs/r5/windows.sha256.json")
        with tempfile.TemporaryDirectory() as d:
            staged = stage(ROOT, Path(d), "windows", manifest)
            client_digest(Path(d), "windows", manifest)
            (staged/"src/App.tsx").write_bytes(b"changed")
            with self.assertRaises(ValueError):
                client_digest(Path(d), "windows", manifest)

    def test_gradle_snapshot(self):
        with tempfile.TemporaryDirectory() as d:
            target = Path(d)
            for env in ({}, {"ANDROID_LEDGER_SHA256": "0"*64}):
                with self.assertRaises(ValueError):
                    stage_android_ledger(target, env)
            self.assertFalse((target / "tools").exists())
            config = stage_android_ledger(target, {"ANDROID_LEDGER_SHA256": digest(LEDGER.read_bytes())})
            self.assertEqual(config, read(LEDGER)["android"])
            self.assertEqual((target / "tools/ci/versions.json").read_bytes(), LEDGER.read_bytes())

    def test_invalid_input(self):
        for v in ["", "v1.0.0", "1.2", "1.0.0\n", "$(id)", "0.1.0;echo", "01.2.3", "1.2.3-", "../"]:
            with self.assertRaises(ValueError):
                version(v)

    def test_ledger(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "versions.json"
            path.write_text(json.dumps(empty_ledger()))
            start = digest(path.read_bytes())
            entry = append(path, start, 1100, "0.4.6-alpha", PIN, "b" * 64)
            self.assertEqual(entry["versionCode"], 1101)
            for stale, floor, signer, name in [(True,1101,PIN,"0.4.7"), (False,1100,PIN,"0.4.7"),
                    (False,1101,"c"*64,"0.4.7"), (False,1101,PIN,"0.4.6-alpha")]:
                before = path.read_bytes()
                with self.assertRaises(ValueError):
                    append(path, start if stale else digest(before), floor, name, "b"*64, signer)
                self.assertEqual(before, path.read_bytes())
            previous = read(path)
            append(path, digest(path.read_bytes()), 1101, "0.4.7", PIN, "b"*64)
            self.assertEqual(android_entry(read(path)["android"])["versionCode"], 1102)
            for val in [1101, 0, MAX_CODE + 1, True, 1102.0]:
                data = read(path)["android"]
                data["releases"][-1]["versionCode"] = val
                with self.assertRaises(ValueError):
                    android_entry(data)
            data = read(path)
            data["android"]["releases"][0]["sourceSha256"] = "c" * 64
            with self.assertRaises(ValueError):
                validate_extension(previous, data)

    def test_shared_ledger_digest_and_sources(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            for name in ("tools/ci", "docs/r5", "android"):
                (root / name).mkdir(parents=True)
            file = root / "android/app.kt"
            file.write_bytes(b"fixture")
            frozen = {"android/app.kt": digest(file.read_bytes())}
            (root / "docs/r5/baseline.json").write_text(json.dumps({"frozenClients":{"local":frozen}}))
            ledger = root / "tools/ci/versions.json"
            (root / "docs/r5/android.sha256.json").write_text(json.dumps(frozen))
            (root / "docs/r5/windows.sha256.json").write_text(json.dumps({"windows/foo": PIN}))
            ledger.write_text(json.dumps(dict(empty_ledger(), androidVersion="0.5.0")))
            source = client_digest(root, "android", frozen)
            append(ledger, digest(ledger.read_bytes()), 1300, "0.5.0", source, PIN)
            for pin in ("", "b"*64):
                with patch.dict(os.environ, {"ANDROID_LEDGER_SHA256":pin}):
                    with self.assertRaises(ValueError):
                        plan(root, "Android")
            with patch.dict(os.environ, {"ANDROID_LEDGER_SHA256":digest(ledger.read_bytes())}):
                self.assertEqual(plan(root,"Android","0.5.0")["code"], "1301")
                file.write_bytes(b"other")
                with self.assertRaises(ValueError):
                    plan(root, "Android")

    def test_uninitialized_identity_denied(self):
        for key in ("highestPriorCode", "trustedSignerSha256"):
            data = {"applicationId":"com.lotus.homedrop", "highestPriorCode":123,
                    "trustedSignerSha256":PIN, "releases":[{"versionCode":124,
                    "sourceSha256":PIN,"versionName":"0.4.6-alpha"}]}
            data[key] = None
            with self.assertRaises(ValueError):
                android_entry(data)

    def test_no_independent_numbers(self):
        for f in [*(ROOT / "tools/ci").glob("*.py"), ROOT / "tools/ci/server.sh"]:
            if f.name != "test_p0.py":
                self.assertNotRegex(f.read_text(), "GITHUB_RUN_NUMBER|github.run_number|rev-list --count")
        self.assertNotRegex(B, "GITHUB_RUN_NUMBER|github.run_number|rev-list --count|assembleDebug")


class Isolation(unittest.TestCase):
    def test_offline_embedded_ledger(self):
        self.assertNotIn("vars.", A)
        self.assertNotIn("secrets.", A)
        pin = parse(A)["env"]["ANDROID_LEDGER_SHA256"]
        self.assertEqual(pin, digest(LEDGER.read_bytes()))
        with patch.dict(os.environ, {"ANDROID_LEDGER_SHA256": pin}, clear=True):
            self.assertEqual(plan(ROOT, "Android")["code"], "1048")
            self.assertEqual(plan(ROOT, "All")["code"], "1048")
        if A != B:
            self.assertEqual(parse(B)["env"]["ANDROID_LEDGER_SHA256"], "${{ vars.ANDROID_LEDGER_SHA256 }}")

    def test_windows_verifier_pinned_x64(self):
        self.assertNotIn("secrets.", A)
        self.assertIn("client.py Windows --preview", A)
        self.assertIn("path: out/windows-test/", A)
        for src in (() if A == B else (B,)):
            steps = parse(src)["jobs"]["windows"]["steps"]
            install, = [s for s in steps if s.get("name") == "Install digest-pinned Minisign verifier"]
            build, = [s for s in steps if "client.py Windows" in s.get("run", "")]
            self.assertLess(steps.index(install), steps.index(build))
            self.assertEqual(install["shell"], "pwsh")
            self.assertNotIn("secrets.", str(install))
            script = install["run"]
            self.assertNotRegex(script, r"(?i)Get-ChildItem|\$env:ARCH\b")
            checks = ["$env:RUNNER_ARCH -ne 'X64'", "minisign-2.0.1-win64.zip",
                      "c96dba875b7b8ad9c0e5f1341182ee1854f03f8b0315dfd7faa39a9770297bf9",
                      "Expand-Archive", "minisign-win64/x86_64", "minisign.exe",
                      "6a77aa1044fcb96f507263baeca5e895193e41608de759ef8e8f7e6d210bf438",
                      "$bin | Out-File -FilePath $env:GITHUB_PATH"]
            positions = [script.index(s) for s in checks]
            self.assertEqual(positions, sorted(positions))
            self.assertEqual(script.count("$env:GITHUB_PATH"), 1)
            for name in ("TAURI_SIGNING_PRIVATE_KEY", "TAURI_SIGNING_PRIVATE_KEY_PASSWORD"):
                self.assertIn("secrets." + name, build["env"][name])

    def test_only_manual(self):
        self.assertEqual([p.name for p in (ROOT / ".github/workflows").iterdir()], ["homedrop-manual.yml"])
        for src in (A, B):
            wf = parse(src)
            self.assertEqual(list(wf["on"]), ["workflow_dispatch"])
            inputs = wf["on"]["workflow_dispatch"]["inputs"]
            self.assertEqual(inputs["target"]["options"], list(TARGETS))
            self.assertEqual(inputs["architecture"]["options"], ["amd64","arm64"])
            self.assertEqual(inputs["bella_do_it"]["type"], "boolean")
            self.assertEqual(inputs["bella_do_it"]["default"], "false")
            self.assertEqual(wf["permissions"], {"contents": "read"})
            for name, job in wf["jobs"].items():
                condition = job["if"]
                for required in ("github.event_name == 'workflow_dispatch'", "inputs.bella_do_it == true",
                                 "github.ref == 'refs/heads/main'"):
                    self.assertIn(required, condition)
                if name in ("server", "android", "windows"):
                    self.assertEqual(job["needs"], "plan")
                    self.assertIn("inputs.target == '" + name.title() + "'", condition)
                    self.assertIn("inputs.target == 'All'", condition)
                if name != "publish":
                    self.assertNotIn("permissions", job)
                for step in job["steps"]:
                    if "uses" in step:
                        self.assertRegex(step["uses"], r"@[a-f0-9]{40}$")

    def test_release_separation(self):
        a,b = parse(A),parse(B)
        self.assertNotIn("publish", a["on"]["workflow_dispatch"]["inputs"])
        self.assertNotIn("publish", a["jobs"])
        self.assertNotRegex(A, r"ghcr\.io|gh release|docker push|packages: write|contents: write|GITHUB_TOKEN")
        self.assertIn("android_debug.py --parallel", A)
        self.assertIn("path: out/android-preview/", A)
        self.assertIn("name: homedrop-android-preview", A)
        self.assertNotRegex(A, r"ANDROID_KEY|client.py Android")
        if A == B:
            self.assertIn("Offline Build", B)
            return
        flag = b["on"]["workflow_dispatch"]["inputs"]["publish"]
        self.assertEqual((flag["type"], flag["default"]), ("boolean","false"))
        gate = b["jobs"]["publish"]["if"]
        for s in ("inputs.publish == true", "needs.plan.result == 'success'", "needs.server.result == 'success'",
                  "needs.android.result == 'success'", "needs.windows.result == 'success'", "!cancelled()"):
            self.assertIn(s, gate)
        self.assertIn("client.py Android",B)
        self.assertNotIn("android_debug.py",B)
        self.assertEqual(a["jobs"]["android"]["if"], b["jobs"]["android"]["if"])
        for job in ("server",):
            self.assertEqual(a["jobs"][job], b["jobs"][job])
        with self.assertRaises(ValueError):
            offline(B.replace("# END MANUAL ONLY", "# broken", 1))

    def test_script_guard(self):
        for flag, event, ref in itertools.product(("false", "", "true", "1", "TRUE"),
                ("workflow_dispatch", "pull_request", "schedule", "push", "release", "workflow_call"),
                ("refs/heads/main", "refs/heads/feature", "refs/tags/new")):
            with patch.dict(os.environ, {"BELLA_DO_IT":flag, "GITHUB_ACTIONS":"true",
                     "GITHUB_EVENT_NAME":event, "GITHUB_REF":ref}, clear=True):
                if (flag, event, ref) == ("true","workflow_dispatch","refs/heads/main"):
                    authorize()
                else:
                    with self.assertRaises(ValueError):
                        authorize()

    def test_bash_syntax(self):
        subprocess.run(["bash","-n", ROOT / "tools/ci/server.sh"], check=True)
        for src in (A,B):
            for job in parse(src)["jobs"].values():
                for step in job["steps"]:
                    shell = step.get("shell", "pwsh" if job["runs-on"] == "windows-latest" else "bash")
                    if "run" in step and shell == "bash":
                        subprocess.run(["bash","-n"],input=step["run"],text=True,check=True)

    def test_deploy_defaults(self):
        template = (ROOT / "deploy/compose.offline.yaml.in").read_text()
        offline_service = parse(template.replace("@SERVER_IMAGE@", "lotus-homedrop-server:0.6.0-alpha.14"))["services"]["homedrop-server"]
        normal = parse((ROOT / "deploy/compose.yaml").read_text())["services"]["homedrop-server"]
        self.assertEqual(offline_service["pull_policy"], "never")
        self.assertNotIn("ghcr.io", template)
        for service in (normal, offline_service):
            self.assertEqual(service["volumes"], ["./data:/app/data", "./keys:/app/keys:ro"])
            for name in ("HOMEDROP_ADMIN_PASSWORD","HOMEDROP_GITHUB_TOKEN"):
                self.assertEqual(service["environment"][name], "$" + "{" + name + ":-}")
        env = [line.split("=", 1)[0] for line in (ROOT / "deploy/.env.example").read_text().splitlines() if "=" in line and not line.startswith("#")]
        self.assertEqual(len(env),len(set(env)))


if __name__ == "__main__":
    unittest.main(verbosity=2)

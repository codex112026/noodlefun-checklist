"""Run local validation without GitHub Actions. Missing tools are failures, not passes."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=['server', 'windows', 'android', 'all'])
    args = parser.parse_args()
    from ci.plan import authorize, plan
    authorize()
    plan(ROOT, args.platform.title())
    results = []
    def run(label, cwd, *command):
        exe = shutil.which(command[0])
        if not exe:
            results.append((label, 'BLOCKED: missing ' + command[0]))
            return False
        print(f'\n=== {label} ===', flush=True)
        try:
            code = subprocess.run([exe, *command[1:]], cwd=ROOT / cwd, check=False).returncode
        except OSError as exc:
            results.append((label, f'BLOCKED: {exc}'))
            return False
        results.append((label, 'PASS' if code == 0 else f'FAIL ({code})'))
        return code == 0
    if args.platform in ('server', 'all'):
        run('Go tests', 'server', 'go', 'test', '-count=1', './...')
        run('Go race tests', 'server', 'go', 'test', '-race', './...')
        run('Go vet', 'server', 'go', 'vet', './...')
        with tempfile.TemporaryDirectory() as tmp:
            run('Server build', 'server', 'go', 'build', '-o', str(Path(tmp) / 'homedrop-server'), './cmd/server')
    if args.platform in ('windows', 'all'):
        if os.name != 'nt':
            results.append(('Windows native validation', 'BLOCKED: requires Windows'))
        else:
            if run('Frontend dependencies', 'windows', 'npm', 'install', '--no-audit', '--no-fund'):
                run('Frontend typecheck/build', 'windows', 'npm', 'run', 'build')
                run('Rust tests', 'windows/src-tauri', 'cargo', 'test')
                run('Tauri build', 'windows', 'npm', 'run', 'tauri', '--', 'build', '--no-bundle')
            else:
                results.append(('Windows build/tests', 'BLOCKED: dependency installation failed'))
    if args.platform in ('android', 'all'):
        run('Android unit tests', 'android', 'gradle', 'testDebugUnitTest')
    print('\n=== Validation summary ===')
    for label, status in results:
        print(f'{label}: {status}')
    return 0 if all(status == 'PASS' for _, status in results) else 1

if __name__ == '__main__':
    sys.exit(main())

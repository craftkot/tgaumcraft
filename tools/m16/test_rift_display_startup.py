#!/usr/bin/env python3
"""Regression tests for the Xvfb readiness gate used by the M16 client smoke."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
HELPER = ROOT / "tools/m16/wait_for_xvfb.sh"
GENERATOR = ROOT / "tools/client_rift_ambient_sound_smoke.py"


class RiftDisplayStartupTest(unittest.TestCase):
    def make_fake_xdpyinfo(self, directory: Path) -> Path:
        executable = directory / "xdpyinfo"
        executable.write_text(
            """#!/usr/bin/env bash
count=0
if [[ -f "$TC_XDPYINFO_COUNT" ]]; then count=$(cat "$TC_XDPYINFO_COUNT"); fi
count=$((count + 1))
printf '%s\\n' "$count" > "$TC_XDPYINFO_COUNT"
if (( count < TC_XDPYINFO_READY_AFTER )); then echo 'display not ready' >&2; exit 1; fi
echo 'name of display: :99'
"""
        )
        executable.chmod(0o755)
        return executable

    def run_wait(self, env: dict[str, str], pid: int, root: Path, polls: str = "8") -> subprocess.CompletedProcess[str]:
        command = [
            "bash", "-c",
            'source "$1"; wait_for_xvfb "$2" "$3" "$4" "$5" "$6" "$7" "$8"',
            "test-rift-display", str(HELPER), str(pid), ":99",
            str(root / "display.txt"), str(root / "xdpyinfo.log"),
            str(root / "xvfb.log"), str(root / "status.txt"), polls,
        ]
        return subprocess.run(command, env=env, text=True, capture_output=True, check=False)

    def test_delayed_display_readiness_is_retried(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            fake_bin = root / "bin"
            fake_bin.mkdir()
            self.make_fake_xdpyinfo(fake_bin)
            count_file = root / "xdpyinfo-count"
            env = os.environ.copy()
            env.update({
                "PATH": f"{fake_bin}:{env['PATH']}",
                "TC_XDPYINFO_COUNT": str(count_file),
                "TC_XDPYINFO_READY_AFTER": "3",
            })
            server = subprocess.Popen(["sleep", "30"])
            try:
                result = self.run_wait(env, server.pid, root)
            finally:
                server.terminate()
                server.wait(timeout=5)

            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertEqual(count_file.read_text().strip(), "3")
            self.assertIn("X_SERVER=PASS display=:99 polls=3", result.stdout)
            self.assertIn("name of display: :99", (root / "display.txt").read_text())

    def test_exited_x_server_fails_fast_with_startup_log(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            fake_bin = root / "bin"
            fake_bin.mkdir()
            self.make_fake_xdpyinfo(fake_bin)
            count_file = root / "xdpyinfo-count"
            (root / "xvfb.log").write_text("Xvfb failed to bind display :99\\n")
            env = os.environ.copy()
            env.update({
                "PATH": f"{fake_bin}:{env['PATH']}",
                "TC_XDPYINFO_COUNT": str(count_file),
                "TC_XDPYINFO_READY_AFTER": "1",
            })
            server = subprocess.Popen(["sleep", "30"])
            server.terminate()
            server.wait(timeout=5)
            result = self.run_wait(env, server.pid, root)

            self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
            self.assertIn("X_SERVER=FAIL process_exited", result.stderr)
            self.assertIn("Xvfb failed to bind", result.stderr)
            self.assertFalse(count_file.exists(), "xdpyinfo must not run after Xvfb exits")

    def test_generator_uses_the_readiness_gate(self) -> None:
        source = GENERATOR.read_text(encoding="utf-8")
        self.assertIn("source tools/m16/wait_for_xvfb.sh", source)
        normalized = source.replace('\\"', '"')
        self.assertIn('wait_for_xvfb "$XVFB_PID" "$DISPLAY"', normalized)


if __name__ == "__main__":
    unittest.main(verbosity=2)

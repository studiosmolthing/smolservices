"""No Docker daemon or host secrets needed for the guard arithmetic tests."""
import importlib.util
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

MODULE_PATH = Path(__file__).resolve().parents[1] / "infra/compose/vm-guard.py"
SPEC = importlib.util.spec_from_file_location("vm_guard", MODULE_PATH)
guard = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(guard)


class VmGuardTest(unittest.TestCase):
    def test_cpu_ignores_already_counted_guest_ticks_and_iowait(self):
        before = guard.cpu_ticks("cpu 100 20 30 100 10 2 3 4 5 6")
        after = guard.cpu_ticks("cpu 120 20 40 160 20 2 3 4 9 6")
        self.assertEqual(guard.cpu_percent(before, after), 30)
        with self.assertRaises(guard.CheckUnavailable):
            guard.cpu_percent(before, before)

    def test_memory_uses_available_not_free(self):
        self.assertEqual(guard.memory_percent("MemTotal: 1000 kB\nMemAvailable: 200 kB\nMemFree: 2 kB"), 80)
        with self.assertRaises(guard.CheckUnavailable):
            guard.memory_percent("MemFree: 2 kB")

    def test_disk_checks_reserved_blocks_and_inodes(self):
        stat = SimpleNamespace(f_blocks=110, f_bfree=30, f_bavail=20,
                               f_files=100, f_ffree=25, f_favail=25)
        with patch.object(guard.os, "statvfs", return_value=stat):
            self.assertEqual(guard.filesystem_usage("/"), (80, 75))
        stat.f_files = 0
        with patch.object(guard.os, "statvfs", return_value=stat):
            self.assertEqual(guard.filesystem_usage("/"), (80, None))
        with self.assertRaises(guard.CheckUnavailable):
            guard.used_percent(0, 0)

    def test_only_exact_fixed_status_lines_are_counted(self):
        logs = "\n".join((
            "tinyceo_ingress_status=429",
            "tinyceo_ingress_status=503",
            "tinyceo_ingress_status=502",
            "tinyceo_ingress_status=200",
            "arbitrary request data contains tinyceo_ingress_status=429",
            "tinyceo_ingress_status=429 appended request detail",
        ))
        self.assertEqual(guard.ingress_counts(logs), (1, 2))

    def test_confirmed_disk_threshold_preempts_other_checks(self):
        with patch.object(guard, "check_disk", return_value=True), \
                patch.object(guard, "observations") as observations:
            self.assertEqual(guard.main(["disk"]), 2)
            self.assertEqual(guard.main(["guard", "--", "docker", "compose"]), 2)
            observations.assert_not_called()

    def test_disk_unavailable_is_distinguished_from_confirmed_full(self):
        with patch.object(guard, "check_disk", side_effect=guard.CheckUnavailable("unavailable")):
            self.assertEqual(guard.main(["disk"]), 3)
        with patch.object(guard, "check_disk", return_value=False):
            self.assertEqual(guard.main(["disk"]), 0)
            with patch.object(guard, "observations", return_value=1):
                self.assertEqual(guard.main(["guard", "--", "docker", "compose"]), 1)

    def test_confirmed_disk_signal_survives_other_probe_failure(self):
        with patch.dict(guard.os.environ, {}, clear=True), \
                patch.object(guard, "local_docker_host", return_value="unix:///var/run/docker.sock"):
            with patch.object(guard, "docker_root", side_effect=guard.CheckUnavailable("unknown")), \
                    patch.object(guard, "filesystem_usage", return_value=(80, None)):
                self.assertTrue(guard.check_disk())
            with patch.object(guard, "docker_root", return_value="/docker"), \
                    patch.object(guard, "filesystem_usage", side_effect=[OSError(), (20, 75)]):
                self.assertTrue(guard.check_disk())
            with patch.object(guard, "docker_root", return_value="/docker"), \
                    patch.object(guard, "filesystem_usage", side_effect=[(20, 10), OSError()]):
                with self.assertRaises(guard.CheckUnavailable):
                    guard.check_disk()

    def test_guard_stop_only_stops_confirmed_critical_project(self):
        # Isolated temporary checkout and executable stubs: no real Docker command.
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            shutil.copyfile(MODULE_PATH.parents[2] / "run-vm.sh", path / "run-vm.sh")
            config = path / ".env.vm"
            config.touch(mode=0o600)
            config.chmod(0o600)
            python_stub = path / "python3"
            python_stub.write_text('#!/bin/sh\n'
                                   'if [ "$2" = docker-host ]; then\n'
                                   '  [ "$GUARD_TEST_REMOTE" = no ] || exit 3\n'
                                   '  echo unix:///var/run/docker.sock\n'
                                   '  exit 0\n'
                                   'fi\nexit "$GUARD_TEST_EXIT"\n', encoding="ascii")
            docker_stub = path / "docker"
            docker_stub.write_text('#!/bin/sh\n'
                                   '[ "$DOCKER_HOST" = unix:///var/run/docker.sock ] || exit 9\n'
                                   '[ -z "$DOCKER_CONTEXT" ] || exit 9\n'
                                   'printf "%s\\n" "$@" >> "$GUARD_TEST_LOG"\n',
                                   encoding="ascii")
            python_stub.chmod(0o700)
            docker_stub.chmod(0o700)
            log = path / "commands"
            for action, guard_exit, remote, expected_exit in (
                ("guard-stop", 0, "no", 0), ("guard-stop", 1, "no", 1),
                ("guard-stop", 2, "no", 2), ("guard-stop", 3, "no", 3),
                ("guard", 2, "no", 2), ("guard-stop", 2, "yes", 3),
                ("stop", 0, "yes", 3), ("stop", 0, "no", 0),
            ):
                with self.subTest(action=action, expected_exit=expected_exit, remote=remote):
                    log.unlink(missing_ok=True)
                    result = subprocess.run(["bash", "run-vm.sh", action], cwd=path,
                                            env={**os.environ, "PATH": f"{path}:{os.environ['PATH']}",
                                                 "GUARD_TEST_EXIT": str(guard_exit),
                                                 "GUARD_TEST_REMOTE": remote,
                                                 "DOCKER_CONTEXT": "test-context",
                                                 "GUARD_TEST_LOG": str(log)},
                                            capture_output=True, timeout=10)
                    self.assertEqual(result.returncode, expected_exit, result.stderr)
                    if (action == "guard-stop" and expected_exit == 2) or (action == "stop" and not expected_exit):
                        self.assertEqual(log.read_text().splitlines(), [
                            "compose", "--env-file", ".env.vm", "-p", "tiny-ceo-vm",
                            "-f", "compose.yaml", "-f", "compose.vm.yaml", "stop"])
                    else:
                        self.assertFalse(log.exists())

    def test_remote_docker_daemon_is_rejected(self):
        with patch.dict(guard.os.environ, {"DOCKER_HOST": "tcp://example.invalid:2376"}, clear=True):
            with patch.object(guard, "command") as command, \
                    patch.object(guard, "filesystem_usage", return_value=(95, 95)) as disk:
                self.assertEqual(guard.main(["guard", "--", "docker", "compose"]), 3)
                self.assertEqual(guard.main(["docker-host"]), 3)
                command.assert_not_called()
                disk.assert_not_called()


if __name__ == "__main__":
    unittest.main()

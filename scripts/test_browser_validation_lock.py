"""The checkout lock serializes builds and validation, admits nested calls, and outlives interruptions."""
import fcntl
import importlib.util
from pathlib import Path
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest

SCRIPT_NAME = "browser-validation-lock.py"


def checkout(directory):
    root = Path(directory)
    (root / "scripts").mkdir()
    script = root / "scripts" / SCRIPT_NAME
    shutil.copyfile(Path(__file__).with_name(SCRIPT_NAME), script)
    return root, script


def wait_for(path):
    deadline = time.monotonic() + 10
    while not path.exists() and time.monotonic() < deadline:
        time.sleep(.02)
    return path.exists()


@unittest.skipUnless(sys.platform in {"linux", "darwin"}, "POSIX checkout lock")
class CheckoutLockTest(unittest.TestCase):
    def hold(self, script, ready, code="import time;time.sleep(60)"):
        """Start a lock holder whose child writes its PID to ready, then runs code."""
        child = "import os,pathlib;pathlib.Path(%r).write_text(str(os.getpid()));" % str(ready) + code
        owner = subprocess.Popen([sys.executable, str(script), sys.executable, "-c", child])

        def stop():
            if ready.exists():
                try:
                    os.killpg(int(ready.read_text()), signal.SIGKILL)
                except (ProcessLookupError, ValueError):
                    pass
            if owner.poll() is None:
                owner.kill()
            owner.wait(timeout=15)
        self.addCleanup(stop)
        self.assertTrue(wait_for(ready))
        return owner

    def test_contender_stops_before_running_its_command(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            self.hold(script, root / "ready")
            marker = root / "changed"
            contender = subprocess.run(
                [sys.executable, str(script), sys.executable, "-c", "import pathlib;pathlib.Path(%r).touch()" % str(marker)],
                capture_output=True, text=True, timeout=10, env={**os.environ, "QREVY_BROWSER_LOCK_FD": "0"})
            self.assertEqual(contender.returncode, 1)
            self.assertIn("running in this checkout", contender.stderr)
            self.assertFalse(marker.exists())
            held = subprocess.run([sys.executable, str(script), "--held"], timeout=10)
            self.assertEqual(held.returncode, 1)

    def test_nested_calls_run_without_inherited_descriptors(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            marker = root / "nested"
            # Python's subprocess closes inherited descriptors, as npm does for its scripts.
            write = "import pathlib;pathlib.Path(%r).write_text('ok')" % str(marker)
            inner = ("import subprocess,sys;"
                     "assert subprocess.run([sys.executable,%r,'--held']).returncode==0;"
                     "sys.exit(subprocess.run([sys.executable,%r,sys.executable,'-c',%r]).returncode)") % (
                         str(script), str(script), write)
            result = subprocess.run([sys.executable, str(script), sys.executable, "-c", inner],
                                    capture_output=True, text=True, timeout=20)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(marker.read_text(), "ok")

    def test_separate_checkouts_run_concurrently(self):
        with tempfile.TemporaryDirectory() as first, tempfile.TemporaryDirectory() as second:
            first_root, first_script = checkout(first)
            _, second_script = checkout(second)
            self.hold(first_script, first_root / "ready")
            other = subprocess.run([sys.executable, str(second_script), "true"], capture_output=True, timeout=10)
            self.assertEqual(other.returncode, 0, other.stderr)

    @unittest.skipUnless(sys.platform == "linux", "Linux subreaper cleanup")
    def test_detached_descendants_are_cleaned_up(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            ready = root / "ready"
            code = ("import subprocess,sys,pathlib;"
                    "p=subprocess.Popen([sys.executable,'-c','import time;time.sleep(60)'],start_new_session=True);"
                    "pathlib.Path(%r).write_text(str(p.pid))" % str(ready))
            result = subprocess.run([sys.executable, str(script), sys.executable, "-c", code], timeout=15)
            self.assertEqual(result.returncode, 0)
            with self.assertRaises(ProcessLookupError):
                os.kill(int(ready.read_text()), 0)

    def run_without_subreaper(self, script, *command, **options):
        """Run the lock as on macOS, where no subreaper adopts detached descendants."""
        loader = ("import importlib.util,sys;sys.platform='darwin';"
                  "spec=importlib.util.spec_from_file_location('lock',%r);"
                  "lock=importlib.util.module_from_spec(spec);spec.loader.exec_module(lock);"
                  "sys.exit(lock.main(sys.argv[1:]))") % str(script)
        return subprocess.Popen([sys.executable, "-c", loader, *command], **options)

    def detached(self, root, linger=0, parent_wait=0):
        """Child code that starts a detached grandchild, which lingers after SIGTERM, then waits.

        The child records the grandchild's PID before waiting; with no wait, it exits at once,
        orphaning the grandchild faster than any polling. The grandchild marks when its
        SIGTERM handler is installed.
        """
        ready, armed = root / "grandchild", root / "armed"
        grandchild = ("import signal,time,pathlib;"
                      "signal.signal(signal.SIGTERM,lambda *a:(time.sleep(%s),exit(0)));"
                      "pathlib.Path(%r).touch();time.sleep(60)") % (linger, str(armed))
        child = ("import subprocess,sys,time,pathlib;"
                 "p=subprocess.Popen([sys.executable,'-c',%r],start_new_session=True);"
                 "pathlib.Path(%r).write_text(str(p.pid));time.sleep(%s)") % (grandchild, str(ready), parent_wait)
        self.addCleanup(lambda: ready.exists() and subprocess.run(["kill", "-9", ready.read_text()],
                                                                  capture_output=True))
        return child, ready, armed

    def assert_stopped(self, pid):
        with self.assertRaises(ProcessLookupError):
            os.kill(pid, 0)

    def test_without_a_subreaper_orphaned_descendants_stop_before_release(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            child, ready, _ = self.detached(root)
            owner = self.run_without_subreaper(script, sys.executable, "-c", child)
            self.assertEqual(owner.wait(timeout=30), 0)
            self.assertTrue(ready.exists())
            self.assert_stopped(int(ready.read_text()))
            after = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
            self.assertEqual(after.returncode, 0, after.stderr)

    def test_ps_environment_output_selects_only_token_carriers(self):
        spec = importlib.util.spec_from_file_location("lock", Path(__file__).with_name(SCRIPT_NAME))
        lock = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(lock)
        output = ("  101 /usr/local/bin/node scripts/serve.mjs PATH=/usr/bin QREVY_LOCK_TOKEN=abc HOME=/Users/a\n"
                  "  102 /usr/bin/python3 -c pass QREVY_LOCK_TOKEN=abcd\n"
                  "  103 /bin/echo QREVY_LOCK_TOKEN=abc\n"
                  "  104 (node)\n")
        self.assertEqual(lock.token_processes_from_ps(output, "abc"), [101, 103])

    def test_without_a_subreaper_interruption_waits_for_lingering_descendants(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            child, ready, armed = self.detached(root, linger=1, parent_wait=60)
            owner = self.run_without_subreaper(script, sys.executable, "-c", child)
            self.assertTrue(wait_for(armed))
            owner.send_signal(signal.SIGTERM)
            time.sleep(.4)
            during = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
            self.assertEqual(during.returncode, 1)
            owner.wait(timeout=30)
            self.assert_stopped(int(ready.read_text()))
            after = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
            self.assertEqual(after.returncode, 0, after.stderr)

    def test_interrupted_holder_keeps_the_lock_until_its_child_exits(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            released = root / "released"
            # The child delays its exit after SIGTERM, as a browser run finishing cleanup would.
            code = ("import signal,time,pathlib;"
                    "signal.signal(signal.SIGTERM,lambda *a:(time.sleep(1),pathlib.Path(%r).touch(),exit(0)));"
                    "time.sleep(60)") % str(released)
            owner = self.hold(script, root / "ready", code)
            owner.send_signal(signal.SIGTERM)
            time.sleep(.3)
            during = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
            self.assertEqual(during.returncode, 1)
            self.assertFalse(released.exists())
            owner.wait(timeout=15)
            self.assertTrue(released.exists())
            after = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
            self.assertEqual(after.returncode, 0, after.stderr)

    def test_killed_supervisor_keeps_the_lock_until_its_child_exits(self):
        with tempfile.TemporaryDirectory() as directory:
            root, script = checkout(directory)
            ready = root / "ready"
            owner = self.hold(script, ready)
            owner.kill()
            owner.wait(timeout=10)
            with (root / "build/browser-validation/validation.lock").open("a") as lock:
                with self.assertRaises(BlockingIOError):
                    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            os.killpg(int(ready.read_text()), signal.SIGKILL)
            deadline = time.monotonic() + 10
            while True:
                recovered = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
                if recovered.returncode == 0 or time.monotonic() >= deadline:
                    break
                time.sleep(.02)
            self.assertEqual(recovered.returncode, 0, recovered.stderr)


if __name__ == "__main__":
    unittest.main()

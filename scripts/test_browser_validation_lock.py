"""The kernel lock outlives a killed supervisor while its child is running."""
import fcntl
from pathlib import Path
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest


@unittest.skipUnless(sys.platform == "linux", "Linux browser cache")
class BrowserLockTest(unittest.TestCase):
    def test_detached_descendants_are_cleaned_up(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            script = root / "scripts/browser-validation-lock.py"
            shutil.copyfile(Path(__file__).with_name(script.name), script)
            ready = root / "ready"
            code = ("import subprocess,sys,pathlib;"
                    "p=subprocess.Popen([sys.executable,'-c','import time;time.sleep(60)'],start_new_session=True);"
                    "pathlib.Path(%r).write_text(str(p.pid))" % str(ready))
            result = subprocess.run([sys.executable, str(script), sys.executable, "-c", code], timeout=15)
            self.assertEqual(result.returncode, 0)
            with self.assertRaises(ProcessLookupError):
                os.kill(int(ready.read_text()), 0)

    def test_exclusion_termination_and_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            script = root / "scripts/browser-validation-lock.py"
            shutil.copyfile(Path(__file__).with_name(script.name), script)
            ready = root / "ready"
            code = "import os,time,pathlib;pathlib.Path(%r).write_text(str(os.getpid()));time.sleep(60)" % str(ready)
            owner = subprocess.Popen([sys.executable, str(script), sys.executable, "-c", code])
            child_pid = None
            try:
                deadline = time.monotonic() + 10
                while not ready.exists() and time.monotonic() < deadline:
                    time.sleep(.02)
                self.assertTrue(ready.exists())
                child_pid = int(ready.read_text())
                contender = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
                self.assertEqual(contender.returncode, 1)
                owner.kill()
                owner.wait(timeout=10)
                with (root / "build/browser-validation/validation.lock").open("a") as lock:
                    with self.assertRaises(BlockingIOError):
                        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                os.killpg(child_pid, signal.SIGKILL)
                child_pid = None
                deadline = time.monotonic() + 10
                while True:
                    recovered = subprocess.run([sys.executable, str(script), "true"], capture_output=True, timeout=10)
                    if recovered.returncode == 0 or time.monotonic() >= deadline:
                        break
                    time.sleep(.02)
                self.assertEqual(recovered.returncode, 0, recovered.stderr)
            finally:
                if child_pid:
                    try:
                        os.killpg(child_pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                if owner.poll() is None:
                    owner.terminate()
                owner.wait(timeout=15)

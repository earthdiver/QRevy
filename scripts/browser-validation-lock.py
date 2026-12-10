#!/usr/bin/env python3
"""Hold an OS lock through browser validation and terminate orphaned children."""
import ctypes
import fcntl
import os
from pathlib import Path
import signal
import subprocess
import sys
import time


def main():
    # Playwright detaches its web server into a separate process group. Adopt
    # orphaned descendants so cleanup also covers those detached processes.
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
        raise OSError(ctypes.get_errno(), "Cannot supervise browser descendants")
    root = Path(__file__).resolve().parents[1]
    directory = root / "build/browser-validation"
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "validation.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("Browser validation is already running; wait for its completion.", file=sys.stderr)
            return 1
        environment = dict(os.environ, QREVY_BROWSER_LOCK_FD=str(lock.fileno()))
        child = subprocess.Popen(sys.argv[1:], env=environment, pass_fds=(lock.fileno(),), start_new_session=True)
        def stop(signum, frame):
            raise KeyboardInterrupt
        signal.signal(signal.SIGTERM, stop)
        try:
            return child.wait()
        except KeyboardInterrupt:
            return 130
        finally:
            try:
                os.killpg(child.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            try:
                child.wait(timeout=10)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()
            deadline = time.monotonic() + 10
            while True:
                descendants = (Path(f"/proc/{os.getpid()}/task/{os.getpid()}/children")
                               .read_text().split())
                if not descendants:
                    break
                for pid in descendants:
                    try:
                        os.kill(int(pid), signal.SIGTERM if time.monotonic() < deadline else signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                while True:
                    try:
                        if os.waitpid(-1, os.WNOHANG)[0] == 0:
                            break
                    except ChildProcessError:
                        break
                time.sleep(.02)



if __name__ == "__main__":
    sys.exit(main())

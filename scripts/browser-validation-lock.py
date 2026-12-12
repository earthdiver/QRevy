#!/usr/bin/env python3
"""Serialize PWA builds and browser validation in one checkout and supervise their processes.

Usage: browser-validation-lock.py COMMAND [ARG...]
       browser-validation-lock.py --held

The lock belongs to the checkout that contains this script, so separate worktrees
run independently. While another process holds it, a command runs only when the
holder is one of its ancestors (a nested call such as `npm run build` inside
`scripts/check-web.sh`); otherwise it stops before the command can change files.
Nesting is verified from the kernel lock and the holder's process ancestry, not
from inherited environment variables or descriptors, which npm does not pass on.
`--held` exits successfully only inside such a holder's process tree.
"""
import fcntl
import os
from pathlib import Path
import signal
import secrets
import subprocess
import sys
import threading
import time

LOCK = Path(__file__).resolve().parents[1] / "build/browser-validation/validation.lock"
# Without a subreaper, supervised processes inherit this variable so cleanup can find
# descendants that left the process tree, however briefly their parents lived.
TOKEN_VARIABLE = "QREVY_LOCK_TOKEN"


def parent_of(pid):
    if sys.platform == "linux":
        try:
            # The command name may contain spaces or parentheses; fields follow the last ")".
            return int(Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[1])
        except (OSError, IndexError, ValueError):
            return None
    result = subprocess.run(["ps", "-o", "ppid=", "-p", str(pid)], capture_output=True, text=True)
    try:
        return int(result.stdout)
    except ValueError:
        return None


def holder_is_ancestor():
    try:
        holder = int(LOCK.read_text().split()[0])
    except (OSError, IndexError, ValueError):
        return False
    pid, seen = os.getppid(), set()
    while pid and pid > 1 and pid not in seen:
        if pid == holder:
            return True
        seen.add(pid)
        pid = parent_of(pid)
    return False


def held():
    # Probe the kernel lock only when an ancestor is recorded, so an ordinary
    # check cannot briefly take the lock from a starting holder.
    if not holder_is_ancestor():
        return False
    with LOCK.open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return True
    return False


def process_table():
    """Map each process to (parent, zombie, start time); the start time identifies it across PID reuse."""
    result = subprocess.run(["ps", "-A", "-o", "pid=,ppid=,stat=,lstart="],
                            capture_output=True, text=True, check=True)
    table = {}
    for line in result.stdout.splitlines():
        fields = line.split()
        if len(fields) >= 4:
            table[int(fields[0])] = (int(fields[1]), fields[2].startswith("Z"), " ".join(fields[3:]))
    return table


def token_processes_from_ps(output, token):
    """Select PIDs from `ps -E -o pid=,command=` output whose environment carries the token."""
    marker = f"{TOKEN_VARIABLE}={token}"
    return [int(line.split(None, 1)[0]) for line in output.splitlines()
            if line.strip() and marker in line.split()[1:]]


def token_processes(token):
    """Find live processes that inherited the token, including orphans adopted by the system."""
    marker = f"{TOKEN_VARIABLE}={token}".encode()
    proc = Path("/proc")
    if (proc / "self/environ").exists():
        found = []
        for entry in proc.iterdir():
            if entry.name.isdigit():
                try:
                    # Zombies report an empty environment and are not counted.
                    if marker in (entry / "environ").read_bytes().split(b"\0"):
                        found.append(int(entry.name))
                except OSError:
                    pass
        return found
    result = subprocess.run(["ps", "-A", "-ww", "-E", "-o", "pid=,command="],
                            capture_output=True, text=True, check=True)
    return token_processes_from_ps(result.stdout, token)


class DescendantTracker:
    """Remember every descendant seen, so orphans that leave the process tree are still stopped.

    Without a Linux subreaper, a detached process whose parent exits is adopted by
    the system and can no longer be found from the supervised child. The inherited
    token finds such orphans at any time. Polling also keeps the identity of
    descendants that replace their environment, provided they were seen once.
    """
    interval = .25

    def __init__(self, root):
        self.known = {}
        self.guard = threading.Lock()
        self.done = threading.Event()
        entry = process_table().get(root)
        if entry:
            self.known[root] = entry[2]
        self.thread = threading.Thread(target=self.poll, daemon=True)
        self.thread.start()

    def poll(self):
        while not self.done.wait(self.interval):
            try:
                self.alive()
            except (OSError, subprocess.CalledProcessError):
                pass

    def alive(self):
        table = process_table()
        with self.guard:
            changed = True
            while changed:
                changed = False
                for pid, (parent, _, start) in table.items():
                    if (pid not in self.known and parent in self.known and parent in table
                            and table[parent][2] == self.known[parent]):
                        self.known[pid] = start
                        changed = True
            return [pid for pid, start in self.known.items()
                    if pid in table and table[pid][2] == start and not table[pid][1]]

    def stop(self):
        self.done.set()
        self.thread.join()


def supervise(command, lock):
    if sys.platform == "linux":
        # Playwright detaches its web server into a separate process group. Adopt
        # orphaned descendants so cleanup also covers those detached processes.
        import ctypes
        libc = ctypes.CDLL(None, use_errno=True)
        if libc.prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
            raise OSError(ctypes.get_errno(), "Cannot supervise browser descendants")
    token = secrets.token_hex(16)
    environment = os.environ if sys.platform == "linux" else dict(os.environ, **{TOKEN_VARIABLE: token})
    # The child keeps the lock description, so the lock outlives a killed supervisor.
    child = subprocess.Popen(command, pass_fds=(lock.fileno(),), start_new_session=True, env=environment)
    tracker = None if sys.platform == "linux" else DescendantTracker(child.pid)

    def stop(signum, frame):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, stop)
    try:
        return child.wait()
    except KeyboardInterrupt:
        return 130
    finally:
        # Cleanup is bounded by its SIGKILL deadline; a repeated interrupt must not
        # release the lock while descendants are still running.
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        signal.signal(signal.SIGINT, signal.SIG_IGN)
        try:
            os.killpg(child.pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
        try:
            child.wait(timeout=10)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()
        if sys.platform == "linux":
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
        else:
            tracker.stop()
            deadline = time.monotonic() + 10
            while descendants := set(tracker.alive()) | set(token_processes(token)):
                for pid in descendants:
                    try:
                        os.kill(pid, signal.SIGTERM if time.monotonic() < deadline else signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                time.sleep(.05)


def main(argv):
    if argv == ["--held"]:
        return 0 if held() else 1
    if not argv or argv[0].startswith("--"):
        print(__doc__.split("\n\n")[1], file=sys.stderr)
        return 2
    LOCK.parent.mkdir(parents=True, exist_ok=True)
    with LOCK.open("a+") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            if not holder_is_ancestor():
                holder = LOCK.read_text().strip() or "unknown"
                print(f"Another PWA build or browser validation is running in this checkout "
                      f"(process {holder}); wait for its completion.", file=sys.stderr)
                return 1
            # Nested call: the ancestor already holds the lock and supervises this process.
            lock.close()
            sys.stdout.flush()
            sys.stderr.flush()
            try:
                os.execvp(argv[0], argv)
            except OSError as error:
                print(f"Cannot run {argv[0]}: {error}", file=sys.stderr)
                return 127
        lock.truncate(0)
        lock.write(f"{os.getpid()}\n")
        lock.flush()
        try:
            return supervise(argv, lock)
        finally:
            # Clear the holder only after every supervised descendant has exited.
            lock.truncate(0)
            lock.flush()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

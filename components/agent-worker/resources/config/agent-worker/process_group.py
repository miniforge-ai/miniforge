# Copyright 2026 Christopher Lester. Licensed under Apache 2.0.
"""Scope native turn inspection and cancellation to one Linux process group."""

import os
from pathlib import Path
import signal
import sys
import time
import uuid


PIDFD_SIGNAL_PROCESS_GROUP = 1 << 2
PROC = Path("/proc")


def stat(path):
    # comm can contain spaces, closing parentheses and newlines.
    _, separator, fields = path.read_bytes().rpartition(b") ")
    fields = fields.split()
    if not separator or len(fields) < 20:
        raise ValueError("Incomplete process stat")
    return fields


def incarnation(pid):
    fields = stat(PROC / str(pid) / "stat")
    if fields[2:4] != [str(pid).encode()] * 2:
        return None
    namespace = (PROC / "self/ns/pid").stat().st_ino
    boot = uuid.UUID((PROC / "sys/kernel/random/boot_id").read_text().strip()).hex
    return int(fields[19]), namespace, boot


def identity(ref):
    pid, start, namespace, boot = ref.split(":")
    if int(pid) < 2 or int(start) < 0 or int(namespace) < 1:
        raise ValueError("Invalid process identity")
    return int(pid), (int(start), int(namespace), uuid.UUID(boot).hex)


def last_allocated_pid():
    return (PROC / "loadavg").read_bytes().split()[-1]


def others_alive(pid, excluded=()):
    for _ in range(5):
        before = last_allocated_pid()
        for process in PROC.iterdir():
            if not process.name.isascii() or not process.name.isdecimal() or int(process.name) in excluded:
                continue
            try:
                tasks = list((process / "task").iterdir())
            except FileNotFoundError:
                try:
                    process.stat()
                except FileNotFoundError:
                    continue
                raise
            for task in tasks:
                if not task.name.isascii() or not task.name.isdecimal():
                    continue
                try:
                    fields = stat(task / "stat")
                except FileNotFoundError:
                    continue
                if int(fields[2]) == pid and fields[0] not in (b"Z", b"X"):
                    return True
        if before == last_allocated_pid():
            return False
    raise RuntimeError("The process table kept changing")


def status(directory, ref):
    pid, start = identity(ref)
    try:
        same = incarnation(pid) == start
    except FileNotFoundError:
        if others_alive(pid):
            # The leader is gone and the surviving group cannot be attributed.
            print("gone")
            return
        same = False
    if same and others_alive(pid):
        print("running")
    else:
        try:
            print((Path(directory) / "exit").read_text().strip())
        except FileNotFoundError:
            print("gone")


def drain(pid):
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
    while True:
        try:
            if not others_alive(pid, (pid, os.getpid())):
                return
        except (OSError, ValueError, RuntimeError):
            # Keep the leader around if the group cannot be inspected.
            pass
        time.sleep(0.1)


def cancel(ref):
    pid, start = identity(ref)
    # Resolve the kernel identity first. A later PID reuse cannot change
    # the target of the operation on this descriptor.
    fd = os.pidfd_open(pid)
    try:
        if incarnation(pid) != start or not others_alive(pid):
            raise ValueError("Stale or inactive process identity")
        signal.pidfd_send_signal(fd, signal.SIGTERM, None, PIDFD_SIGNAL_PROCESS_GROUP)
    finally:
        os.close(fd)


if __name__ == "__main__":
    try:
        operation, *args = sys.argv[1:]
        if operation == "probe":
            pid = os.getpid()
            if incarnation(pid) is None:
                raise ValueError("Probe is not the process group leader")
            fd = os.pidfd_open(pid)
            try:
                signal.pidfd_send_signal(fd, 0, None, PIDFD_SIGNAL_PROCESS_GROUP)
            finally:
                os.close(fd)
        elif operation == "identity":
            pid = int(args[0])
            found = incarnation(pid)
            if found is None:
                raise ValueError("Launch is not the process group leader")
            start, namespace, boot = found
            print(f"{pid}:{start}:{namespace}:{boot}")
        elif operation == "status":
            status(*args)
        elif operation == "drain":
            drain(int(args[0]))
        elif operation == "cancel":
            cancel(*args)
        else:
            raise ValueError("Unknown process operation")
    except (OSError, AttributeError, ValueError, RuntimeError) as exc:
        sys.exit(str(exc))

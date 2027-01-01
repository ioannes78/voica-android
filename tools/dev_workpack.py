#!/usr/bin/env python3
"""Local-only work-package status and bounded command evidence (POSIX)."""
import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
import uuid


def git(*args):
    return subprocess.check_output(
        ["git", *args], text=True, stderr=subprocess.DEVNULL, timeout=10
    ).strip()


def status():
    changes = git("status", "--porcelain=v1", "--untracked-files=normal")
    print(json.dumps({
        "branch": git("branch", "--show-current") or "(detached)",
        "head": git("rev-parse", "HEAD"),
        "changed_entries": len(changes.splitlines()) if changes else 0,
        "tools_present": {name: shutil.which(name) is not None
                          for name in ("java", "gradle", "adb", "python3")},
        "android_sdk_configured": bool(os.getenv("ANDROID_SDK_ROOT") or os.getenv("ANDROID_HOME")),
        "resume": "AGENTS.md -> docs/PROJECT_STATE.md",
    }, ensure_ascii=False))


def run(args):
    if os.name != "posix":
        raise ValueError("bounded process-group runner requires POSIX")
    if not 1 <= args.timeout <= 7200:
        raise ValueError("timeout must be 1..7200 seconds")
    if not re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", args.label):
        raise ValueError("label must be 1..64 safe filename characters")
    command = args.command
    if command and command[0] == "--":
        command = command[1:]
    if not command:
        raise ValueError("explicit command required after --")
    root = Path(git("rev-parse", "--show-toplevel"))
    head = git("rev-parse", "HEAD")
    branch = git("branch", "--show-current") or "(detached)"
    log_root = Path(git("rev-parse", "--git-path", "dev-workpack")).resolve()
    os.umask(0o077)
    log_root.mkdir(mode=0o700, parents=True, exist_ok=True)
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    stem = f"{stamp}-{args.label}-{uuid.uuid4().hex[:8]}"
    log = log_root / (stem + ".log")
    receipt = log_root / (stem + ".json")
    started = time.monotonic()
    result, code = "SPAWN_ERROR", 127
    with log.open("xb") as stream:
        try:
            process = subprocess.Popen(
                command, cwd=root, stdout=stream, stderr=subprocess.STDOUT,
                stdin=subprocess.DEVNULL, start_new_session=True
            )
        except OSError as exc:
            stream.write(f"process start failed: {type(exc).__name__}\n".encode())
        else:
            try:
                code = process.wait(timeout=args.timeout)
                result = "PASS" if code == 0 else "FAIL"
            except (subprocess.TimeoutExpired, KeyboardInterrupt) as exc:
                result, code = ("TIMEOUT", 124) if isinstance(exc, subprocess.TimeoutExpired) else ("INTERRUPTED", 130)
                # The group may outlive its leader. Never report timeout as success.
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    pass
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                process.wait()
    evidence = {
        "label": args.label, "head_at_start": head, "branch": branch,
        "utc_start": stamp, "result": result, "exit_code": code,
        "duration_seconds": round(time.monotonic() - started, 3),
        "timeout_seconds": args.timeout, "log": str(log),
        "scope": "local command result only; not CI or device acceptance",
    }
    with receipt.open("x", encoding="utf-8") as stream:
        json.dump(evidence, stream, ensure_ascii=False, indent=2)
        stream.write("\n")
    print(json.dumps({**evidence, "receipt": str(receipt)}, ensure_ascii=False))
    return code if code >= 0 else 128 - code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("status")
    runner = commands.add_parser("run")
    runner.add_argument("--label", required=True)
    runner.add_argument("--timeout", type=int, required=True)
    runner.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    try:
        if args.action == "status":
            status()
            return 0
        return run(args)
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        print(f"workpack: {type(exc).__name__}: operation unavailable or invalid", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())

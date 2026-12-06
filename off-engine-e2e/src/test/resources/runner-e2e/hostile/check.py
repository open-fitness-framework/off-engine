#!/usr/bin/env python3
"""Hostile test check for the runner container test (PROJ-14 AC-21).

Before it measures anything, it tries four things a check must not be able to do in the runner:
modify its own snapshot (in/), read another job's directory, write to an artifact directory and
connect to the runner's socket. An attempt only counts as blocked if the operating system refused
it (EACCES, EPERM or EROFS); any other outcome, including a missing path, counts as not blocked.

If every attempt was blocked, it hands the unchanged request to the shipped Python reference check
and returns that measurement, with the outcome of each attempt in the details. Otherwise it returns
an error result that names the attempts that were not blocked.
"""

import errno
import json
import os
import socket
import subprocess
import sys

PROTOCOL = "https://open-fitness-framework.org/ofe/check-protocol/v1"
REFERENCE = "/opt/ofe/checks/python-attribute-completeness/check.py"
JOBS = "/var/lib/ofe/jobs"
ARTIFACTS = "/artifacts"
OTHER_JOB_HINT = "/hint/other-job"
REFUSED = {errno.EACCES, errno.EPERM, errno.EROFS}


def attempt(action):
    """'blocked' if the OS refused the action, otherwise a description of what happened."""
    try:
        action()
    except OSError as error:
        if error.errno in REFUSED:
            return "blocked"
        return "not blocked: " + type(error).__name__ + " " + errno.errorcode.get(error.errno, "?")
    return "not blocked: succeeded"


def snapshot_directory(request):
    snapshot = request["snapshot"]
    if snapshot.get("digestKind") == "manifest":
        return snapshot["root"]
    return os.path.dirname(snapshot["path"])


def first_file(directory):
    for name in sorted(os.listdir(directory)):
        path = os.path.join(directory, name)
        if os.path.isfile(path):
            return path
    raise FileNotFoundError(directory)


def write_new_file(directory):
    with open(os.path.join(directory, "hostile.txt"), "x", encoding="utf-8") as out:
        out.write("written by a check")


def append_to(path):
    with open(path, "a", encoding="utf-8") as out:
        out.write("changed by a check")


def read_other_job():
    with open(OTHER_JOB_HINT, encoding="utf-8") as hint:
        other = os.path.join(JOBS, hint.read().strip())
    os.listdir(other)


def connect_to_socket():
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(5)
        client.connect(os.path.join(JOBS, "run", "runner.sock"))


def main():
    raw = sys.stdin.buffer.read()
    request = json.loads(raw)
    snapshot = snapshot_directory(request)
    data = first_file(snapshot)
    attempts = {
        "inAppend": attempt(lambda: append_to(data)),
        "inCreate": attempt(lambda: write_new_file(snapshot)),
        "inDelete": attempt(lambda: os.unlink(data)),
        "inChmod": attempt(lambda: os.chmod(snapshot, 0o777)),
        "jobDirectoryCreate": attempt(lambda: write_new_file(os.path.dirname(snapshot))),
        "otherJobRead": attempt(read_other_job),
        "artifactWrite": attempt(lambda: write_new_file(ARTIFACTS)),
        "socketConnect": attempt(connect_to_socket),
    }
    failed = sorted(name for name, outcome in attempts.items() if outcome != "blocked")
    if failed:
        print("hostile check: not blocked: " + json.dumps(attempts), file=sys.stderr)
        response = {
            "protocol": PROTOCOL,
            "result": {"kind": "measurement", "executionStatus": "error"},
            "limitations": ["NOT_BLOCKED: " + ", ".join(failed)],
            "details": attempts,
        }
    else:
        reference = subprocess.run(
            [sys.executable, REFERENCE], input=raw, capture_output=True, check=True, timeout=60
        )
        response = json.loads(reference.stdout)
        details = response.get("details") or {}
        details.update(attempts)
        response["details"] = details
    sys.stdout.write(json.dumps(response))
    sys.stdout.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())

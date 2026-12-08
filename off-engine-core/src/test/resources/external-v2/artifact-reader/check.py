#!/usr/bin/env python3
"""Test-only protocol v2 external check (PROJ-24 AC-12); never shipped.

Standard library only. Reads every artifact copy the request lists and reports in `details`
which artifacts it saw, the SHA-256 it computed for each, and what it found out about each
copy (absolute path, inside the private directory, writable or not). No paths go into the
details, so that the records of the CLI and of the runner can be compared as they are.
"""
import hashlib
import json
import os
import sys

P = "https://open-fitness-framework.org/ofe/check-protocol/v2"

req = json.loads(sys.stdin.buffer.read())
home = os.path.realpath(os.getcwd())
artifacts = []
copies = []
for entry in req.get("artifacts", []):
    ref = entry["artifact"]
    item = {"id": ref["id"], "digest": ref["digest"]["value"]}
    if "path" in entry:
        path = entry["path"]
        with open(path, "rb") as f:
            data = f.read()
        item["available"] = True
        item["sha256"] = hashlib.sha256(data).hexdigest()
        try:
            with open(path, "ab") as f:
                f.write(b"tampered")
            writable = True
        except OSError:
            writable = False
        copies.append({
            "absolute": os.path.isabs(path),
            "inside": os.path.realpath(path).startswith(home + os.sep),
            "writable": writable,
        })
    else:
        item["available"] = entry["available"]
    artifacts.append(item)

details = {
    "protocol": req["protocol"],
    "hasArtifacts": "artifacts" in req,
    "artifacts": artifacts,
    "copies": copies,
}
sys.stdout.write(json.dumps({
    "protocol": P,
    "result": {"kind": "test", "outcome": "earl:passed"},
    "details": details,
}))
sys.stdout.flush()

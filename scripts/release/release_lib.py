"""Shared helpers of the project's own release scripts (PROJ-16, PROJ-26). Standard library only.

The release itself runs on the release component of factory-pipelines (.github/workflows/release.yml);
these helpers serve only check-report-version and python-tarball, which it calls.
"""

from __future__ import annotations

import os
import re
import sys
from pathlib import Path
from typing import NoReturn

_NUM = r"(0|[1-9][0-9]*)"
# A version that is built and published: X.Y.Z (release) or X.Y.Z-rc.N (rehearsal), as in the component
BUILD_VERSION = re.compile(rf"{_NUM}\.{_NUM}\.{_NUM}(-rc\.[1-9][0-9]*)?")
TIMESTAMP = re.compile(
    r"(<project\.build\.outputTimestamp>)([^<]*)(</project\.build\.outputTimestamp>)"
)


def fail(message: str) -> NoReturn:
    """The message and, in GitHub Actions, its annotation, both on stderr; stdout stays for results."""
    print(f"ERROR: {message}", file=sys.stderr)
    if os.environ.get("GITHUB_ACTIONS") == "true":
        print(f"::error::{message}", file=sys.stderr)
    sys.exit(1)


def root() -> Path:
    """The repository root: the folder above scripts/release (also in a temporary copy)."""
    return Path(__file__).resolve().parents[2]


def require_build_version(version: str) -> None:
    if not BUILD_VERSION.fullmatch(version):
        fail(
            f"'{version}' is neither a release version <major>.<minor>.<patch> nor a rehearsal version "
            "<major>.<minor>.<patch>-rc.<n> (digits only, no leading zeros)"
        )

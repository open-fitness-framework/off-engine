"""Tests of the project's own release scripts (PROJ-16, PROJ-26). Standard library only, no network.

    python3 -m unittest discover -s scripts/release/tests -t scripts/release/tests

The release itself runs on the release component of factory-pipelines, which has its own tests. These
cover what stays here: python-tarball, check-report-version and release_lib. Every test works on a
small fake repository in a temporary folder (pom.xml with project.build.outputTimestamp, LICENSE, the
Python check folder and a copy of scripts/release), so the real working tree never changes.
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import shutil
import subprocess
import tarfile
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]

POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.open-fitness-framework</groupId>
  <artifactId>off-engine-parent</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <packaging>pom</packaging>
  <properties>
    <project.build.outputTimestamp>2026-11-28T00:00:00Z</project.build.outputTimestamp>
  </properties>
</project>
"""

LICENSE_TEXT = "                                 Apache License\n                           Version 2.0, January 2004\n"


def run(args: list[str], cwd: Path, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    full_env = {k: v for k, v in os.environ.items() if not k.startswith(("GITHUB_", "INPUT_"))}
    full_env.update(env or {})
    return subprocess.run(args, cwd=cwd, env=full_env, capture_output=True, text=True)


class FakeRepo:
    def __init__(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / "pom.xml").write_text(POM)
        (self.root / "LICENSE").write_text(LICENSE_TEXT)
        check = self.root / "checks" / "python-attribute-completeness"
        (check / "definitions").mkdir(parents=True)
        (check / "tests").mkdir()
        (check / "check.py").write_text("print('check')\n")
        (check / "check.py").chmod(0o755)
        (check / "check.json").write_text("{}\n")
        (check / "pyproject.toml").write_text("[project]\n")
        (check / "definitions" / "d.json").write_text("{}\n")
        (check / "tests" / "test_check.py").write_text("def test(): pass\n")
        shutil.copytree(SCRIPTS, self.root / "scripts" / "release", ignore=shutil.ignore_patterns("tests", "__pycache__"))

    def script(self, name: str, *args: str, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
        return run([str(self.root / "scripts" / "release" / name), *args], self.root, env)

    def close(self) -> None:
        self.tmp.cleanup()


class RepoTest(unittest.TestCase):
    def repo(self) -> FakeRepo:
        repo = FakeRepo()
        self.addCleanup(repo.close)
        return repo


class PythonTarballTest(RepoTest):
    """PROJ-16 AC-4, PROJ-26 AC-15: the reference check without its tests, reproducible."""

    def tarball(self, repo: FakeRepo, version: str) -> tuple[Path, dict[str, tarfile.TarInfo], str]:
        out = repo.root / "dist"
        result = repo.script("python-tarball", version, str(out))
        self.assertEqual(result.returncode, 0, result.stderr)
        archive = out / f"python-attribute-completeness-{version}.tar.gz"
        self.assertEqual(result.stdout.strip(), str(archive))
        with tarfile.open(archive) as tar:
            members = {m.name: m for m in tar.getmembers()}
        return archive, members, hashlib.sha256(archive.read_bytes()).hexdigest()

    def test_contents_and_reproducibility(self) -> None:
        repo = self.repo()
        archive, members, digest = self.tarball(repo, "0.1.0")
        prefix = "python-attribute-completeness-0.1.0/"
        self.assertEqual(
            sorted(members),
            [prefix + n for n in ("LICENSE", "check.json", "check.py", "definitions/d.json", "pyproject.toml")],
        )
        self.assertEqual(members[prefix + "check.py"].mode, 0o755)
        self.assertEqual(members[prefix + "check.json"].mode, 0o644)
        self.assertEqual(members[prefix + "LICENSE"].mtime, 1795824000)  # 2026-11-28T00:00:00Z
        archive.unlink()
        self.assertEqual(self.tarball(repo, "0.1.0")[2], digest)

    def test_rehearsal_version(self) -> None:
        repo = self.repo()
        _, members, _ = self.tarball(repo, "0.2.1-rc.1")
        self.assertIn("python-attribute-completeness-0.2.1-rc.1/check.py", members)

    def test_rejects_other_versions(self) -> None:
        repo = self.repo()
        for version in ("0.1.0-SNAPSHOT", "0.1", "01.0.0", "0.1.0-rc.0", "0.1.0-beta.1", "v0.1.0"):
            with self.subTest(version=version):
                result = repo.script("python-tarball", version, str(repo.root / "dist"))
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"'{version}' is neither a release version", result.stderr)
        self.assertFalse((repo.root / "dist").exists())


class CheckReportVersionTest(RepoTest):
    """PROJ-16 AC-6, PROJ-26 AC-10: the OFE's entry in the report's tools."""

    def report(self, repo: FakeRepo, version: str) -> None:
        payload = {"credentialSubject": {"assessment": {"tools": [
            {"id": "https://open-fitness-framework.org/ofe", "version": version},
            {"id": "https://example.org/other", "version": "9"},
        ]}}}
        encoded = base64.urlsafe_b64encode(json.dumps(payload).encode()).decode().rstrip("=")
        demo = repo.root / "scripts" / "appendix-a-demo"
        demo.write_text(f'#!/bin/sh\nprintf "%s" "e30.{encoded}.c2ln" > "$1/report.jws"\n')
        demo.chmod(0o755)

    def test_release_version_passes(self) -> None:
        repo = self.repo()
        self.report(repo, "0.1.0")
        result = repo.script("check-report-version", "0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("OFE version 0.1.0", result.stdout)

    def test_rehearsal_version_passes(self) -> None:
        repo = self.repo()
        self.report(repo, "0.2.1-rc.1")
        result = repo.script("check-report-version", "0.2.1-rc.1")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_other_version_fails(self) -> None:
        repo = self.repo()
        self.report(repo, "0.1.0-SNAPSHOT")
        result = repo.script("check-report-version", "0.1.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("['0.1.0-SNAPSHOT']", result.stderr)


class AnnotationsTest(RepoTest):
    """PROJ-26 AC-14: in GitHub Actions, messages and annotations go to stderr; stdout stays for results.

    off-catalogue's first release broke on an annotation that a workflow step caught with $(...).
    """

    def test_failure_annotation_on_stderr_only(self) -> None:
        repo = self.repo()
        result = repo.script("python-tarball", "0.1.0-SNAPSHOT", str(repo.root / "dist"), env={"GITHUB_ACTIONS": "true"})
        self.assertEqual(result.returncode, 1)
        self.assertEqual(result.stdout, "")
        self.assertIn("::error::'0.1.0-SNAPSHOT' is neither a release version", result.stderr)
        self.assertIn("ERROR: '0.1.0-SNAPSHOT'", result.stderr)

    def test_check_failure_annotation_on_stderr_only(self) -> None:
        repo = self.repo()
        demo = repo.root / "scripts" / "appendix-a-demo"
        demo.write_text("#!/bin/sh\necho broken >&2\nexit 3\n")
        demo.chmod(0o755)
        result = repo.script("check-report-version", "0.1.0", env={"GITHUB_ACTIONS": "true"})
        self.assertEqual(result.returncode, 1)
        self.assertEqual(result.stdout, "")
        self.assertIn("::error::scripts/appendix-a-demo failed (3)", result.stderr)

    def test_no_annotation_outside_actions(self) -> None:
        repo = self.repo()
        result = repo.script("python-tarball", "0.1.0-SNAPSHOT", str(repo.root / "dist"))
        self.assertEqual(result.returncode, 1)
        self.assertNotIn("::error::", result.stderr + result.stdout)


if __name__ == "__main__":
    unittest.main()

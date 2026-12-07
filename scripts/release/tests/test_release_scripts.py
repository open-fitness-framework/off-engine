"""Tests of the release scripts (PROJ-16, adapted from off-core's PROJ-14). Standard library only, no network.

    python3 -m unittest discover -s scripts/release/tests -t scripts/release/tests

Every test works on a small fake repository in a temporary folder (parent POM, two module
POMs, CHANGELOG.md, LICENSE, the Python check folder and a copy of scripts/release), so the real
working tree never changes.
"""

from __future__ import annotations

import base64
import hashlib
import http.server
import io
import json
import os
import shutil
import subprocess
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
REPO = SCRIPTS.parents[1]

PARENT_POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>org.open-fitness-framework</groupId>
  <artifactId>off-engine-parent</artifactId>
  <version>{version}</version>
  <packaging>pom</packaging>
  <modules>
    <module>off-engine-core</module>
    <module>off-engine-e2e</module>
  </modules>
  <properties>
    <project.build.outputTimestamp>2026-11-28T00:00:00Z</project.build.outputTimestamp>
    <some.version>1.2.3</some.version>
  </properties>
  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>org.open-fitness-framework</groupId>
        <artifactId>off-engine-core</artifactId>
        <version>${{project.version}}</version>
      </dependency>
    </dependencies>
  </dependencyManagement>
</project>
"""

MODULE_POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.open-fitness-framework</groupId>
    <artifactId>off-engine-parent</artifactId>
    <version>{version}</version>
  </parent>
  <artifactId>{artifact}</artifactId>
</project>
"""

MODULES = ("off-engine-core", "off-engine-e2e")
LICENSE_TEXT = "                                 Apache License\n                           Version 2.0, January 2004\n"

CHANGELOG = """# Changelog

## [Unreleased]

## [0.1.0]

### Added
- Everything.
"""


def run(args: list[str], cwd: Path, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    full_env = {k: v for k, v in os.environ.items() if not k.startswith(("GITHUB_", "INPUT_"))}
    full_env.update(env or {})
    return subprocess.run(args, cwd=cwd, env=full_env, capture_output=True, text=True)


class FakeRepo:
    def __init__(self, version: str = "0.1.0-SNAPSHOT", changelog: str = CHANGELOG) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / "pom.xml").write_text(PARENT_POM.format(version=version))
        for artifact in MODULES:
            (self.root / artifact).mkdir()
            (self.root / artifact / "pom.xml").write_text(MODULE_POM.format(version=version, artifact=artifact))
        (self.root / "CHANGELOG.md").write_text(changelog)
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

    def versions(self) -> list[str]:
        import re

        return [
            re.search(r"<version>([^$<][^<]*)</version>", p.read_text()).group(1)
            for p in (self.root / "pom.xml", *(self.root / m / "pom.xml" for m in MODULES))
        ]

    def close(self) -> None:
        self.tmp.cleanup()


class RepoTest(unittest.TestCase):
    def repo(self, **kwargs: str) -> FakeRepo:
        repo = FakeRepo(**kwargs)
        self.addCleanup(repo.close)
        return repo


class SetVersionTest(RepoTest):
    def test_sets_every_pom_and_keeps_other_versions(self) -> None:
        repo = self.repo()
        result = repo.script("set-version", "0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(repo.versions(), ["0.1.0"] * 3)
        parent = (repo.root / "pom.xml").read_text()
        self.assertIn("<some.version>1.2.3</some.version>", parent)
        self.assertIn("<version>${project.version}</version>", parent)
        self.assertIn("2026-11-28T00:00:00Z", parent)

    def test_rejects_an_invalid_version(self) -> None:
        repo = self.repo()
        for bad in ("0.1", "v0.1.0", "01.0.0", "0.1.0-rc1"):
            result = repo.script("set-version", bad)
            self.assertNotEqual(result.returncode, 0, bad)
        self.assertEqual(repo.versions(), ["0.1.0-SNAPSHOT"] * 3)


class CheckVersionTest(RepoTest):
    def test_passes_for_a_prepared_release(self) -> None:
        repo = self.repo(version="0.1.0")
        result = repo.script("check-version", "0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_ec1_tag_version_with_snapshot_poms_fails(self) -> None:
        repo = self.repo()
        result = repo.script("check-version", "0.1.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("off-engine-parent (pom.xml) has version 0.1.0-SNAPSHOT, the release is 0.1.0", result.stderr)
        self.assertIn("mentions a SNAPSHOT", result.stderr)

    def test_other_version_fails(self) -> None:
        repo = self.repo(version="0.1.0")
        result = repo.script("check-version", "0.2.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("the release is 0.2.0", result.stderr)

    def test_snapshot_dependency_fails(self) -> None:
        repo = self.repo(version="0.1.0")
        pom = repo.root / "off-engine-core" / "pom.xml"
        pom.write_text(pom.read_text().replace("</project>", "<dependencies><dependency><version>1.0-SNAPSHOT</version></dependency></dependencies></project>"))
        result = repo.script("check-version", "0.1.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("off-engine-core/pom.xml", result.stderr)

    def test_missing_changelog_section_fails_or_warns(self) -> None:
        repo = self.repo(version="0.2.0")
        strict = repo.script("check-version", "0.2.0")
        self.assertEqual(strict.returncode, 1)
        self.assertIn("CHANGELOG.md has no section '## [0.2.0]'", strict.stderr)
        warn = repo.script("check-version", "0.2.0", "--changelog", "warn")
        self.assertEqual(warn.returncode, 0, warn.stderr)
        self.assertIn("WARNING", warn.stderr)

    def test_snapshot_version_argument_fails(self) -> None:
        repo = self.repo()
        result = repo.script("check-version", "0.1.0-SNAPSHOT")
        self.assertEqual(result.returncode, 1)
        self.assertIn("not a release version", result.stderr)


class PrepareTest(RepoTest):
    def test_sets_version_timestamp_and_changelog_date(self) -> None:
        repo = self.repo()
        result = repo.script("prepare", "0.1.0", "--date", "2026-12-01")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(repo.versions(), ["0.1.0"] * 3)
        self.assertIn("<project.build.outputTimestamp>2026-12-01T00:00:00Z<", (repo.root / "pom.xml").read_text())
        self.assertIn("## [0.1.0] - 2026-12-01\n", (repo.root / "CHANGELOG.md").read_text())

    def test_fails_without_changelog_section_and_changes_nothing(self) -> None:
        repo = self.repo()
        result = repo.script("prepare", "0.2.0", "--date", "2026-12-01")
        self.assertEqual(result.returncode, 1)
        self.assertIn("no section '## [0.2.0]'", result.stderr)
        self.assertEqual(repo.versions(), ["0.1.0-SNAPSHOT"] * 3)
        self.assertEqual((repo.root / "CHANGELOG.md").read_text(), CHANGELOG)


class ChangelogSectionTest(RepoTest):
    def test_prints_the_section(self) -> None:
        repo = self.repo()
        result = repo.script("changelog-section", "0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "### Added\n- Everything.")

    def test_missing_section(self) -> None:
        repo = self.repo()
        self.assertEqual(repo.script("changelog-section", "0.9.0").returncode, 1)
        fallback = repo.script("changelog-section", "0.9.0", "--fallback-unreleased")
        self.assertEqual(fallback.returncode, 0)
        self.assertIn("No changes listed", fallback.stdout)


class NextSnapshotTest(RepoTest):
    def test_next_patch_snapshot_and_unreleased_section(self) -> None:
        released = CHANGELOG.replace("## [Unreleased]\n\n", "")
        repo = self.repo(version="0.1.0", changelog=released)
        result = repo.script("next-snapshot", "0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "0.1.1-SNAPSHOT")
        self.assertEqual(repo.versions(), ["0.1.1-SNAPSHOT"] * 3)
        text = (repo.root / "CHANGELOG.md").read_text()
        self.assertIn("## [Unreleased]\n\n## [0.1.0]", text)

    def test_keeps_an_existing_unreleased_section(self) -> None:
        repo = self.repo(version="0.1.9")
        result = repo.script("next-snapshot", "0.1.9")
        self.assertEqual(result.stdout.strip(), "0.1.10-SNAPSHOT")
        self.assertEqual((repo.root / "CHANGELOG.md").read_text().count("## [Unreleased]"), 1)


class FakeCentral(http.server.BaseHTTPRequestHandler):
    """Maven Central's repository: answers 200 for the paths in `published`, 404 otherwise."""

    published: set[str] = set()
    status: int | None = None

    def do_GET(self) -> None:  # noqa: N802
        code = FakeCentral.status or (200 if self.path in FakeCentral.published else 404)
        self.send_response(code)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_HEAD(self) -> None:  # noqa: N802
        self.do_GET()

    def log_message(self, *args: object) -> None:
        pass


class ResolveModeTest(RepoTest):
    def setUp(self) -> None:
        FakeCentral.published = set()
        FakeCentral.status = None
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakeCentral)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.central = f"http://127.0.0.1:{server.server_address[1]}"

    def git_repo(self) -> FakeRepo:
        repo = self.repo()
        git = lambda *a: subprocess.run(["git", *a], cwd=repo.root, check=True, capture_output=True)  # noqa: E731
        git("init", "-q", "-b", "main")
        git("-c", "user.name=t", "-c", "user.email=t@invalid", "commit", "-q", "--allow-empty", "-m", "main")
        git("update-ref", "refs/remotes/origin/main", "HEAD")
        git("switch", "-q", "-c", "other")
        git("-c", "user.name=t", "-c", "user.email=t@invalid", "commit", "-q", "--allow-empty", "-m", "other")
        return repo

    def sha(self, repo: FakeRepo, ref: str) -> str:
        return subprocess.run(["git", "rev-parse", ref], cwd=repo.root, capture_output=True, text=True).stdout.strip()

    def mode(self, repo: FakeRepo, **env: str) -> subprocess.CompletedProcess[str]:
        return repo.script("resolve-mode", env={"GITHUB_OUTPUT": "/dev/stdout", "CENTRAL_REPO_URL": self.central, **env})

    def tag(self, repo: FakeRepo, tag: str, ref: str = "main") -> subprocess.CompletedProcess[str]:
        return self.mode(repo, GITHUB_EVENT_NAME="push", GITHUB_REF_TYPE="tag", GITHUB_REF_NAME=tag, GITHUB_SHA=self.sha(repo, ref))

    def test_ac9_tag_on_main_is_a_release(self) -> None:
        repo = self.git_repo()
        result = self.tag(repo, "v0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, "version=0.1.0\ndry-run=false\nchangelog=strict\n")

    def test_ac9_tag_not_on_main_fails(self) -> None:
        repo = self.git_repo()
        result = self.tag(repo, "v0.1.0", "other")
        self.assertEqual(result.returncode, 1)
        self.assertIn("not on main", result.stderr)

    def test_ac9_bad_tag_names_fail(self) -> None:
        repo = self.git_repo()
        for tag in ("v0.1", "v0.1.0-rc1", "v01.0.0", "0.1.0", "vX"):
            result = self.tag(repo, tag)
            self.assertEqual(result.returncode, 1, tag)
            self.assertIn("is not v<major>.<minor>.<patch>", result.stderr)

    def test_ac9_branch_push_fails(self) -> None:
        repo = self.git_repo()
        result = self.mode(repo, GITHUB_EVENT_NAME="push", GITHUB_REF_TYPE="branch", GITHUB_REF_NAME="main", GITHUB_SHA=self.sha(repo, "main"))
        self.assertEqual(result.returncode, 1)
        self.assertIn("runs on tags only", result.stderr)

    def test_ec2_version_already_on_central_fails(self) -> None:
        repo = self.git_repo()
        FakeCentral.published = {"/org/open-fitness-framework/off-engine-parent/0.1.0/off-engine-parent-0.1.0.pom"}
        result = self.tag(repo, "v0.1.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("already on Maven Central", result.stderr)
        self.assertEqual(self.tag(repo, "v0.1.1").returncode, 0)

    def test_ec2_central_not_answering_fails(self) -> None:
        repo = self.git_repo()
        FakeCentral.status = 503
        result = self.tag(repo, "v0.1.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("could not check", result.stderr)

    def test_ac15_manual_run(self) -> None:
        repo = self.git_repo()
        default = self.mode(repo, GITHUB_EVENT_NAME="workflow_dispatch", INPUT_DRY_RUN="true", INPUT_VERSION="")
        self.assertEqual(default.stdout, "version=0.1.0\ndry-run=true\nchangelog=warn\n")
        explicit = self.mode(repo, GITHUB_EVENT_NAME="workflow_dispatch", INPUT_DRY_RUN="true", INPUT_VERSION="0.4.2")
        self.assertEqual(explicit.stdout, "version=0.4.2\ndry-run=true\nchangelog=strict\n")
        release = self.mode(repo, GITHUB_EVENT_NAME="workflow_dispatch", INPUT_DRY_RUN="false", INPUT_VERSION="0.1.0")
        self.assertEqual(release.returncode, 1)
        self.assertIn("dry run only", release.stderr)
        bad = self.mode(repo, GITHUB_EVENT_NAME="workflow_dispatch", INPUT_DRY_RUN="true", INPUT_VERSION="0.1")
        self.assertEqual(bad.returncode, 1)

    def test_ac16_pull_request_is_a_dry_run(self) -> None:
        repo = self.git_repo()
        result = self.mode(repo, GITHUB_EVENT_NAME="pull_request")
        self.assertEqual(result.stdout, "version=0.1.0\ndry-run=true\nchangelog=warn\n")


class FakePortal(http.server.BaseHTTPRequestHandler):
    states: list[dict] = []
    uploads: list[tuple[str, bytes, str]] = []
    auth: list[str] = []

    def do_POST(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        FakePortal.auth.append(self.headers.get("Authorization", ""))
        if self.path.startswith("/api/v1/publisher/upload"):
            FakePortal.uploads.append((self.path, body, self.headers.get("Content-Type", "")))
            self.reply(201, b"deployment-1")
        elif self.path.startswith("/api/v1/publisher/status?id=deployment-1"):
            state = FakePortal.states.pop(0) if len(FakePortal.states) > 1 else FakePortal.states[0]
            self.reply(200, json.dumps(state).encode())
        else:
            self.reply(404, b"unknown")

    def reply(self, code: int, body: bytes) -> None:
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args: object) -> None:
        pass


class UploadBundleTest(RepoTest):
    def portal(self, states: list[dict]) -> str:
        FakePortal.states = list(states)
        FakePortal.uploads = []
        FakePortal.auth = []
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakePortal)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return f"http://127.0.0.1:{server.server_address[1]}"

    def upload(self, url: str, **extra: str) -> subprocess.CompletedProcess[str]:
        repo = self.repo()
        bundle = repo.root / "central-bundle.zip"
        bundle.write_bytes(b"PK-bundle-bytes")
        env = {
            "CENTRAL_PORTAL_URL": url,
            "CENTRAL_POLL_SECONDS": "0",
            "CENTRAL_WAIT_SECONDS": "5",
            "MAVEN_CENTRAL_USERNAME": "user",
            "MAVEN_CENTRAL_TOKEN": "token",
            **extra,
        }
        return repo.script("upload-bundle", str(bundle), "off-engine 0.1.0", env=env)

    def test_uploads_automatic_and_waits_until_published(self) -> None:
        url = self.portal([{"deploymentState": "PENDING"}, {"deploymentState": "VALIDATING"}, {"deploymentState": "PUBLISHING"}, {"deploymentState": "PUBLISHED", "purls": ["pkg:maven/x@0.1.0"]}])
        result = self.upload(url)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("published: pkg:maven/x@0.1.0", result.stdout)
        path, body, content_type = FakePortal.uploads[0]
        self.assertIn("publishingType=AUTOMATIC", path)
        self.assertIn(b"PK-bundle-bytes", body)
        self.assertIn('name="bundle"', body.decode("latin-1"))
        self.assertTrue(content_type.startswith("multipart/form-data; boundary="))
        self.assertEqual(FakePortal.auth[0], "Bearer " + base64.b64encode(b"user:token").decode())

    def test_ec4_validation_failure_prints_the_portal_messages(self) -> None:
        url = self.portal([{"deploymentState": "VALIDATING"}, {"deploymentState": "FAILED", "errors": {"pkg:maven/x@0.1.0": ["Javadocs must be provided but not found in entries"]}}])
        result = self.upload(url)
        self.assertEqual(result.returncode, 1)
        self.assertIn("nothing is published", result.stderr)
        self.assertIn("Javadocs must be provided", result.stderr)

    def test_ec5_existing_version_is_reported(self) -> None:
        url = self.portal([{"deploymentState": "FAILED", "errors": {"pkg:maven/x@0.1.0": ["Component with package url: 'pkg:maven/x@0.1.0' already exists"]}}])
        result = self.upload(url)
        self.assertEqual(result.returncode, 1)
        self.assertIn("already exists", result.stderr)

    def test_missing_credentials(self) -> None:
        url = self.portal([{"deploymentState": "PUBLISHED"}])
        result = self.upload(url, MAVEN_CENTRAL_TOKEN="")
        self.assertEqual(result.returncode, 1)
        self.assertEqual(FakePortal.uploads, [])

    def test_still_validating_after_the_wait_fails(self) -> None:
        url = self.portal([{"deploymentState": "VALIDATING"}])
        result = self.upload(url, CENTRAL_WAIT_SECONDS="0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("still VALIDATING", result.stderr)


@unittest.skipIf(shutil.which("gpg") is None, "gpg not installed")
class SigningKeyTest(RepoTest):
    def make_key(self) -> tuple[Path, str]:
        home = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, home, True)
        home.chmod(0o700)
        env = {**os.environ, "GNUPGHOME": str(home)}
        subprocess.run(["gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase", "", "--quick-generate-key", "Test <t@invalid>", "ed25519", "cert", "1d"], env=env, check=True, capture_output=True)
        fpr = subprocess.run(["gpg", "--batch", "--with-colons", "--list-secret-keys"], env=env, capture_output=True, text=True).stdout
        fpr = next(line.split(":")[9] for line in fpr.splitlines() if line.startswith("fpr"))
        subprocess.run(["gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase", "", "--quick-add-key", fpr, "ed25519", "sign", "1d"], env=env, check=True, capture_output=True)
        return home, fpr

    def export(self, home: Path, args: list[str]) -> str:
        env = {**os.environ, "GNUPGHOME": str(home)}
        return subprocess.run(["gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase", "", "--armor", *args], env=env, capture_output=True, text=True, check=True).stdout

    def test_subkey_only_imports_without_warning(self) -> None:
        home, fpr = self.make_key()
        repo = self.repo()
        result = repo.script("import-signing-key", env={"GPG_PRIVATE_KEY": self.export(home, ["--export-secret-subkeys", fpr]), "RUNNER_TEMP": str(home.parent)})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("WARNING", result.stderr)
        self.assertIn("export GNUPGHOME=", result.stdout)
        shutil.rmtree(result.stdout.split("=", 1)[1].strip(), True)

    def test_ec6_primary_key_logs_a_warning_with_the_fingerprint(self) -> None:
        home, fpr = self.make_key()
        repo = self.repo()
        result = repo.script("import-signing-key", env={"GPG_PRIVATE_KEY": self.export(home, ["--export-secret-keys", fpr]), "RUNNER_TEMP": str(home.parent)})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"WARNING: GPG_PRIVATE_KEY contains the primary secret key {fpr}", result.stderr)
        shutil.rmtree(result.stdout.split("=", 1)[1].strip(), True)

    def test_empty_key_fails(self) -> None:
        repo = self.repo()
        self.assertEqual(repo.script("import-signing-key", env={"GPG_PRIVATE_KEY": ""}).returncode, 1)


PUBLISHED = {
    # artifactId: module folder (the parent: ".")
    "off-engine-parent": ".",
    "off-engine-spi": "off-engine-spi",
    "off-engine-core": "off-engine-core",
    "off-engine-checks": "off-engine-checks",
    "off-engine-server": "off-engine-server",
    "off-engine-cli": "off-engine-cli",
}


class CheckBundleTest(RepoTest):
    """AC-1 to AC-3: the bundle check against the real POMs of this repository."""

    VERSION = "0.1.0"
    GROUP = "org/open-fitness-framework"

    def jar(self, version: str = VERSION, license_text: str = "Apache License\nVersion 2.0") -> bytes:
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\nImplementation-Version: {version}\n")
            if license_text:
                jar.writestr("META-INF/LICENSE", license_text)
        return buffer.getvalue()

    def pom(self, artifact: str) -> bytes:
        import re

        text = REPO.joinpath(PUBLISHED[artifact], "pom.xml").read_text()
        return re.sub(r"\d+\.\d+\.\d+-SNAPSHOT", self.VERSION, text).encode()

    def sbom(self, artifact: str, components: list[tuple[str, str, str]]) -> bytes:
        return json.dumps({
            "bomFormat": "CycloneDX",
            "metadata": {"component": {"name": artifact, "version": self.VERSION}},
            "components": [{"group": g, "name": n, "version": v} for g, n, v in components],
        }).encode()

    def base(self, artifact: str) -> str:
        return f"{self.GROUP}/{artifact}/{self.VERSION}/{artifact}-{self.VERSION}"

    def files(self) -> dict[str, bytes]:
        files: dict[str, bytes] = {}
        for artifact in PUBLISHED:
            base = self.base(artifact)
            deps = [] if artifact == "off-engine-parent" else [("org.jspecify", "jspecify", "1.0.1")]
            files[f"{base}.pom"] = self.pom(artifact)
            files[f"{base}-cyclonedx.json"] = self.sbom(artifact, deps)
            files[f"{base}-cyclonedx.xml"] = b"<bom/>"
            if artifact != "off-engine-parent":
                for suffix in ("", "-sources", "-javadoc"):
                    files[f"{base}{suffix}.jar"] = self.jar()
        files[f"{self.base('off-engine-cli')}-all.jar"] = self.jar()
        return files

    def bundle(self, files: dict[str, bytes], sidecars: bool = True) -> Path:
        repo = self.repo()
        path = repo.root / "central-bundle.zip"
        with zipfile.ZipFile(path, "w") as bundle:
            for name, data in files.items():
                bundle.writestr(name, data)
                if sidecars:
                    bundle.writestr(name + ".asc", b"sig")
                    bundle.writestr(name + ".md5", hashlib.md5(data).hexdigest())
                    bundle.writestr(name + ".sha1", hashlib.sha1(data).hexdigest())
        for artifact, folder in PUBLISHED.items():
            (repo.root / folder / "target").mkdir(parents=True, exist_ok=True)
            listing = "   none\n" if artifact == "off-engine-parent" else "   org.jspecify:jspecify:jar:1.0.1:compile -- module org.jspecify\n"
            (repo.root / folder / "target" / "runtime-dependencies.txt").write_text("The following files have been resolved:\n" + listing)
        self.repo_root = repo.root
        return path

    def check(self, path: Path) -> subprocess.CompletedProcess[str]:
        return run([str(SCRIPTS / "check-bundle"), str(path), self.VERSION, "--runtime-deps", str(self.repo_root)], self.repo_root)

    def test_ac1_complete_bundle_passes(self) -> None:
        result = self.check(self.bundle(self.files()))
        self.assertEqual(result.returncode, 0, result.stderr)
        # parent: POM + 2 SBOMs; 5 modules: POM, 2 SBOMs, JAR, sources, javadoc; the runnable JAR
        self.assertIn("bundle OK: 34 files", result.stdout)

    def test_ac1_e2e_and_test_jars_are_not_published(self) -> None:
        files = self.files()
        files[f"{self.base('off-engine-e2e')}.jar"] = self.jar()
        files[f"{self.base('off-engine-core')}-tests.jar"] = self.jar()
        result = self.check(self.bundle(files))
        self.assertEqual(result.returncode, 1)
        self.assertIn("unexpected files", result.stderr)
        self.assertIn("off-engine-e2e-0.1.0.jar", result.stderr)
        self.assertIn("off-engine-core-0.1.0-tests.jar", result.stderr)

    def test_ac1_missing_runnable_jar_javadoc_and_sidecars(self) -> None:
        files = self.files()
        del files[f"{self.base('off-engine-core')}-javadoc.jar"]
        del files[f"{self.base('off-engine-cli')}-all.jar"]
        result = self.check(self.bundle(files, sidecars=False))
        self.assertEqual(result.returncode, 1)
        self.assertIn("missing: org/open-fitness-framework/off-engine-core/0.1.0/off-engine-core-0.1.0-javadoc.jar", result.stderr)
        self.assertIn("missing: org/open-fitness-framework/off-engine-cli/0.1.0/off-engine-cli-0.1.0-all.jar", result.stderr)
        self.assertIn("off-engine-core-0.1.0.jar: no .asc", result.stderr)
        self.assertIn("off-engine-core-0.1.0.jar: no .md5", result.stderr)
        self.assertIn("off-engine-core-0.1.0.jar: no .sha1", result.stderr)

    def test_ac1_bad_checksum(self) -> None:
        path = self.bundle(self.files())
        name = f"{self.base('off-engine-spi')}.jar"
        with zipfile.ZipFile(path) as bundle:
            entries = {n: bundle.read(n) for n in bundle.namelist()}
        entries[name + ".sha1"] = b"0" * 40
        with zipfile.ZipFile(path, "w") as bundle:
            for n, data in entries.items():
                bundle.writestr(n, data)
        result = self.check(path)
        self.assertEqual(result.returncode, 1)
        self.assertIn("off-engine-spi-0.1.0.jar.sha1: checksum does not match", result.stderr)

    def test_ac3_pom_metadata_and_snapshot(self) -> None:
        import re

        files = self.files()
        parent = f"{self.base('off-engine-parent')}.pom"
        text = files[parent].decode()
        text = re.sub(r"<scm>.*?</scm>", "", text, flags=re.S)
        text = re.sub(r"<licenses>.*?</licenses>", "", text, flags=re.S)
        text = text.replace("<off-core.version>0.1.0</off-core.version>", "<off-core.version>0.2.0-SNAPSHOT</off-core.version>")
        files[parent] = text.encode()
        result = self.check(self.bundle(files))
        self.assertEqual(result.returncode, 1)
        for message in (
            "off-engine-parent-0.1.0.pom: mentions a SNAPSHOT",
            "off-engine-parent-0.1.0.pom: no Apache-2.0 license",
            "off-engine-parent-0.1.0.pom: no <scm><connection>",
            "off-engine-core-0.1.0.pom: no <scm><url>",
        ):
            self.assertIn(message, result.stderr)

    def test_ac6_jar_without_license_or_with_wrong_version(self) -> None:
        files = self.files()
        files[f"{self.base('off-engine-core')}-sources.jar"] = self.jar(license_text="")
        files[f"{self.base('off-engine-server')}.jar"] = self.jar(version="0.0.9")
        result = self.check(self.bundle(files))
        self.assertEqual(result.returncode, 1)
        self.assertIn("off-engine-core-0.1.0-sources.jar: no META-INF/LICENSE", result.stderr)
        self.assertIn("off-engine-server-0.1.0.jar: Implementation-Version is '0.0.9', expected 0.1.0", result.stderr)

    def test_ac2_sbom_must_match_the_runtime_dependencies(self) -> None:
        files = self.files()
        files[f"{self.base('off-engine-checks')}-cyclonedx.json"] = self.sbom(
            "off-engine-checks", [("org.jspecify", "jspecify", "1.0.1"), ("org.junit.jupiter", "junit-jupiter", "6.1.3")]
        )
        result = self.check(self.bundle(files))
        self.assertEqual(result.returncode, 1)
        self.assertIn("not runtime ['org.junit.jupiter:junit-jupiter:6.1.3']", result.stderr)

    def test_ac2_missing_sbom(self) -> None:
        files = self.files()
        del files[f"{self.base('off-engine-cli')}-cyclonedx.xml"]
        result = self.check(self.bundle(files))
        self.assertEqual(result.returncode, 1)
        self.assertIn("missing: org/open-fitness-framework/off-engine-cli/0.1.0/off-engine-cli-0.1.0-cyclonedx.xml", result.stderr)


FAKE_OFE = """
public class Main {
  public static void main(String[] args) {
    String mode = System.getenv().getOrDefault("FAKE_VERSION", "0.1.0");
    if (mode.equals("fail")) { System.err.println("version failed"); System.exit(2); }
    System.out.println("ofe " + mode + " (OFF specification 0.3-draft)");
  }
}
"""


@unittest.skipUnless(shutil.which("javac") and shutil.which("java"), "needs a JDK")
class CheckJarsTest(RepoTest):
    """AC-6: manifests, LICENSE and `ofe version` of the runnable JAR, strict in dry runs too."""

    VERSION = "0.1.0"

    def setUp(self) -> None:
        self.fake = self.repo()
        src = self.fake.root / "fake"
        src.mkdir()
        (src / "Main.java").write_text(FAKE_OFE)
        subprocess.run(["javac", "-d", str(src), str(src / "Main.java")], check=True)
        self.jar = self.fake.root / "ofe.jar"
        with zipfile.ZipFile(self.jar, "w") as jar:
            jar.writestr(
                "META-INF/MANIFEST.MF",
                f"Manifest-Version: 1.0\nMain-Class: Main\nImplementation-Version: {self.VERSION}\n",
            )
            jar.writestr("META-INF/LICENSE", LICENSE_TEXT)
            jar.write(src / "Main.class", "Main.class")
        self.library = self.fake.root / "off-engine-spi-0.1.0.jar"
        with zipfile.ZipFile(self.library, "w") as jar:
            jar.writestr("META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\nImplementation-Version: {self.VERSION}\n")
            jar.writestr("META-INF/LICENSE", LICENSE_TEXT)

    def check(self, mode: str) -> subprocess.CompletedProcess[str]:
        return self.fake.script("check-jars", self.VERSION, str(self.library), str(self.jar), env={"FAKE_VERSION": mode})

    def test_release_version_passes(self) -> None:
        result = self.check("0.1.0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("ofe.jar: ofe 0.1.0 (OFF specification 0.3-draft)", result.stdout)
        self.assertIn("off-engine-spi-0.1.0.jar: LICENSE and Implementation-Version 0.1.0", result.stdout)

    def test_version_command_failure_fails(self) -> None:
        result = self.check("fail")
        self.assertEqual(result.returncode, 1)
        self.assertIn("'version' exited 2: version failed", result.stderr)

    def test_other_version_fails(self) -> None:
        result = self.check("0.1.0-SNAPSHOT")
        self.assertEqual(result.returncode, 1)
        self.assertIn("'ofe version' prints 'ofe 0.1.0-SNAPSHOT (OFF specification 0.3-draft)'", result.stderr)

    def test_wrong_manifest_version_fails(self) -> None:
        result = self.fake.script("check-jars", "0.2.0", str(self.library))
        self.assertEqual(result.returncode, 1)
        self.assertIn("Implementation-Version is '0.1.0', expected 0.2.0", result.stderr)


class PythonTarballTest(RepoTest):
    """AC-4: the reference check without its tests, reproducible."""

    def test_contents_and_reproducibility(self) -> None:
        repo = self.repo()
        out = repo.root / "dist"
        first = repo.script("python-tarball", "0.1.0", str(out))
        self.assertEqual(first.returncode, 0, first.stderr)
        archive = out / "python-attribute-completeness-0.1.0.tar.gz"
        self.assertEqual(first.stdout.strip(), str(archive))
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        import tarfile

        with tarfile.open(archive) as tar:
            members = {m.name: m for m in tar.getmembers()}
        prefix = "python-attribute-completeness-0.1.0/"
        self.assertEqual(
            sorted(members),
            [prefix + n for n in ("LICENSE", "check.json", "check.py", "definitions/d.json", "pyproject.toml")],
        )
        self.assertEqual(members[prefix + "check.py"].mode, 0o755)
        self.assertEqual(members[prefix + "check.json"].mode, 0o644)
        self.assertEqual(members[prefix + "LICENSE"].mtime, 1795824000)  # 2026-11-28T00:00:00Z
        archive.unlink()
        second = repo.script("python-tarball", "0.1.0", str(out))
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), digest)

    def test_rejects_a_snapshot_version(self) -> None:
        repo = self.repo()
        self.assertEqual(repo.script("python-tarball", "0.1.0-SNAPSHOT", str(repo.root / "dist")).returncode, 1)


class ReleaseNotesTest(RepoTest):
    """AC-4, EC-3: changelog section, image digests, the arm64 note, unfixed critical findings."""

    INDEX = "sha256:" + "a" * 64
    AMD64 = "sha256:" + "b" * 64
    ARM64 = "sha256:" + "c" * 64

    def notes(self, repo: FakeRepo, *extra: str, version: str = "0.1.0") -> subprocess.CompletedProcess[str]:
        return repo.script(
            "release-notes", version, "--image", "ghcr.io/open-fitness-framework/off-engine",
            "--index-digest", self.INDEX,
            "--platform-digest", f"linux/amd64={self.AMD64}", "--platform-digest", f"linux/arm64={self.ARM64}",
            *extra,
        )

    def test_notes(self) -> None:
        repo = self.repo()
        scan = repo.root / "scan.json"
        scan.write_text(json.dumps({"Results": [{"Target": "ubuntu 24.04", "Vulnerabilities": [
            {"VulnerabilityID": "CVE-1", "PkgName": "libx", "InstalledVersion": "1.0", "Severity": "CRITICAL"},
            {"VulnerabilityID": "CVE-2", "PkgName": "liby", "InstalledVersion": "2.0", "Severity": "CRITICAL", "FixedVersion": "2.1"},
            {"VulnerabilityID": "CVE-3", "PkgName": "libz", "InstalledVersion": "3.0", "Severity": "HIGH"},
        ]}]}))
        result = self.notes(repo, "--scan", str(scan))
        self.assertEqual(result.returncode, 0, result.stderr)
        text = result.stdout
        self.assertTrue(text.startswith("### Added\n- Everything."))
        self.assertIn("`ghcr.io/open-fitness-framework/off-engine:0.1.0` and `ghcr.io/open-fitness-framework/off-engine:0.1`", text)
        self.assertIn(f"| multi-platform index | `{self.INDEX}` |", text)
        self.assertIn(f"| linux/amd64 | `{self.AMD64}` | yes", text)
        self.assertIn(f"| linux/arm64 | `{self.ARM64}` | no |", text)
        self.assertIn("**not runtime-tested**", text)
        self.assertIn("- CVE-1 in libx 1.0 (ubuntu 24.04)", text)
        self.assertNotIn("CVE-2", text)
        self.assertNotIn("CVE-3", text)

    def test_clean_scan_and_missing_section(self) -> None:
        repo = self.repo()
        scan = repo.root / "scan.json"
        scan.write_text(json.dumps({"Results": []}))
        self.assertIn("No critical vulnerability", self.notes(repo, "--scan", str(scan)).stdout)
        self.assertEqual(self.notes(repo, version="0.9.0").returncode, 1)
        fallback = self.notes(repo, "--fallback-unreleased", version="0.9.0")
        self.assertEqual(fallback.returncode, 0, fallback.stderr)
        self.assertIn("No changes listed", fallback.stdout)

    def test_bad_digest_fails(self) -> None:
        repo = self.repo()
        result = repo.script("release-notes", "0.1.0", "--image", "x", "--index-digest", "sha256:12",
                             "--platform-digest", f"linux/amd64={self.AMD64}", "--platform-digest", f"linux/arm64={self.ARM64}")
        self.assertEqual(result.returncode, 1)


class CheckReportVersionTest(RepoTest):
    """AC-6: the OFE's entry in the report's tools."""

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

    def test_other_version_fails(self) -> None:
        repo = self.repo()
        self.report(repo, "0.1.0-SNAPSHOT")
        result = repo.script("check-report-version", "0.1.0")
        self.assertEqual(result.returncode, 1)
        self.assertIn("['0.1.0-SNAPSHOT']", result.stderr)


if __name__ == "__main__":
    unittest.main()

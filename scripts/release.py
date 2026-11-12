#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (C) 2025 The HMCL Authors
# SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
"""AyakaLeafLauncher release helper (maintainer tool).

Examples:
    python scripts/release.py --bump                 # bump patch: 0.0.1 -> 0.0.2
    python scripts/release.py --bump 1.2.3           # set versionRoot to 1.2.3
    python scripts/release.py --upload               # build + create a GitHub release
    python scripts/release.py --upload --prerelease  # mark the release as pre-release

The recommended release flow is:
    1. `--bump X.Y.Z`, commit the change;
    2. push tag `vX.Y.Z` to trigger `.github/workflows/release.yml`,
       which builds on all supported platforms and publishes the release.

`--upload` is the manual fallback for cutting a release from the local
machine when the CI pipeline is unavailable. It builds with
RELEASE_VERSION=<versionRoot> so the artifacts carry the exact version,
verifies the SHA-256 sidecars, and creates the release with `gh release
create`. Without the gh CLI (or on any gh failure) it prints a complete
manual upload checklist instead.

The local OS/architecture is auto-detected to pick the Gradle wrapper
(gradlew.bat on Windows, ./gradlew elsewhere). The launcher artifacts
themselves are platform independent, so a single local build produces all
distributions (jar/exe/sh/deb).
"""

import argparse
import hashlib
import os
import platform
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PROJECT_PROPERTIES = ROOT / "config" / "project.properties"
ARTIFACT_DIR = ROOT / "HMCL" / "build" / "libs"
FALLBACK_REPO_URL = "https://github.com/BluesilveEmperor/Ayaka-Leaf-HMCL"
VERSION_RE = re.compile(r"^\d+\.\d+\.\d+$")
ARTIFACT_EXTENSIONS = (".jar", ".exe", ".sh", ".deb")


def detect_platform() -> str:
    """Return a '<os>-<arch>' identifier for the local machine, e.g. 'windows-x86_64'."""
    system = platform.system().lower()
    machine = platform.machine().lower()
    arch = {
        "amd64": "x86_64",
        "x86_64": "x86_64",
        "arm64": "arm64",
        "aarch64": "arm64",
    }.get(machine, machine)
    if system == "darwin":
        system = "macos"
    return f"{system}-{arch}"


def read_version_root() -> str:
    """Read versionRoot from config/project.properties."""
    match = re.search(r"^versionRoot=(.*)$", PROJECT_PROPERTIES.read_text(encoding="utf-8"), re.MULTILINE)
    if match is None:
        sys.exit(f"error: versionRoot not found in {PROJECT_PROPERTIES}")
    return match.group(1).strip()


def write_version_root(version: str) -> None:
    """Rewrite versionRoot in config/project.properties, preserving other lines."""
    lines = PROJECT_PROPERTIES.read_text(encoding="utf-8").splitlines(keepends=True)
    replaced = False
    for i, line in enumerate(lines):
        if line.startswith("versionRoot="):
            lines[i] = f"versionRoot={version}\n"
            replaced = True
            break
    if not replaced:
        lines.append(f"versionRoot={version}\n")
    PROJECT_PROPERTIES.write_text("".join(lines), encoding="utf-8", newline="\n")


def bump_patch(version: str) -> str:
    """Increment the patch segment of an X.Y.Z version string."""
    parts = version.split(".")
    if len(parts) != 3 or not parts[2].isdigit():
        sys.exit(
            f"error: cannot auto-bump non-standard version '{version}'; "
            "pass an explicit version: --bump X.Y.Z"
        )
    return f"{parts[0]}.{parts[1]}.{int(parts[2]) + 1}"


def git_origin_url() -> str:
    """Return the origin remote URL, or the known repository URL as a fallback."""
    try:
        url = subprocess.run(
            ["git", "config", "--get", "remote.origin.url"],
            cwd=ROOT, capture_output=True, text=True, check=True,
        ).stdout.strip()
        url = url.removesuffix(".git")
        if url.startswith("git@github.com:"):
            url = "https://github.com/" + url[len("git@github.com:"):]
        return url
    except (OSError, subprocess.CalledProcessError):
        return FALLBACK_REPO_URL


def sha256_of(path: Path) -> str:
    """Compute the SHA-256 hex digest of a file."""
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run_build(version: str, prerelease: bool) -> None:
    """Build the launcher locally with the exact release version."""
    gradlew = "gradlew.bat" if os.name == "nt" else "./gradlew"
    env = dict(os.environ)
    env["RELEASE_VERSION"] = version
    env["VERSION_TYPE"] = "dev" if prerelease else "stable"
    print(f"==> Building AyakaLeafLauncher {version} on {detect_platform()} ({gradlew} build)")
    subprocess.run([gradlew, "build", "--no-daemon"], cwd=ROOT, env=env, check=True)


def collect_artifacts(version: str) -> list[Path]:
    """Collect launcher artifacts and their SHA-256 sidecars, verifying each checksum."""
    files: list[Path] = []
    for ext in ARTIFACT_EXTENSIONS:
        artifact = ARTIFACT_DIR / f"AyakaLeafLauncher-{version}{ext}"
        sidecar = ARTIFACT_DIR / f"AyakaLeafLauncher-{version}{ext}.sha256"
        if not artifact.is_file():
            sys.exit(f"error: missing build artifact: {artifact}")
        if not sidecar.is_file():
            sys.exit(f"error: missing SHA-256 sidecar: {sidecar} (D17 updater contract violated)")
        expected = sidecar.read_text(encoding="utf-8").strip()
        actual = sha256_of(artifact)
        if expected != actual:
            sys.exit(f"error: SHA-256 mismatch for {artifact.name}: expected {expected}, got {actual}")
        print(f"    OK {artifact.name}  sha256={actual}")
        files.append(artifact)
        files.append(sidecar)
    return files


def tag_exists(tag: str) -> bool:
    """Check whether a git tag already exists locally."""
    try:
        return subprocess.run(
            ["git", "rev-parse", "-q", "--verify", tag],
            cwd=ROOT, capture_output=True,
        ).returncode == 0
    except OSError:
        return False


def create_release_with_gh(version: str, files: list[Path], prerelease: bool) -> bool:
    """Create the GitHub release with the gh CLI. Return True on success."""
    gh = shutil.which("gh")
    if gh is None:
        return False
    tag = f"v{version}"
    cmd = [
        gh, "release", "create", tag,
        *[str(f) for f in files],
        "--title", f"AyakaLeafLauncher {version}",
        "--generate-notes",
    ]
    if prerelease:
        cmd.append("--prerelease")
    if not tag_exists(tag):
        cmd += ["--target", "HEAD"]
    print(f"==> Creating GitHub release {tag} ({'pre-release' if prerelease else 'stable'})")
    try:
        subprocess.run(cmd, cwd=ROOT, check=True)
        return True
    except (OSError, subprocess.CalledProcessError) as e:
        print(f"warning: gh release create failed ({e}); falling back to the manual checklist", file=sys.stderr)
        return False


def print_manual_checklist(version: str, files: list[Path], prerelease: bool) -> None:
    """Print a complete manual upload checklist when gh is unavailable."""
    repo = git_origin_url()
    tag = f"v{version}"
    print(
        f"""
==> MANUAL RELEASE CHECKLIST

1. Create tag {tag} on the release commit and push it:
       git tag {tag}
       git push origin {tag}
   (Pushing the tag also triggers .github/workflows/release.yml, which can
   publish the release for you; the steps below are the manual fallback.)

2. Open {repo}/releases/new?tag={tag}
   Title: AyakaLeafLauncher {version}
   Mark as pre-release: {'YES (beta channel)' if prerelease else 'no'}

3. Attach EXACTLY these files (launcher artifacts and their .sha256 sidecars
   only — never attach runtime archives):
"""
    )
    for f in files:
        marker = "  checksum  " if f.name.endswith(".sha256") else "  artifact  "
        digest = ""
        if not f.name.endswith(".sha256"):
            digest = f"  (sha256={sha256_of(f)})"
        print(f"       {marker}{f.resolve()}{digest}")
    print(
        f"""
4. Verify each <artifact>.sha256 sidecar is attached next to its artifact;
   the in-app updater refuses to install updates without them.

5. Publish the release. The stable channel serves /releases/latest, and the
   {'beta' if prerelease else 'development'} channel picks the first pre-release,
   so {'marking pre-release makes this version visible to beta users only' if prerelease else 'leave it unmarked for stable users'}.
"""
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="AyakaLeafLauncher release helper (maintainer tool)")
    parser.add_argument(
        "--bump",
        nargs="?",
        const="PATCH",
        default=None,
        metavar="X.Y.Z",
        help="sync versionRoot in config/project.properties; without a value the patch segment is bumped",
    )
    parser.add_argument(
        "--upload",
        action="store_true",
        help="build locally, verify SHA-256 sidecars, and create the GitHub release",
    )
    parser.add_argument(
        "--prerelease",
        action="store_true",
        help="mark the created release as pre-release (beta update channel)",
    )
    args = parser.parse_args()

    if args.bump is None and not args.upload:
        parser.print_help()
        return 0

    version = read_version_root()

    if args.bump is not None:
        if args.bump == "PATCH":
            version = bump_patch(version)
        elif VERSION_RE.match(args.bump):
            version = args.bump
        else:
            sys.exit(f"error: invalid version '{args.bump}'; expected X.Y.Z")
        write_version_root(version)
        print(
            f"==> versionRoot is now {version}\n"
            f"    Next steps:\n"
            f"        git add config/project.properties && git commit -m \"release: v{version}\"\n"
            f"        git tag v{version}\n"
            f"        git push origin main v{version}   # the tag triggers release.yml\n"
        )

    if args.upload:
        run_build(version, args.prerelease)
        print("==> Verifying SHA-256 sidecars")
        files = collect_artifacts(version)
        if not create_release_with_gh(version, files, args.prerelease):
            print_manual_checklist(version, files, args.prerelease)
        else:
            print(f"==> Release {version} published")

    return 0


if __name__ == "__main__":
    sys.exit(main())

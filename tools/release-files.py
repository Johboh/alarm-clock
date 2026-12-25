#!/usr/bin/env python3
"""What a release or a beta on GitHub needs, from CHANGELOG.md.

  tools/release-files.py notes <version>               prints what is new in a version
  tools/release-files.py unreleased                    prints what is new since the last one; fails if that is nothing
  tools/release-files.py latest <apk> <address>        prints latest.json, from which the app learns of the
                                                       release: <address> is where the APK can be downloaded

Run `latest` after `gradlew assembleRelease`: the version comes from that build.
"""
import hashlib
import json
import pathlib
import re
import subprocess
import sys

REPO = pathlib.Path(__file__).resolve().parent.parent
BUILT = REPO / "app/build/outputs/apk/release/output-metadata.json"
UNRELEASED = "Unreleased"

# Up to this version the numbers were smaller, and left no room for betas. Its lines keep their old numbers, or an app
# from then would show them all as new.
LAST_OLD_VERSION = (0, 4, 0)


def version_code(name):
    """As app/build.gradle.kts numbers the versions."""
    major, minor, patch = map(int, name.split("."))
    if (major, minor, patch) <= LAST_OLD_VERSION:
        return major * 10_000 + minor * 100 + patch
    return major * 10_000_000 + minor * 100_000 + patch * 1_000


def git(*args):
    return subprocess.run(["git", *args], cwd=REPO, check=True, capture_output=True, text=True).stdout.strip()


def changelog():
    return (REPO / "CHANGELOG.md").read_text(encoding="utf-8")


def sections():
    """{version: text}, newest first."""
    parts = re.split(r"^## (.+)$", changelog(), flags=re.M)
    return {heading.strip(): body.strip() for heading, body in zip(parts[1::2], parts[2::2])}


def notes(version):
    found = sections()
    if found.get(UNRELEASED):
        sys.exit(f"CHANGELOG.md still has changes under {UNRELEASED}: move them to {version}")
    if not found.get(version):
        sys.exit(f"CHANGELOG.md says nothing about {version}")
    return found[version]


def unreleased():
    return sections().get(UNRELEASED) or sys.exit(f"CHANGELOG.md has nothing under {UNRELEASED}")


def items():
    """Every change as (version, text, the numbers of its lines), newest first."""
    found, version = [], None
    for number, line in enumerate(changelog().splitlines(), start=1):
        if line.startswith("## "):
            version = line[3:].strip()
        elif version and line.startswith("- "):
            found.append((version, [line[2:]], [number]))
        elif found and line.strip() and found[-1][0] == version:
            found[-1][1].append(line)
            found[-1][2].append(number)
    return [(version, " ".join(" ".join(text).split()), lines) for version, text, lines in found]


def beta_codes(built_code):
    """For each line of the changelog the version code of the build that brought it, if that isn't released yet."""
    base = built_code // 1000 * 1000
    tag = git("describe", "--tags", "--abbrev=0", "--match", "v[0-9]*.[0-9]*.[0-9]*")
    commits, codes = {}, {}
    for number, line in enumerate(git("blame", "-l", "-s", "--root", "CHANGELOG.md").splitlines(), start=1):
        commit = line.split()[0]
        if commit not in commits:
            # Not committed yet: it comes with this very build.
            commits[commit] = built_code if set(commit) == {"0"} else base + int(git("rev-list", "--count", f"{tag}..{commit}"))
        codes[number] = min(commits[commit], built_code)
    return codes


def latest(apk, address):
    meta = json.loads(BUILT.read_text())
    built, data = meta["elements"][0], pathlib.Path(apk).read_bytes()
    all_items = items()
    codes = beta_codes(built["versionCode"]) if any(version == UNRELEASED for version, _, _ in all_items) else {}
    changes = [
        {"version_code": max(codes[line] for line in lines) if version == UNRELEASED else version_code(version), "note": text}
        for version, text, lines in all_items
    ]
    return json.dumps(
        {
            "package": meta["applicationId"],
            "version_code": built["versionCode"],
            "version_name": built["versionName"],
            "size": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "url": address,
            "changes": changes,
        },
        ensure_ascii=False,
        indent=1,
    )


if __name__ == "__main__":
    match sys.argv[1:]:
        case ["notes", version]:
            print(notes(version))
        case ["unreleased"]:
            print(unreleased())
        case ["latest", apk, address]:
            print(latest(apk, address))
        case _:
            sys.exit(__doc__)

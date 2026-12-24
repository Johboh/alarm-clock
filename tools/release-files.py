#!/usr/bin/env python3
"""What a release on GitHub needs, from CHANGELOG.md.

  tools/release-files.py notes <version>               prints what is new in a version
  tools/release-files.py latest <apk> <address>        prints latest.json, from which the app learns of the
                                                       release: <address> is where the APK can be downloaded

Run `latest` after `gradlew assembleRelease`: the version comes from that build.
"""
import hashlib
import json
import pathlib
import re
import sys

REPO = pathlib.Path(__file__).resolve().parent.parent
BUILT = REPO / "app/build/outputs/apk/release/output-metadata.json"


def version_code(name):
    """As app/build.gradle.kts numbers the versions."""
    major, minor, patch = map(int, name.split("."))
    return major * 10_000 + minor * 100 + patch


def sections():
    """{version: text}, newest first."""
    parts = re.split(r"^## (.+)$", (REPO / "CHANGELOG.md").read_text(encoding="utf-8"), flags=re.M)
    return {heading.strip(): body.strip() for heading, body in zip(parts[1::2], parts[2::2])}


def notes(version):
    found = sections()
    if found.get("Unreleased"):
        sys.exit(f"CHANGELOG.md still has changes under Unreleased: move them to {version}")
    if not found.get(version):
        sys.exit(f"CHANGELOG.md says nothing about {version}")
    return found[version]


def latest(apk, address):
    meta = json.loads(BUILT.read_text())
    built, data = meta["elements"][0], pathlib.Path(apk).read_bytes()
    changes = [
        {"version_code": version_code(version), "note": " ".join(line.split())}
        for version, text in sections().items()
        if version != "Unreleased"
        for line in re.split(r"^- ", text, flags=re.M)[1:]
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
        case ["latest", apk, address]:
            print(latest(apk, address))
        case _:
            sys.exit(__doc__)

#!/usr/bin/env python3
"""Puts a signed app bundle on Google Play, with the Google Play Developer API.

  tools/play-publish.py internal|production <bundle.aab> <version code> <version name> <notes file>

The key of the Google service account (JSON) comes from PLAY_SERVICE_ACCOUNT. The notes are lines from CHANGELOG.md.
"""
import base64
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

PACKAGE = "dev.johboh.alarmclock"
API = "https://androidpublisher.googleapis.com"
APP = f"/androidpublisher/v3/applications/{PACKAGE}/edits"
NOTES_MAX = 500  # characters, says Google Play


class Refused(Exception):
    """What Google says is wrong."""


def request(method, url, token=None, body=None, content_type="application/json"):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    if body is not None:
        headers["Content-Type"] = content_type
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=body, method=method, headers=headers), timeout=300) as answer:
            text = answer.read()
            return json.loads(text) if text else {}
    except urllib.error.HTTPError as error:
        raise Refused(f"HTTP {error.code}: {error.read().decode(errors='replace')}") from None


def access_token(account):
    """Signs in as the service account: https://developers.google.com/identity/protocols/oauth2/service-account"""
    def part(data):
        return base64.urlsafe_b64encode(data).rstrip(b"=")

    now = int(time.time())
    claims = {
        "iss": account["client_email"],
        "scope": "https://www.googleapis.com/auth/androidpublisher",
        "aud": account["token_uri"],
        "iat": now,
        "exp": now + 1800,
    }
    text = part(b'{"alg":"RS256","typ":"JWT"}') + b"." + part(json.dumps(claims).encode())
    with tempfile.NamedTemporaryFile() as key:  # only this user can read it
        key.write(account["private_key"].encode())
        key.flush()
        signature = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key.name], input=text, capture_output=True, check=True).stdout
    form = {"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": (text + b"." + part(signature)).decode()}
    return request("POST", account["token_uri"], body=urllib.parse.urlencode(form).encode(), content_type="application/x-www-form-urlencoded")["access_token"]


def shortened(notes):
    """As many whole lines as Google Play takes."""
    kept = ""
    for line in filter(str.strip, notes.splitlines()):
        line = "• " + line.removeprefix("- ").strip()
        if len(kept) + len(line) + 1 > NOTES_MAX:
            break
        kept += ("\n" if kept else "") + line
    return kept or "Improvements and fixes"


def publish(track, bundle, code, name, notes, token, status="completed"):
    edit = request("POST", API + APP, token, b"{}")["id"]
    there = {item["versionCode"] for item in request("GET", f"{API}{APP}/{edit}/bundles", token).get("bundles", [])}
    if code in there:
        print(f"Google Play has {name} already")
    else:
        got = request("POST", f"{API}/upload{APP}/{edit}/bundles?uploadType=media", token, bundle, "application/octet-stream")["versionCode"]
        if got != code:
            raise Refused(f"The bundle has version code {got}, and not {code}")
    release = {"name": name, "versionCodes": [str(code)], "status": status, "releaseNotes": [{"language": "en-US", "text": shortened(notes)}]}
    request("PUT", f"{API}{APP}/{edit}/tracks/{track}", token, json.dumps({"track": track, "releases": [release]}).encode())
    # A new edit normally cancels the review of the one before. A beta must not do that to a release.
    behavior = "ERROR_IF_IN_REVIEW" if track == "internal" else "CANCEL_IN_REVIEW_AND_SUBMIT"
    request("POST", f"{API}{APP}/{edit}:commit?changesInReviewBehavior={behavior}", token, b"")


def main(track, bundle, code, name, notes):
    if track not in ("internal", "production"):
        sys.exit(__doc__)
    token = access_token(json.loads(os.environ["PLAY_SERVICE_ACCOUNT"]))
    arguments = track, pathlib.Path(bundle).read_bytes(), int(code), name, pathlib.Path(notes).read_text(encoding="utf-8"), token
    try:
        try:
            publish(*arguments)
            print(f"{name} is sent to Google Play ({track})")
        except Refused as error:
            if "draft app" not in str(error):
                raise
            # Until Google has approved the app for the first time, only a person can roll out a version.
            publish(*arguments, status="draft")
            print(f"::warning::{name} is a draft on Google Play ({track}): roll it out in Play Console")
    except Refused as error:
        if track == "internal" and "CHANGES_ALREADY_IN_REVIEW" in str(error):
            print(f"::warning::{name} is not on Google Play, because Google is reviewing another version")
        else:
            sys.exit(f"::error::Google Play did not take {name}. {error}")


if __name__ == "__main__":
    if len(sys.argv) != 6:
        sys.exit(__doc__)
    main(*sys.argv[1:])

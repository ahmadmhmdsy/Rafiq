"""Checks a release tag and writes the GitHub release notes. Used by .github/workflows/release.yml.

    python scripts/release.py check v0.9.0
    python scripts/release.py notes v0.9.0 --apk rafiqsham-0.9.0.apk --cert <sha256> --temporary-key
"""

import argparse
import hashlib
import re
import sys
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO = "https://github.com/ahmadmhmdsy/Rafiq"


class ReleaseError(Exception):
    pass


def project_version(root: Path = ROOT) -> str:
    text = (root / "server/pyproject.toml").read_text(encoding="utf-8")
    return tomllib.loads(text)["project"]["version"]


def changelog_section(text: str, version: str) -> str:
    """The changes of one version. Its heading needs a date: `## 0.9.0 (2026-12-23)`."""
    heading = re.search(rf"^## {re.escape(version)} \((.*)\)[ \t]*$", text, re.MULTILINE)
    if heading is None:
        raise ReleaseError(f"CHANGELOG.md has no section for {version}.")
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", heading.group(1)):
        raise ReleaseError(f"Give {version} a release date in CHANGELOG.md, like (2026-12-23).")
    body = re.split(r"^## ", text[heading.end() :], maxsplit=1, flags=re.MULTILINE)[0].strip()
    if not body:
        raise ReleaseError(f"The CHANGELOG.md section for {version} is empty.")
    return body


def check(tag: str, root: Path = ROOT) -> str:
    version = project_version(root)
    if tag != f"v{version}":
        raise ReleaseError(f"Tag {tag} doesn't match version {version}. Expected v{version}.")
    changelog_section((root / "CHANGELOG.md").read_text(encoding="utf-8"), version)
    return version


def notes(tag: str, apk: Path, cert: str, temporary_key: bool, root: Path = ROOT) -> str:
    version = check(tag, root)
    if temporary_key and not version.startswith("0."):
        raise ReleaseError("Version 1.0 and later must be signed with the permanent key.")
    changes = changelog_section((root / "CHANGELOG.md").read_text(encoding="utf-8"), version)
    sha = hashlib.sha256(apk.read_bytes()).hexdigest()
    parts = ["Run AI coding agents on your own Windows PC and approve their actions from Android."]
    if version.startswith("0."):
        parts.append(
            "> **Preview.** Tested on Android emulators, not yet fully tested on a real phone. "
            "Expect rough edges."
        )
    if temporary_key:
        parts.append(
            "> **Signed with a temporary key.** This app can't be updated in place. Before you "
            "install a later version, uninstall it, then pair the phone again. "
            "Your tasks stay on the PC."
        )
    parts.append(
        "## Install\n\n"
        f"1. Set up the server on your PC with the [setup guide]({REPO}/blob/{tag}/docs/SETUP.md).\n"
        f"2. Download `{apk.name}` below and open it on your phone (Android 10 or later).\n"
        "3. Run `uv run rafiqsham pair` on the PC and scan the code.\n\n"
        f"Read [what RafiqSham can do on your PC]({REPO}/blob/{tag}/SECURITY.md) first."
    )
    parts.append(changes.replace("### ", "## "))
    parts.append(
        "## Check the download\n\n"
        f"- SHA-256 of `{apk.name}`: `{sha}`\n"
        f"- SHA-256 of the signing certificate: `{cert}`\n\n"
        f"On Windows: `Get-FileHash {apk.name}`"
    )
    return "\n\n".join(parts) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("check").add_argument("tag")
    write = commands.add_parser("notes")
    write.add_argument("tag")
    write.add_argument("--apk", type=Path, required=True)
    write.add_argument("--cert", required=True)
    write.add_argument("--temporary-key", action="store_true")
    args = parser.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")
    try:
        if args.command == "check":
            print(check(args.tag))
        else:
            print(notes(args.tag, args.apk, args.cert, args.temporary_key), end="")
    except ReleaseError as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

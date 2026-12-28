#!/usr/bin/env python3
"""Makes the GitHub release photonlib-VERSION with these files, for the workflow vendordep.yml.

    python3 vendordep/release.py VERSION FILE...

A published version never changes. If the release already has exactly these files, from the same commit, there is nothing
to do and the workflow goes on. If anything differs, this stops. Before all that, it checks that GitHub Pages is on.
"""
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path


def gh(*arguments, missing_ok=False):
    """What GitHub's own program says. None if there is no such thing and that is all right."""
    ran = subprocess.run(["gh", *arguments], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if ran.returncode == 0:
        return ran.stdout
    if missing_ok and ("HTTP 404" in ran.stderr or "HTTP 422" in ran.stderr or "release not found" in ran.stderr):
        return None
    sys.exit(f"gh {' '.join(arguments[:3])}: {ran.stderr.strip()}")


def main():
    version, *files = sys.argv[1:]
    files = {Path(f).name: Path(f) for f in files}
    if not files or not all(f.is_file() for f in files.values()):
        sys.exit("Files are missing.")
    repo, commit = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_SHA"]
    tag = f"photonlib-{version}"

    pages = gh("api", f"repos/{repo}/pages", missing_ok=True)
    if pages is None or json.loads(pages).get("build_type") != "workflow":
        sys.exit("GitHub Pages is off. Settings > Pages > Source: GitHub Actions. Then choose Re-run failed jobs. Nothing was published.")

    tagged = gh("api", f"repos/{repo}/commits/tags%2F{tag}", "--jq", ".sha", missing_ok=True)
    if tagged is not None and tagged.strip() != commit:
        sys.exit(f"{tag} already exists, from commit {tagged.strip()}. Choose a new version.")

    release = gh("release", "view", tag, "--json", "isDraft,assets", missing_ok=True)
    if release is not None:
        release = json.loads(release)
        if release["isDraft"]:  # an upload that did not finish: nobody could see it
            gh("release", "delete", tag, "--yes")
        else:
            there = {a["name"]: a["digest"] for a in release["assets"]}
            ours = {name: "sha256:" + hashlib.sha256(f.read_bytes()).hexdigest() for name, f in files.items()}
            if there != ours:
                sys.exit(f"{tag} is published with other files. A new build never has the same ones: go back to the run that "
                         "published it and choose Re-run failed jobs, or choose a new version.")
            print(f"{tag} is already published with these files.")
            return
    notes = (f"PhotonLib from commit {commit} of this fork. How to use it: "
             f"https://github.com/{repo}/blob/{commit}/vendordep/README.md")
    gh("release", "create", tag, "--draft", "--target", commit, "--title", tag, "--notes", notes, *map(str, files.values()))
    gh("release", "edit", tag, "--draft=false")
    print(f"{tag} is published.")


if __name__ == "__main__":
    main()

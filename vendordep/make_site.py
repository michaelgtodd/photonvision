#!/usr/bin/env python3
"""Turns PhotonLib's build output into a vendordep that a web page can serve.

    python3 vendordep/make_site.py VERSION BUILD_OUTPUT SITE [--wpilib FOLDER]

VERSION       like v2027.0.0-ck.1
BUILD_OUTPUT  what "publish -PcopyOfflineArtifacts" left in build/outputs, of all platforms together
SITE          a new folder: maven/ with the libraries, and PhotonLibCK.json, the only file that a robot project needs
--wpilib      where CameraServer.json and AprilTag.json are. Without it, they come from WPILib's repository

It stops if a platform is missing.
"""
import argparse
import json
import os
import re
import shutil
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
NAME = "PhotonLibCK"
UUID = "57da0b14-49b7-4731-b497-f394875689f3"  # not PhotonVision's, so that no update replaces this library with theirs
OWNER, REPOSITORY = os.environ.get("GITHUB_REPOSITORY", "michaelgtodd/photonvision").split("/")
SITE_URL = f"https://{OWNER}.github.io/{REPOSITORY}"
KINDS = ("javaDependencies", "jniDependencies", "cppDependencies")


def wpilib_file(name, folder):
    if folder:
        return json.loads((folder / f"{name}.json").read_text())
    version = re.search(r'wpilibVersion = "(.*)"', (ROOT / "build.gradle").read_text())[1]
    with urllib.request.urlopen(f"https://raw.githubusercontent.com/wpilibsuite/allwpilib/v{version}/{name.lower()}/{name}.json") as answer:
        return json.load(answer)


def vendordep(version, wpilib):
    wpilib_version = re.search(r'wpilibCompatibilityVersion = "(.*)"', (ROOT / "build.gradle").read_text())[1]
    text = (ROOT / "photon-lib/src/generate/photonlib.json.in").read_text()
    dep = json.loads(text.replace("${photon_version}", version).replace("${wpilib_version}", wpilib_version))
    theirs = dep["uuid"]
    dep.update(fileName=f"{NAME}.json", name=NAME, uuid=UUID, mavenUrls=[f"{SITE_URL}/maven"], jsonUrl=f"{SITE_URL}/{NAME}.json")
    # Both together would be two versions of the same classes.
    dep["conflictsWith"] = [{"uuid": theirs, "errorMessage": f"{NAME} replaces PhotonVision's photonlib. Keep only one of the two files in vendordeps.",
                             "offlineFileName": "photonlib.json"}]
    # PhotonVision's file asks for two more files from WPILib. What they name is put in here, so that this one is enough.
    for name in ("CameraServer", "AprilTag"):
        needed = wpilib_file(name, wpilib)
        dep["requires"] = [r for r in dep["requires"] if r["uuid"] != needed["uuid"]]
        for kind in KINDS:
            have = {(d["groupId"], d["artifactId"]) for d in dep[kind]}
            dep[kind] += [d for d in needed.get(kind, []) if (d["groupId"], d["artifactId"]) not in have]
    if not dep["requires"]:
        del dep["requires"]
    return dep


def libraries(dep, version):
    """The files that Gradle can ask for."""
    for kind in KINDS:
        for d in dep[kind]:
            if d["groupId"] != "org.photonvision":
                continue
            stem = f"org/photonvision/{d['artifactId']}/{version}/{d['artifactId']}-{version}"
            yield f"{stem}.pom"
            if kind == "javaDependencies":
                yield f"{stem}.jar"
                yield f"{stem}-sources.jar"
                continue
            if kind == "cppDependencies":
                yield f"{stem}-headers.zip"
                yield f"{stem}-sources.zip"
            for platform in d.get("binaryPlatforms") or d["validPlatforms"]:
                yield f"{stem}-{platform}.zip"
                yield f"{stem}-{platform}debug.zip"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("version")
    parser.add_argument("output", type=Path)
    parser.add_argument("site", type=Path)
    parser.add_argument("--wpilib", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"v20\d\d\.\d+\.\d+-ck\.\d+", args.version):
        raise SystemExit(f"{args.version}: a version is like v2027.0.0-ck.1")
    dep = vendordep(args.version, args.wpilib)
    files = sorted(set(libraries(dep, args.version)))
    missing = [f for f in files if not (args.output / "maven" / f).is_file()]
    if missing:
        raise SystemExit("Not built:\n" + "\n".join(missing))
    args.site.mkdir(parents=True)
    for f in files:
        to = args.site / "maven" / f
        to.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(args.output / "maven" / f, to)
    text = json.dumps(dep, indent=2) + "\n"
    for name in (f"{NAME}.json", f"{NAME}-{args.version}.json"):  # the newest, and this one for good
        (args.site / name).write_text(text)
    size = sum((args.site / "maven" / f).stat().st_size for f in files)
    print(f"{NAME} {args.version}: {len(files)} files, {size / 1e6:.0f} MB")


if __name__ == "__main__":
    main()

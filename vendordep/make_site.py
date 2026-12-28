#!/usr/bin/env python3
"""Turns PhotonLib's build output into a vendordep that a web page can serve.

    python3 vendordep/make_site.py VERSION BUILD_OUTPUT SITE [--wpilib FOLDER]

VERSION       like v2027.0.0-ck.1
BUILD_OUTPUT  a folder for each build computer, with what "publish -PcopyOfflineArtifacts" left in its build/outputs:
              maven-Linux, maven-Linux Arm, maven-Systemcore, maven-macOS, maven-Windows and maven-Windows Arm
SITE          a new folder: maven/ with the libraries, and photonlib.json, the only file that a robot project needs
--wpilib      where CameraServer.json and AprilTag.json are. Without it, they come from WPILib's repository

It stops if a file is missing or damaged.
"""
import argparse
import json
import os
import re
import shutil
import urllib.request
import xml.etree.ElementTree
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
NAME = "photonlib"  # like PhotonVision's, also the file: a robot project has one or the other
# Not PhotonVision's. VS Code finds updates by uuid, and "Update all" would put their next release over this library without asking.
UUID = "57da0b14-49b7-4731-b497-f394875689f3"
OWNER, REPOSITORY = os.environ.get("GITHUB_REPOSITORY", "michaelgtodd/photonvision").split("/")
SITE_URL = f"https://{OWNER}.github.io/{REPOSITORY}"
# Each computer also builds jars, headers and poms, and those have the build date in them. So all of these come from one.
COMMON = "Linux"
PLATFORMS = {"linuxx86-64": "Linux", "linuxarm64": "Linux Arm", "linuxsystemcore": "Systemcore", "osxuniversal": "macOS", "windowsx86-64": "Windows",
             "windowsarm64": "Windows Arm"}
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
    dep.update(uuid=UUID, mavenUrls=[f"{SITE_URL}/maven"], jsonUrl=f"{SITE_URL}/{NAME}.json")
    # PhotonVision builds these for Linux on Arm too, but its file does not name them. A project there gets no library and no warning.
    for d in dep["jniDependencies"] + dep["cppDependencies"]:
        platforms = d.get("validPlatforms") or d["binaryPlatforms"]
        if "linuxarm64" not in platforms:
            platforms.append("linuxarm64")
    # For a project that has theirs under another file name. Without this, Gradle takes one of the two and says nothing.
    dep["conflictsWith"] = [{"uuid": theirs, "errorMessage": "There are two PhotonLib files in vendordeps. Keep only one.",
                             "offlineFileName": f"{NAME}.json"}]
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
    """The files that Gradle can ask for, and the computer that each one comes from."""
    for kind in KINDS:
        for d in dep[kind]:
            if d["groupId"] != "org.photonvision":
                continue
            stem = f"org/photonvision/{d['artifactId']}/{version}/{d['artifactId']}-{version}"
            yield f"{stem}.pom", COMMON
            if kind == "javaDependencies":
                yield f"{stem}.jar", COMMON
                yield f"{stem}-sources.jar", COMMON
                continue
            if kind == "cppDependencies":
                yield f"{stem}-headers.zip", COMMON
                yield f"{stem}-sources.zip", COMMON
            for platform in d.get("binaryPlatforms") or d["validPlatforms"]:
                yield f"{stem}-{platform}.zip", PLATFORMS[platform]
                yield f"{stem}-{platform}debug.zip", PLATFORMS[platform]


def problem(file, version):
    """What is wrong with this file, or None."""
    if not file.is_file():
        return "missing"
    try:
        if file.suffix == ".pom":
            found = xml.etree.ElementTree.parse(file).findtext("{*}version")
            return None if found == version else f"is for version {found}"
        with zipfile.ZipFile(file) as z:
            if bad := z.testzip():
                return f"damaged: {bad}"
            names = [n for n in z.namelist() if not n.endswith("/")]
    except Exception as e:  # zipfile and zlib have many kinds of errors for damaged files
        return f"damaged: {e}"
    wanted = {"-headers.zip": (".h",), "-sources.zip": (".cpp",), "-sources.jar": (".java",), ".jar": (".class",)}
    ends = next((e for tail, e in wanted.items() if file.name.endswith(tail)), (".so", ".dylib", ".dll"))
    return None if any(n.endswith(ends) for n in names) else f"has no {' or '.join(ends)} file in it"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("version")
    parser.add_argument("output", type=Path)
    parser.add_argument("site", type=Path)
    parser.add_argument("--wpilib", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"v20\d\d\.\d+\.\d+-ck\.\d", args.version):
        raise SystemExit(f"{args.version}: a version is like v2027.0.0-ck.1. After ck.9 comes v2027.0.1-ck.1, because VS Code takes ck.10 for older than ck.9")
    dep = vendordep(args.version, args.wpilib)
    files = {f: args.output / f"maven-{computer}" / "maven" / f for f, computer in libraries(dep, args.version)}
    wrong = [f"{file}: {what}" for file in files.values() if (what := problem(file, args.version))]
    if wrong:
        raise SystemExit("\n".join(wrong))
    args.site.mkdir(parents=True)
    for f, file in files.items():
        to = args.site / "maven" / f
        to.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(file, to)
    text = json.dumps(dep, indent=2) + "\n"
    for name in (f"{NAME}.json", f"{NAME}-{args.version}.json"):  # the newest, and this one for good
        (args.site / name).write_text(text)
    size = sum((args.site / "maven" / f).stat().st_size for f in files)
    print(f"{NAME} {args.version}: {len(files)} files, {size / 1e6:.0f} MB")


if __name__ == "__main__":
    main()

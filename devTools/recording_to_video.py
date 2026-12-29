#!/usr/bin/env python3
"""Turns a recording of PhotonVision's match recorder into one video per camera.

    python3 recording_to_video.py 0012_2027-03-06_14-05-09_Q12.wpilog

The videos are put next to the recording. All begin at the same moment, and it
prints which time in the robot's log that is. Needs ffmpeg, but no Python
packages.
"""

import argparse
import pathlib
import re
import struct
import subprocess
import sys


def records(path):
    """(time in microseconds, entry number, position, size) of everything in a .wpilog."""
    end = path.stat().st_size
    with open(path, "rb") as file:
        head = file.read(12)
        if head[:6] != b"WPILOG":
            sys.exit(f"{path} is not a .wpilog")
        position = 12 + int.from_bytes(head[8:12], "little")
        while position < end:
            file.seek(position)
            head = file.read(17)
            if not head:
                return
            lengths = [(head[0] & 3) + 1, (head[0] >> 2 & 3) + 1, (head[0] >> 4 & 7) + 1]
            values, at = [], 1
            for length in lengths:
                values.append(int.from_bytes(head[at : at + length], "little"))
                at += length
            entry, size, time = values
            if position + at + size > end:
                return  # the power went off while this was written
            yield time, entry, position + at, size
            position += at + size


def pictures(path):
    """The pictures of each camera: {name: [(time, position, size)]}."""
    names, cameras = {}, {}
    with open(path, "rb") as file:
        for time, entry, position, size in records(path):
            if entry == 0:
                file.seek(position)
                data = file.read(size)
                if data[0] == 0:
                    number, length = struct.unpack_from("<II", data, 1)
                    name = data[9 : 9 + length].decode()
                    match = re.fullmatch(r"/photonvision/(.*)/image", name)
                    if match:
                        names[number] = match[1]
            elif entry in names:
                cameras.setdefault(names[entry], []).append((time, position, size))
    return {name: sorted(found) for name, found in cameras.items()}


def copy_without_pictures(path, target):
    skipped = set()
    with open(path, "rb") as file, open(target, "wb") as out:
        file.seek(8)
        out.write(b"WPILOG\x00\x01" + (extra := file.read(4)) + file.read(int.from_bytes(extra, "little")))
        for time, entry, position, size in records(path):
            if entry in skipped:
                continue
            file.seek(position)
            data = file.read(size)
            if entry == 0 and data[0] == 0 and b"image/jpeg" in data:
                skipped.add(struct.unpack_from("<I", data, 1)[0])
                continue
            out.write(struct.pack("<BIIQ", 0x7F, entry, size, time) + data)


def jpeg_size(data):
    """(width, height) of a JPEG."""
    at = 2
    while at + 9 < len(data):
        marker, length = data[at + 1], int.from_bytes(data[at + 2 : at + 4], "big")
        if marker in (0xC0, 0xC1, 0xC2):
            return int.from_bytes(data[at + 7 : at + 9], "big"), int.from_bytes(data[at + 5 : at + 7], "big")
        at += 2 + length
    raise ValueError("not a JPEG")


def write_video(path, found, begin, fps, target):
    with open(path, "rb") as file:

        def read(picture):
            file.seek(picture[1])
            return file.read(picture[2])

        # The size changes if analysis mode was switched during the recording
        width, height = max(jpeg_size(read(p)) for p in (found[0], found[len(found) // 2], found[-1]))
        width, height = width // 2 * 2, height // 2 * 2
        # fmt: off
        ffmpeg = subprocess.Popen(
            ["ffmpeg", "-loglevel", "error", "-y",
             "-f", "image2pipe", "-c:v", "mjpeg", "-framerate", str(fps), "-i", "-",
             "-vf", f"scale={width}:{height}", "-c:v", "libx264", "-preset", "veryfast", "-crf", "20",
             "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(target)],
            stdin=subprocess.PIPE,
        )
        # fmt: on
        # Each video frame is the newest picture of its time, so a dropout is a still picture
        newest, data = -1, None
        try:
            for frame in range(int((found[-1][0] - begin) * fps / 1e6) + 1):
                time = begin + (frame + 0.5) * 1e6 / fps
                shown = max(newest, 0)
                while shown + 1 < len(found) and found[shown + 1][0] <= time:
                    shown += 1
                if shown != newest:
                    newest, data = shown, read(found[shown])
                ffmpeg.stdin.write(data)
            ffmpeg.stdin.close()
        except BrokenPipeError:
            pass
        if ffmpeg.wait() != 0:
            sys.exit(f"ffmpeg could not write {target}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("recording", type=pathlib.Path)
    parser.add_argument("--camera", help="only this camera")
    parser.add_argument("--fps", type=int, default=30, help="of the video (default 30)")
    parser.add_argument("--pictures", action="store_true", help="save the original pictures instead of a video")
    parser.add_argument("--without-pictures", action="store_true", help="make a small copy for AdvantageScope instead")
    options = parser.parse_args()

    if options.without_pictures:
        target = options.recording.with_name(options.recording.stem + "_no-pictures.wpilog")
        copy_without_pictures(options.recording, target)
        print(f"{target}, {target.stat().st_size / 1e6:.1f} MB")
        return

    cameras = pictures(options.recording)
    if options.camera:
        cameras = {name: found for name, found in cameras.items() if name == options.camera}
    if not cameras:
        sys.exit("There are no pictures of that in this recording")
    begin = min(found[0][0] for found in cameras.values())

    for name, found in cameras.items():
        target = options.recording.with_name(f"{options.recording.stem}_{re.sub(r'[^A-Za-z0-9-]+', '_', name)}")
        if options.pictures:
            target.mkdir(exist_ok=True)
            with open(options.recording, "rb") as file:
                for time, position, size in found:
                    file.seek(position)
                    (target / f"{time}.jpg").write_bytes(file.read(size))
        else:
            target = target.with_name(target.name + ".mp4")
            write_video(options.recording, found, begin, options.fps, target)
        seconds = max((found[-1][0] - found[0][0]) / 1e6, 1e-6)
        print(f"{name}: {len(found)} pictures, {seconds:.1f} s, {(len(found) - 1) / seconds:.1f} fps -> {target}")
    print(f"The videos begin at {begin / 1e6:.3f} s in the robot's log")


if __name__ == "__main__":
    main()

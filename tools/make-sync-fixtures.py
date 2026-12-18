"""Generate three original 210s MP4 releases for Hikari Includer QA (Python 3 + ffmpeg).

Usage: python tools/make-sync-fixtures.py build/sync-fixtures
No dependencies, external media, HTTP server or credentials. Existing outputs are not overwritten.
Use picture.mp4 as video + donor_{late,early}.mp4 as the other source (through a supported,
seekable test source). Expected Hikari offsets: +400/-400 ms, respectively. Seek across the
three clap/flash marks at 30, 106 and 177 seconds. At zero manual offset corresponding donor
claps miss flashes by exactly 10 frames. This is a fixed-delay fixture, not a drift/edition test.
"""
import argparse
from array import array
import math
from pathlib import Path
import random
import shutil
import subprocess
import sys
import tempfile
import wave

RATE, FPS, SECONDS = 16_000, 25, 210
MARKS = (30, 106, 177)
WIDTH, HEIGHT = 96, 54


def make_sources(folder):
    rng = random.Random(37)
    wav = folder / "source.wav"
    with wave.open(str(wav), "wb") as w:
        w.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        for second in range(SECONDS):
            audio = array("h")
            while len(audio) < RATE:
                n = min(RATE - len(audio), rng.randint(1200, 3900))
                a, b = [2 * math.pi * rng.randint(300, 3300) / RATE for _ in range(2)]
                pos = len(audio)
                for i in range(n):
                    value = (1 - i/n) * (4100 * math.sin(a*i) + 2900 * math.sin(b*i))
                    if second in MARKS and pos + i < RATE // 25:
                        value = 24_000 * math.sin(2 * math.pi * 1200 * (pos+i) / RATE)
                    audio.append(round(value))
            if sys.byteorder == "big":
                audio.byteswap()
            w.writeframesraw(audio.tobytes())

    raw = folder / "picture.gray"
    with raw.open("wb") as video:
        for tick in range(SECONDS * FPS):
            if tick % 5 == 0:
                rows = [b"".join(bytes([rng.randint(32, 190)]) * 12 for _ in range(8)) for _ in range(6)]
                still = b"".join(row * 9 for row in rows)
            frame = bytearray(still)
            x, y = (3 * tick) % (WIDTH - 14), (2 * tick) % (HEIGHT - 8)
            for row in range(y, y + 8):
                begin = row * WIDTH + x
                frame[begin:begin + 14] = b"\xe0" * 14
            video.write(b"\xff" * len(frame) if tick in (s * FPS for s in MARKS) else frame)
    return raw, wav


def verify(ff, file, delta):
    # Check the first white frame and first loud 5ms PCM block in a ±80ms neighborhood of
    # every expected event, after decoding the actual encoded MP4 (not its nominal PTS).
    for second in MARKS:
        start = second + delta / 1000 - 0.08
        common = [ff, "-v", "error", "-ss", f"{start:.3f}", "-i", str(file), "-t", "0.160"]
        frames = subprocess.check_output(common + ["-an", "-vf", "scale=1:1,format=gray", "-f", "rawvideo", "-"])
        flash = next((i for i, pixel in enumerate(frames) if pixel > 230), None)
        assert flash == 2, (file.name, "flash", start, flash)
        pcm = array("h")
        pcm.frombytes(subprocess.check_output(common + ["-vn", "-ar", str(RATE), "-ac", "1", "-f", "s16le", "-"]))
        if sys.byteorder == "big":
            pcm.byteswap()
        width = RATE // 200
        claps = [i for i in range(0, len(pcm)-width+1, width)
                 if sum(v*v for v in pcm[i:i+width]) > width * 11_000**2]
        assert claps and abs(claps[0] - RATE * 80 // 1000) <= width, (file.name, "clap", start, claps[:1])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    folder = parser.parse_args().out
    ff = shutil.which("ffmpeg")
    if not ff:
        parser.error("ffmpeg not found on PATH")
    folder.mkdir(parents=True, exist_ok=True)
    names = (("picture", 0), ("donor_late", 400), ("donor_early", -400))
    for name, _ in names:
        if (folder / (name + ".mp4")).exists():
            parser.error(f"{name}.mp4 exists; select a new output directory")
    with tempfile.TemporaryDirectory(dir=folder) as temp:
        raw, wav = make_sources(Path(temp))
        for name, delta in names:
            out = Path(temp) / (name + ".mp4")
            # Move BOTH tracks of the source edition, so visual and audio evidence agree.
            vf = "null" if not delta else ("tpad=start=10:start_mode=clone" if delta > 0 else
                                            "trim=start_frame=10,setpts=PTS-STARTPTS,tpad=stop=10:stop_mode=clone")
            af = "anull" if not delta else ("adelay=400" if delta > 0 else
                                             "atrim=start=0.4,asetpts=PTS-STARTPTS,apad")
            subprocess.run([ff, "-v", "error", "-nostdin", "-f", "rawvideo", "-pixel_format", "gray",
                            "-video_size", f"{WIDTH}x{HEIGHT}", "-framerate", str(FPS), "-i", str(raw),
                            "-i", str(wav), "-vf", vf + ",format=yuv420p", "-af", af, "-t", str(SECONDS),
                            "-c:v", "libx264", "-g", str(FPS), "-crf", "24", "-c:a", "aac",
                            "-b:a", "64k", "-movflags", "+faststart", str(out)], check=True)
            verify(ff, out, delta)
        for name, _ in names:
            file = Path(temp) / (name + ".mp4")
            file.rename(folder / file.name)
    print("Verified 3 clips: donor PTS = picture PTS + 0 / +400 / -400 ms.")


if __name__ == "__main__":
    main()

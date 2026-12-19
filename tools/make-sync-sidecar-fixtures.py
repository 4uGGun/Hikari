"""Make original video-only + sidecar audio cases from the generated MP4 sync fixtures.

Run tools/make-sync-fixtures.py first, then:
  python tools/make-sync-sidecar-fixtures.py build/sync-fixtures build/sync-sidecar-fixtures

Use picture-only.mp4 (or picture-only.m3u8) as the picture with reference.wav
as its own separate audio. Use donor_late.wav / donor_early.wav for external
audio. Expected offsets +400 / -400 ms. reference_wrong.wav is a decoy with
no shared landmarks. At 30 / 106 / 177 s, verify the picture flash and audible
clap, then seek and check again. Generated media is local QA, not repository
assets. This script checks decoded fixture timing, not Android playback.
"""
import argparse
from array import array
from pathlib import Path
import shutil
import subprocess
import sys
import wave

RATE, SECONDS = 16_000, 210
MARKS = (30, 106, 177)


def transcode(ffmpeg, input_file, *args):
    subprocess.run([ffmpeg, "-v", "error", "-nostdin", "-i", str(input_file), *args], check=True)


def clap(path, second):
    with wave.open(str(path), "rb") as wav:
        assert (wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) == (1, 2, RATE)
        assert abs(wav.getnframes() - SECONDS * RATE) <= RATE // 4
        start = second * RATE - RATE // 2
        wav.setpos(start)
        samples = array("h")
        samples.frombytes(wav.readframes(RATE + RATE // 5))
    if sys.byteorder == "big":
        samples.byteswap()
    block = RATE // 200
    hit = next((i for i in range(0, len(samples)-block+1, block)
                if sum(x*x for x in samples[i:i+block]) > block * 11_000**2), None)
    return None if hit is None else (hit - RATE // 2) * 1000 / RATE


def check_picture(ffmpeg, path, second):
    frames = subprocess.check_output([
        ffmpeg, "-v", "error", "-nostdin", "-ss", f"{second - .08:.3f}",
        "-i", str(path), "-t", "0.160", "-an", "-vf", "scale=1:1,format=gray",
        "-c:v", "rawvideo", "-threads:v", "1", "-f", "rawvideo", "-",
    ])
    hits = [i for i, pixel in enumerate(frames) if pixel > 230]
    assert len(hits) == 1 and abs(hits[0] - 2) <= 1, (path, second, hits)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mp4", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        parser.error("ffmpeg not found on PATH")
    meters = (("picture", "reference", 0), ("donor_late", "donor_late", 400),
              ("donor_early", "donor_early", -400))
    mp4 = {source: (args.mp4 / f"{source}.mp4").resolve() for source, _, _ in meters}
    if not all(path.is_file() for path in mp4.values()):
        parser.error("run make-sync-fixtures.py to generate the three MP4s first")
    out = args.out.resolve()
    if out.exists():
        parser.error("choose a new output directory")
    out.mkdir(parents=True)
    for source, name, _ in meters:
        transcode(ffmpeg, mp4[source], "-map", "0:a:0", "-vn", "-c:a", "pcm_s16le",
                  "-ar", str(RATE), "-ac", "1", str(out / f"{name}.wav"))
    transcode(ffmpeg, mp4["picture"], "-map", "0:v:0", "-an", "-c:v", "copy",
              "-movflags", "+faststart", str(out / "picture-only.mp4"))
    subprocess.run([
        ffmpeg, "-v", "error", "-nostdin", "-i", str(out / "picture-only.mp4"), "-map", "0:v:0",
        "-an", "-c:v", "copy", "-f", "hls", "-hls_time", "4", "-hls_playlist_type", "vod",
        "-hls_segment_type", "fmp4", "-hls_flags", "independent_segments+single_file",
        "-hls_segment_filename", "picture-only.m4s", "picture-only.m3u8",
    ], cwd=out, check=True)
    subprocess.run([
        ffmpeg, "-v", "error", "-nostdin", "-f", "lavfi", "-i",
        f"sine=frequency=780:sample_rate={RATE}:duration={SECONDS}",
        "-c:a", "pcm_s16le", str(out / "reference_wrong.wav"),
    ], check=True)
    for sec in MARKS:
        check_picture(ffmpeg, out / "picture-only.mp4", sec)
        check_picture(ffmpeg, out / "picture-only.m3u8", sec)
        assert clap(out / "reference_wrong.wav", sec) is None
        for _, name, lag in meters:
            measured = clap(out / f"{name}.wav", sec)
            assert measured is not None and abs(measured - lag) <= 10, (name, sec, measured)
    print("Verified video-only MP4/HLS, independent PCM WAV, decoy and 0 / +400 / -400 ms landmarks.")


if __name__ == "__main__":
    main()

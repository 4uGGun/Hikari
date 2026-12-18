"""Pack the 210 s original sync fixtures into long HLS assets for Android player QA.

Run make-sync-fixtures.py first, then:
  python tools/make-sync-hls-fixtures.py build/sync-fixtures build/sync-hls-fixtures

Use picture/master.m3u8 as the picture source. In each donor's master, select
audio_1 (the non-default rendition, also language "ru"). Expected results are
+400 ms for donor_late, -400 ms for donor_early. Selecting audio_0 instead reads
the unshifted audio; it must not be sampled as audio_1. That deliberately
conflicts with the donor video. Verify the clap/flash after applying the chosen
shift and after seeks to 30, 106 and 177 seconds.
No server is started; serve this directory from an authorized seekable test
source that supports Range. This validates fixture timing, not Android playback.
"""
import argparse
from array import array
from pathlib import Path
import shutil
import subprocess
import sys


def package(ffmpeg, folder, video, control):
    folder.mkdir()
    subprocess.run([
        ffmpeg, "-v", "error", "-nostdin", "-i", str(video), "-i", str(control),
        "-map", "1:a:0", "-map", "0:a:0", "-map", "0:v:0", "-c", "copy",
        "-f", "hls", "-hls_time", "4", "-hls_playlist_type", "vod",
        "-hls_segment_type", "fmp4", "-hls_flags", "independent_segments+single_file",
        "-var_stream_map", "a:0,agroup:qa,default:yes,language:ru,name:control "
        "a:1,agroup:qa,default:no,language:ru,name:matched v:0,agroup:qa,name:picture",
        "-master_pl_name", "master.m3u8", "-hls_segment_filename", "pack_%v.m4s",
        "track_%v.m3u8",
    ], cwd=folder, check=True)
    master = folder / "master.m3u8"
    audio = [line for line in master.read_text(encoding="utf-8").splitlines()
             if line.startswith("#EXT-X-MEDIA:TYPE=AUDIO")]
    assert len(audio) == 2, audio
    for i, (line, rendition) in enumerate(zip(audio, ("control", "matched"))):
        default = "YES" if i == 0 else "NO"
        assert all(key in line for key in (f'NAME="audio_{i}"', f"DEFAULT={default}",
                                          'LANGUAGE="ru"', f'URI="track_{rendition}.m3u8"')), line
    for rendition in ("control", "matched", "picture"):
        lines = (folder / f"track_{rendition}.m3u8").read_text(encoding="utf-8").splitlines()
        segments = [float(line.removeprefix("#EXTINF:").split(",")[0])
                    for line in lines if line.startswith("#EXTINF:")]
        assert "#EXT-X-ENDLIST" in lines and len(segments) >= 50, rendition
        assert sum(line.startswith("#EXT-X-BYTERANGE:") for line in lines) == len(segments), rendition
        assert 209.5 <= sum(segments) <= 210.5, (rendition, sum(segments))
    return master


def landmarks(ffmpeg, playlist, second):
    command = [ffmpeg, "-v", "error", "-nostdin", "-ss", f"{second - .8:.3f}",
               "-i", str(playlist), "-t", "1.6"]
    claps = []
    for track in ("0:a:0", "0:a:1"):
        pcm = array("h")
        pcm.frombytes(subprocess.check_output(command + ["-map", track, "-ar", "16000",
                                                        "-ac", "1", "-f", "s16le", "-"]))
        if sys.byteorder == "big":
            pcm.byteswap()
        hit = next((i for i in range(0, len(pcm)-80, 80)
                    if sum(x*x for x in pcm[i:i+80]) > 80 * 11_000**2), None)
        assert hit is not None, (playlist, second, track)
        claps.append(hit * 1000 / 16_000)
    frames = subprocess.check_output(command + ["-map", "0:v:0", "-vf", "scale=1:1,format=gray",
                                               "-f", "rawvideo", "-"])
    flash = next((i for i, value in enumerate(frames) if value > 230), None)
    assert flash is not None, (playlist, second)
    return claps[0], claps[1], flash * 40


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mp4", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        parser.error("ffmpeg not found on PATH")
    titles = (("picture", 0), ("donor_late", 400), ("donor_early", -400))
    mp4 = {name: (args.mp4 / f"{name}.mp4").resolve() for name, _ in titles}
    if not all(path.is_file() for path in mp4.values()):
        parser.error("run make-sync-fixtures.py to generate the three MP4s first")
    out = args.out.resolve()
    if out.exists():
        parser.error("choose a new output directory")
    out.mkdir(parents=True)
    masters = {name: package(ffmpeg, out / name, mp4[name], mp4["picture"]) for name, _ in titles}
    for sec in (30, 106, 177):
        expected_control, _, expected_flash = landmarks(ffmpeg, masters["picture"], sec)
        for name, lag in titles:
            control, selected, flash = landmarks(ffmpeg, masters[name], sec)
            assert abs(control - expected_control) <= 10, (name, sec, "control", control - expected_control)
            assert abs(selected - expected_control - lag) <= 10, (name, sec, "audio", selected - expected_control)
            assert abs(flash - expected_flash - lag) <= 40, (name, sec, "video", flash - expected_flash)
    print("Verified 3 long HLS assets: 2 audio renditions each and 0 / +400 / -400 ms decoded landmarks.")


if __name__ == "__main__":
    main()

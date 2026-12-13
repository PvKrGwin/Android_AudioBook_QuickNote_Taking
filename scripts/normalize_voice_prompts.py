#!/usr/bin/env python3
"""Normalize bundled speech only; this script is not part of the Android build.

Requires Python 3 and FFmpeg on PATH. The user's preferred media-start recording
is the fixed reference and is copied unchanged. Every other whitelisted prompt
targets one LU above its measured -18.01 LUFS, with at least 1 dB true-peak room.
The fixed target prevents repeated runs from increasing the volume again.

Example:
  python scripts/normalize_voice_prompts.py --output-dir /tmp/rider-prompts \
      --report /tmp/rider-prompt-levels.json

Review the report, then copy the WAV files into app/src/main/res/raw. Original
baseline measurements for the shipped update are in docs/voice-prompt-levels.json.
This never reads user recordings or changes Android stream-volume settings.
"""

import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import wave


REFERENCE = "cue_start_media.wav"
REFERENCE_SHA256 = "a88da43c4fe378ede03d16357e2b5592591db020bf7aa66ff1006c990ff7142d"
REFERENCE_LUFS = -18.01
TARGET_LUFS = -17.01
TRUE_PEAK_CEILING_DBTP = -1.0
LIMITER_CEILING_DB = -1.2  # Reserve room for final resampling and quantization.
LOUDNESS_TOLERANCE_LU = 0.10
MAX_GAIN_DB = 8.0

# Speech assets only: no wake/stop beeps, Bluetooth melodies, taps, sync chimes,
# delete effects, scene music, or recorded user audio may enter this workflow.
SPOKEN_PROMPTS = (
    "cue_hands_free_low_battery.wav",
    "cue_hands_free_pausing.wav",
    "cue_hands_free_playing.wav",
    "cue_hands_free_record_unavailable.wav",
    "cue_hands_free_recording_limit.wav",
    "cue_hands_free_rewinding.wav",
    "cue_hands_free_rewinding_10.wav",
    "cue_hands_free_rewinding_20.wav",
    "cue_hands_free_rewinding_30.wav",
    "cue_hands_free_rewinding_40.wav",
    "cue_hands_free_rewinding_50.wav",
    "cue_hands_free_rewinding_60.wav",
    "cue_hands_free_still_listening.wav",
    "cue_hands_free_wake_suspended.wav",
    "cue_recording_ended.wav",
    "cue_recording_low_battery.wav",
    "cue_recording_metadata_storage.wav",
    "cue_recording_storage_full.wav",
    "cue_recording_storage_stopped.wav",
    "cue_start_individual.wav",
    REFERENCE,
    "cue_start_topic.wav",
    "cue_voice_command_unclear.wav",
    "cue_voice_media_action_unavailable.wav",
    "cue_voice_no_media.wav",
    "cue_voice_no_recording.wav",
    "cue_voice_session_close.wav",
    "cue_voice_session_open.wav",
)


def db(value):
    return 20 * math.log10(value) if value > 0 else -120.0


def read_pcm(path):
    with wave.open(str(path), "rb") as audio:
        params = audio.getparams()
        if params.sampwidth != 2 or params.comptype != "NONE":
            raise ValueError(f"Expected 16-bit PCM speech: {path}")
        data = audio.readframes(params.nframes)
    values = struct.unpack("<" + str(len(data) // 2) + "h", data)
    return params, values


def measure(path):
    params, samples = read_pcm(path)
    process = subprocess.run([
        "ffmpeg", "-hide_banner", "-nostats", "-i", str(path), "-af",
        f"loudnorm=I={TARGET_LUFS}:TP={LIMITER_CEILING_DB}:LRA=11:print_format=json",
        "-f", "null", "-",
    ], check=True, capture_output=True, text=True)
    match = re.search(r'\{[^{}]+"input_i"[^{}]+\}', process.stderr, re.S)
    if match is None:
        raise ValueError(f"No loudness measurement for {path}")
    loudness = json.loads(match.group())
    rms = math.sqrt(sum(sample * sample for sample in samples) / len(samples))
    raw = path.read_bytes()
    result = {
        "integrated_lufs": float(loudness["input_i"]),
        "true_peak_dbtp": float(loudness["input_tp"]),
        "sample_peak_dbfs": round(db(max(abs(sample) for sample in samples) / 32768), 4),
        "rms_dbfs": round(db(rms / 32768), 4),
        "clipped_samples": sum(sample >= 32767 or sample <= -32768 for sample in samples),
        "frames": params.nframes,
        "sample_rate": params.framerate,
        "channels": params.nchannels,
        "sample_width": params.sampwidth,
        "sha256": hashlib.sha256(raw).hexdigest(),
    }
    if not math.isfinite(result["integrated_lufs"]):
        raise ValueError(f"Prompt has no measurable speech: {path}")
    return result


def write_gain(source, output, gain_db):
    params, samples = read_pcm(source)
    multiplier = 10 ** (gain_db / 20)
    adjusted = [round(sample * multiplier) for sample in samples]
    if max(adjusted) >= 32767 or min(adjusted) <= -32768:
        raise ValueError(f"Linear gain would clip {source.name}")
    with wave.open(str(output), "wb") as audio:
        audio.setparams(params)
        audio.writeframes(struct.pack("<" + str(len(adjusted)) + "h", *adjusted))


def write_limited(source, output, gain_db, ceiling_db):
    params, _ = read_pcm(source)
    limit = 10 ** (ceiling_db / 20)
    filters = (
        f"aresample=192000,volume={gain_db:.8f}dB,"
        f"alimiter=limit={limit:.12f}:attack=5:release=50:level=false:latency=true,"
        f"aresample={params.framerate},apad=whole_len={params.nframes},"
        f"atrim=end_sample={params.nframes}"
    )
    subprocess.run([
        "ffmpeg", "-y", "-hide_banner", "-nostats", "-i", str(source),
        "-af", filters, "-ac", str(params.nchannels), "-ar", str(params.framerate),
        "-c:a", "pcm_s16le", str(output),
    ], check=True, capture_output=True, text=True)


def normalize(source, output):
    before = measure(source)
    gain_db = TARGET_LUFS - before["integrated_lufs"]
    limited = False
    method = "reference unchanged" if source.name == REFERENCE else "already normalized"
    if source.name == REFERENCE or (
        abs(gain_db) <= 0.05 and before["true_peak_dbtp"] <= TRUE_PEAK_CEILING_DBTP
    ):
        shutil.copyfile(source, output)
        gain_db = 0.0
    else:
        method = "linear gain"
        limited = before["true_peak_dbtp"] + gain_db > LIMITER_CEILING_DB
        ceiling_db = LIMITER_CEILING_DB
        for _ in range(6):
            if abs(gain_db) > MAX_GAIN_DB:
                raise ValueError(f"Unexpected gain request for {source.name}: {gain_db:.2f} dB")
            if limited:
                method = "gain with oversampled peak limiting"
                write_limited(source, output, gain_db, ceiling_db)
            else:
                write_gain(source, output, gain_db)
            current = measure(output)
            error = TARGET_LUFS - current["integrated_lufs"]
            if current["true_peak_dbtp"] > TRUE_PEAK_CEILING_DBTP:
                limited = True
                ceiling_db -= current["true_peak_dbtp"] - TRUE_PEAK_CEILING_DBTP + 0.10
            elif abs(error) <= 0.05:
                break
            gain_db += error
        else:
            raise ValueError(f"Normalization failed to converge for {source.name}")

    after = measure(output)
    for field in ("frames", "sample_rate", "channels", "sample_width"):
        if after[field] != before[field]:
            raise ValueError(f"Changed {field} for {source.name}")
    if after["clipped_samples"] or after["true_peak_dbtp"] > TRUE_PEAK_CEILING_DBTP:
        raise ValueError(f"Insufficient peak headroom for {source.name}")
    if source.name == REFERENCE:
        if after["sha256"] != REFERENCE_SHA256:
            raise ValueError("The reference announcement must remain byte-identical")
    elif abs(after["integrated_lufs"] - TARGET_LUFS) > LOUDNESS_TOLERANCE_LU:
        raise ValueError(f"Loudness target missed for {source.name}")
    return {"file": source.name, "method": method, "input_gain_db": round(gain_db, 3),
        "before": before, "after": after}


def main():
    repository = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-dir", type=Path, default=repository / "app/src/main/res/raw")
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if args.source_dir.resolve() == args.output_dir.resolve():
        parser.error("Use a separate output directory so the original assets stay available")
    reference = args.source_dir / REFERENCE
    if hashlib.sha256(reference.read_bytes()).hexdigest() != REFERENCE_SHA256:
        parser.error("Reference announcement differs from the pinned preferred recording")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="rider-voice-prompts-") as temporary:
        staging = Path(temporary)
        records = [normalize(args.source_dir / name, staging / name) for name in SPOKEN_PROMPTS]
        report = {
            "reference": {"file": REFERENCE, "sha256": REFERENCE_SHA256,
                "integrated_lufs": REFERENCE_LUFS, "unchanged": True},
            "target_lufs": TARGET_LUFS,
            "true_peak_ceiling_dbtp": TRUE_PEAK_CEILING_DBTP,
            "loudness_tolerance_lu": LOUDNESS_TOLERANCE_LU,
            "scope": "Bundled spoken prompts only; no system volume or user-audio changes",
            "prompts": records,
        }
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(report, indent=2) + "\n")
        for name in SPOKEN_PROMPTS:
            shutil.copyfile(staging / name, args.output_dir / name)
    changed = sum(row["before"]["sha256"] != row["after"]["sha256"] for row in records)
    print(f"Verified {len(records)} spoken prompts; changed {changed}; reference unchanged")
    print(f"Other prompts target {TARGET_LUFS:.2f} LUFS; true peaks <= {TRUE_PEAK_CEILING_DBTP:.1f} dBTP")
    print(args.report)


if __name__ == "__main__":
    main()

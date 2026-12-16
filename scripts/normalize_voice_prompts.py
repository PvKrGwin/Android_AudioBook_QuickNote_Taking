#!/usr/bin/env python3
"""Master bundled speech only; this script is not part of the Android build.

Requires Python 3 and FFmpeg on PATH. All whitelisted announcements, including
media-start, use a fixed -14.01 LUFS target, a gentle speech-presence EQ, and at
least 1 dB of true-peak room. Timing, sample rate, and channel count are retained.
The baseline manifest identifies already-mastered audio by its SHA256: reruns
copy those files unchanged, so neither gain nor equalization accumulates.

Example:
  python scripts/normalize_voice_prompts.py --output-dir /tmp/rider-prompts \
      --report /tmp/rider-prompt-levels.json

Review the report, then copy the WAV files into app/src/main/res/raw and retain
the report as docs/voice-prompt-levels.json. Use --baseline-report when processing
a separate source set. Unknown changes to an already-listed source are rejected.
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


PROFILE_ID = "speech-presence-v2"
TARGET_LUFS = -14.01
TRUE_PEAK_CEILING_DBTP = -1.0
LIMITER_CEILING_DB = -1.2  # Reserve room for final resampling and quantization.
LOUDNESS_TOLERANCE_LU = 0.10
MAX_GAIN_DB = 8.0
PRESENCE_FILTERS = "highpass=f=70:r=f64,equalizer=f=2800:t=q:w=0.9:g=2:r=f64"
PROCESSING_PROFILE = {
    "id": PROFILE_ID,
    "target_lufs": TARGET_LUFS,
    "highpass_hz": 70,
    "presence_center_hz": 2800,
    "presence_q": 0.9,
    "presence_gain_db": 2.0,
    "oversampling_hz": 192000,
    "limiter_ceiling_db": LIMITER_CEILING_DB,
    "limiter_attack_ms": 5,
    "limiter_release_ms": 50,
}

# Speech assets only: no wake/stop beeps, Bluetooth melodies, taps, sync chimes,
# delete effects, scene music, or recorded user audio may enter this workflow.
SPOKEN_PROMPTS = (
    "cue_hands_free_enabled.wav",
    "cue_hands_free_low_battery.wav",
    "cue_hands_free_pausing.wav",
    "cue_hands_free_playing.wav",
    "cue_hands_free_record_unavailable.wav",
    "cue_hands_free_recording_limit.wav",
    "cue_hands_free_recording_ending.wav",
    "cue_hands_free_recording_continued.wav",
    "cue_hands_free_recording_silent.wav",
    "cue_hands_free_rewind_amount.wav",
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
    "cue_start_media.wav",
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


def write_processed(source, output, gain_db, ceiling_db):
    params, _ = read_pcm(source)
    limit = 10 ** (ceiling_db / 20)
    filters = (
        f"aresample=192000,{PRESENCE_FILTERS},volume={gain_db:.8f}dB,"
        f"alimiter=limit={limit:.12f}:attack=5:release=50:level=false:latency=true,"
        f"aresample={params.framerate},apad=whole_len={params.nframes},"
        f"atrim=end_sample={params.nframes}"
    )
    subprocess.run([
        "ffmpeg", "-y", "-hide_banner", "-nostats", "-i", str(source),
        "-af", filters, "-ac", str(params.nchannels), "-ar", str(params.framerate),
        "-c:a", "pcm_s16le", str(output),
    ], check=True, capture_output=True, text=True)


def normalize(source, output, previous=None, previous_profile=None):
    before = measure(source)
    previous = previous or {}
    previous_before = previous.get("before", {}).get("sha256")
    previous_after = previous.get("after", {}).get("sha256")
    current_sha = before["sha256"]
    if previous_profile is not None and previous_profile != PROCESSING_PROFILE:
        raise ValueError("Mastering profile changed; provide an unprocessed source set and its baseline report")
    if previous_profile == PROCESSING_PROFILE and current_sha == previous_after:
        if (before["clipped_samples"] or before["true_peak_dbtp"] > TRUE_PEAK_CEILING_DBTP
                or abs(before["integrated_lufs"] - TARGET_LUFS) > LOUDNESS_TOLERANCE_LU):
            raise ValueError(f"Previously mastered prompt no longer validates: {source.name}")
        shutil.copyfile(source, output)
        return previous
    if previous:
        permitted = {previous_after}
        if previous_profile == PROCESSING_PROFILE:
            permitted.add(previous_before)
        if current_sha not in permitted:
            raise ValueError(f"Unrecognized baseline for {source.name}; use its matching --baseline-report")

    gain_db = TARGET_LUFS - before["integrated_lufs"]
    ceiling_db = LIMITER_CEILING_DB
    for _ in range(8):
        if abs(gain_db) > MAX_GAIN_DB:
            raise ValueError(f"Unexpected gain request for {source.name}: {gain_db:.2f} dB")
        # Every adjustment re-renders from the same unprocessed baseline. EQ and
        # limiting never run on an output from an earlier adjustment.
        write_processed(source, output, gain_db, ceiling_db)
        current = measure(output)
        error = TARGET_LUFS - current["integrated_lufs"]
        if current["true_peak_dbtp"] > TRUE_PEAK_CEILING_DBTP:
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
    if abs(after["integrated_lufs"] - TARGET_LUFS) > LOUDNESS_TOLERANCE_LU:
        raise ValueError(f"Loudness target missed for {source.name}")
    result = {"file": source.name, "method": "speech-presence EQ and oversampled peak limiting",
        "input_gain_db": round(gain_db, 3), "limiter_ceiling_db": round(ceiling_db, 3),
        "measured_increase_lu": round(after["integrated_lufs"] - before["integrated_lufs"], 3),
        "before": before, "after": after}
    if "generation" in previous:
        result["generation"] = previous["generation"]
    return result


def main():
    repository = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-dir", type=Path, default=repository / "app/src/main/res/raw")
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--baseline-report", type=Path, default=repository / "docs/voice-prompt-levels.json")
    args = parser.parse_args()
    if args.source_dir.resolve() == args.output_dir.resolve():
        parser.error("Use a separate output directory so the original assets stay available")
    baseline = json.loads(args.baseline_report.read_text())
    previous = {row["file"]: row for row in baseline["prompts"]}
    previous_profile = baseline.get("processing_profile")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="rider-voice-prompts-") as temporary:
        staging = Path(temporary)
        records = [normalize(args.source_dir / name, staging / name,
                   previous.get(name), previous_profile) for name in SPOKEN_PROMPTS]
        report = {
            "processing_profile": PROCESSING_PROFILE,
            "target_lufs": TARGET_LUFS,
            "true_peak_ceiling_dbtp": TRUE_PEAK_CEILING_DBTP,
            "loudness_tolerance_lu": LOUDNESS_TOLERANCE_LU,
            "scope": "Bundled spoken prompts only; no system volume or user-audio changes",
            "prompts": records,
        }
        if "reference" in baseline:
            report["historical_reference"] = {**baseline["reference"], "unchanged": False,
                "note": "Historical preferred level; now remastered with all spoken announcements at the user's request."}
        elif "historical_reference" in baseline:
            report["historical_reference"] = baseline["historical_reference"]
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(report, indent=2) + "\n")
        for name in SPOKEN_PROMPTS:
            shutil.copyfile(staging / name, args.output_dir / name)
    changed = sum(hashlib.sha256((args.source_dir / row["file"]).read_bytes()).hexdigest()
                  != row["after"]["sha256"] for row in records)
    print(f"Verified {len(records)} spoken prompts; changed {changed}")
    print(f"All announcements target {TARGET_LUFS:.2f} LUFS; true peaks <= {TRUE_PEAK_CEILING_DBTP:.1f} dBTP")
    print(args.report)


if __name__ == "__main__":
    main()

"""Summarize Rider Notes wake-log ZIPs offline, using Python 3.9+.

    python scripts/analyze_wake_logs.py first.zip second.zip --output report.json

Read only the manifest and event JSON. Never extract files or include transcripts,
media titles, identifiers, user notes, enrollment takes or audio in the report.
"""
import argparse
import json
import math
import re
import statistics
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

SCHEMA = "rider-wake-log/1"
LIMIT = 2 * 1024 * 1024
PHRASES = {"hey notes", "rider notes", "panda notes", "chit chat notes", "tik tik notes"}
ENGINES = {"wake_native", "wake_local", "wake_enhanced", "wake_scrib"}
ENVIRONMENTS = {"QUIET", "NOISY", "CAR", "NAVIGATION", "MEDIA", "PEOPLE", "OTHER"}
COMMANDS = ("CORRECT", "WRONG", "MISSED", "UNINTENDED", "NONE", "UNKNOWN")
DISTANCES = ("UNDER_20", "CM_20_49", "CM_50_99", "CM_100_199", "CM_200_299", "CM_300_PLUS", "IN_POCKET")
DELTAS = ("rmsDeltaDb", "durationDeltaMs", "pitchMedianDeltaHz", "voicedFractionDelta",
          "centroidDeltaHz", "rolloffDeltaHz", "spectrumOverlap")
LIMITATIONS = {"partial_reference", "untrimmed_audio", "clipping", "snr_unknown",
               "pitch_unavailable", "spectrum_unavailable"}
DEFAULTS = tuple(range(-60, -19, 5))


def number(value):
    return value if type(value) in (float, int) and math.isfinite(value) else None


def read_object(archive, name):
    """Bound decompression even when voice clips are included in the export."""
    with archive.open(name) as stream:
        raw = stream.read(LIMIT + 1)
    if len(raw) > LIMIT:
        raise ValueError("Oversized metadata")
    obj = json.loads(raw)
    if not isinstance(obj, dict):
        raise ValueError("Expected a JSON object")
    return obj


def read_export(path):
    with zipfile.ZipFile(path) as archive:
        members = archive.namelist()
        if len(set(members)) != len(members):
            raise ValueError("Duplicate archive entry")
        manifest = read_object(archive, "manifest.json")
        stamp = manifest["exportedUtcMs"]
        entries = manifest["events"]
        if (manifest["schema"] != SCHEMA or type(stamp) is not int or
                not isinstance(entries, list) or not 1 <= len(entries) <= 500 or
                manifest["eventCount"] != len(entries)):
            raise ValueError("Unknown schema or inconsistent event count")
        seen = set()
        for item in entries:
            uid = item["id"]
            name = f"events/{uid}/event.json"
            if str(UUID(uid)) != uid or uid in seen or name != item["path"]:
                raise ValueError("Invalid event index")
            seen.add(uid)
            row = read_object(archive, name)
            if row["schema"] != SCHEMA or row["id"] != uid:
                raise ValueError("Inconsistent event")
            label = row["review"]["label"]
            if label not in ("TP", "FP", "FN", "PENDING"):
                raise ValueError("Unknown wake review")
            # A report of a missed wake is not a detection, even if a stale
            # review snapshot still says pending. Keep the original label's
            # priority so such a snapshot cannot erase a later user review.
            if row.get("outcome") == "missed_wake" or row["fields"].get("wakeEngine") == "manual_fn":
                row["review"]["label"] = "FN"
            ref = row.get("referenceId")
            if ref is not None and (not re.fullmatch("[0-9a-f]{24}", ref)
                                    or ref not in manifest["referenceIds"]
                                    or f"references/{ref}.json" not in members):
                raise ValueError("Missing or invalid enrollment reference")
            # Discard everything outside the fixed aggregate fields immediately.
            yield uid, (label != "PENDING", stamp), measurement(row)


def phrase(text):
    name = " ".join(text.lower().replace("-", " ").split())
    return name if name in PHRASES else "other"


def environment(review, floor):
    tag = review.get("environment")
    if tag in ENVIRONMENTS:
        return tag
    if floor is None:
        return "unknown"
    if floor < -55:
        return "floor < -55 dBFS"
    if floor < -40:
        return "-55 <= floor < -40 dBFS"
    return "floor >= -40 dBFS"


def measurement(row):
    fields, settings, review = row["fields"], row["settings"], row["review"]
    output = row.get("output")
    if output not in ("phone_speaker", "bluetooth", "other_or_mixed"):
        output = "unknown"
    mic = fields.get("wakeInput")
    if mic not in ("PHONE", "HEADSET", "OTHER"):
        mic = "unknown"
    playing = row["media"].get("playingAtWake")
    media = "playing" if playing is True else "paused" if playing is False else "unknown"
    signal = row.get("wakeSignal") or {}
    noise = number(signal.get("noiseFloorDbfs"))
    if noise is None:
        noise = number(fields.get("preWakeFloorDbfs"))
    mode = settings.get("personalVoiceEnabled")
    if row["inNote"] is True:
        mode = "in_note_bypass"
    elif mode is True:
        mode = "saved_only" if settings.get("requiresEnrolledWake") else "enhanced"
    else:
        mode = "off" if mode is False else "unknown"
    inline = fields.get("wakeEngine") == "inline_back" or fields.get("commandStage") == "inline_back"
    if review["label"] == "FN":
        name = phrase(review.get("intendedPhrase") or row["phrase"])
        if name == "other":
            name = "unknown"
    else:
        name = "inline Back" if inline else phrase(fields.get("wakeReferencePhrase") or row["phrase"])
    ref = row.get("referenceId")
    comparison = row.get("referenceComparison") or {}
    # Use the app's comparison against the enrolled phrase on the actual input.
    # This avoids reconstructing the speaker or matching a different microphone.
    comparable = (row["inNote"] is False and ref and comparison.get("referenceId") == ref
                  and comparison.get("status") == "available" and mic in ("PHONE", "HEADSET")
                  and comparison.get("input") == mic and name in PHRASES
                  and phrase(comparison.get("phraseId", "")) == name)
    command = review.get("command")
    distance = review.get("distanceRangeCm")
    if distance not in DISTANCES:
        distance = "UNKNOWN"
    return {
        "group": (output, mic, media, environment(review, noise), mode, name, distance, ref or ""),
        "label": review["label"],
        "command": command if command in COMMANDS else "UNKNOWN",
        "metrics": {"noiseFloorDbfs": noise, "snrEstimateDb": number(signal.get("snrEstimateDb")),
                    "wakeDbfs": number(fields.get("wakeDbfs")),
                    "commandPeakDbfs": number(fields.get("commandPeakDbfs"))},
        "reference": {k: number(comparison.get(k)) for k in DELTAS} if comparable else {},
        "limits": [v for v in comparison.get("limitations", []) if v in LIMITATIONS] if comparable else [],
        "simulation": simulation_input(row, inline),
    }


def simulation_input(row, inline):
    fields, settings = row["fields"], row["settings"]
    if row["review"]["label"] == "FN":
        return "manual_miss"
    if row["review"]["label"] == "PENDING":
        return "pending"
    if row["inNote"] is not False or inline or fields.get("wakeEngine") not in ENGINES:
        return "in_note_inline_or_unknown_engine"
    if (row.get("output") != "phone_speaker" or row.get("pocketBluetooth") is not False
            or fields.get("wakeInput") != "PHONE" or fields.get("phoneSpeakerSelected") is not True):
        return "unconfirmed_phone_speaker_or_input"
    level = number(fields.get("wakeDbfs"))
    if level is None or not -120 <= level <= 0:
        return "missing_or_invalid_wake_dbfs"
    if settings.get("filterSpeakerWakeLevel") is False:
        return (None, level)
    prior = number(settings.get("minimumSpeakerWakeDbfs"))
    if (settings.get("filterSpeakerWakeLevel") is not True or type(prior) is not int
            or not -60 <= prior <= -20 or level < prior):
        return "missing_or_inconsistent_gate"
    return (prior, level)


def medians(rows, field):
    columns = defaultdict(list)
    for row in rows:
        for key, value in row[field].items():
            if value is not None:
                columns[key].append(value)
    return {k: {"n": len(values), "median": round(statistics.median(values), 5)}
            for k, values in columns.items()}


def totals(rows):
    counts = Counter(r["label"] for r in rows)
    reviewed = counts["TP"] + counts["FP"]
    intended = counts["TP"] + counts["FN"]
    commands = Counter(r["command"] for r in rows if r["label"] != "FN")
    return {
        "events": len(rows), "detected": reviewed + counts["PENDING"], "FN": counts["FN"],
        "TP": counts["TP"], "FP": counts["FP"], "pending": counts["PENDING"],
        "reviewedPrecision": round(counts["TP"] / reviewed, 5) if reviewed else None,
        "reportedRecall": round(counts["TP"] / intended, 5) if intended else None,
        "commandReviews": {key: commands[key] for key in COMMANDS},
        "commandErrors": sum(commands[k] for k in ("WRONG", "MISSED", "UNINTENDED")),
    }


def simulate(rows, thresholds):
    eligible = defaultdict(list)
    excluded = Counter()
    for row in rows:
        data = row["simulation"]
        if isinstance(data, str):
            excluded[data] += 1
        else:
            current, level = data
            eligible[current].append((row["label"], level))
    groups = []
    for current, observations in eligible.items():
        labels = Counter(label for label, _ in observations)
        scenarios = []
        for threshold in sorted(set(thresholds)):
            if current is not None and threshold <= current:
                continue
            blocked = Counter(label for label, level in observations if level < threshold)
            scenarios.append({"minimumDbfs": threshold,
                              "tpLost": blocked["TP"], "fpBlocked": blocked["FP"],
                              "tpKept": labels["TP"] - blocked["TP"], "fpKept": labels["FP"] - blocked["FP"]})
        groups.append({"currentMinimumDbfs": current, "TP": labels["TP"], "FP": labels["FP"],
                       "stricterMinimums": scenarios})
    return {"excluded": dict(excluded), "byCurrentMinimum": groups}


def analyze(paths, thresholds=DEFAULTS):
    chosen = {}
    seen = 0
    for path in paths:
        for uid, priority, row in read_export(path):
            seen += 1
            if uid not in chosen or priority >= chosen[uid][0]:
                chosen[uid] = (priority, row)
    rows = [r for _, r in chosen.values()]
    cohorts = defaultdict(list)
    for row in rows:
        cohorts[row["group"]].append(row)
    references = {}
    groups = []
    for key, events in sorted(cohorts.items()):
        group = dict(zip(("output", "wakeInput", "playback", "environment", "personalMode", "phrase",
                          "distanceRangeCm"), key))
        group["enrollment"] = references.setdefault(key[-1], len(references) + 1) if key[-1] else None
        group.update(totals(events))
        for label in ("TP", "FP", "FN"):
            subset = [r for r in events if r["label"] == label]
            group[label + "Evidence"] = {
                "commandReviews": dict(Counter(r["command"] for r in subset)) if label != "FN" else {},
                "measurements": medians(subset, "metrics"),
                "vsEnrollment": medians(subset, "reference"),
                "limitations": dict(Counter(v for r in subset for v in r["limits"])),
            }
        if any(isinstance(r["simulation"], tuple) for r in events):
            group["speakerSimulation"] = simulate(events, thresholds)["byCurrentMinimum"]
        groups.append(group)
    return {
        "schema": "rider-wake-analysis/1",
        "duplicatesRemoved": seen - len(rows),
        "summary": totals(rows),
        "speakerSimulation": simulate(rows, thresholds),
        "groups": groups,
        "interpretation": [
            "The latest reviewed copy of each event wins by export time. Ties use the last input. Pending copies never erase a review.",
            "Detected includes TP, FP and pending. FN counts manually reported missed wakes only. Reviewed precision is TP/(TP+FP).",
            "Reported recall is TP/(TP+FN) when that denominator is positive. Self-report may be incomplete, especially in older exports. Zero reported misses does not establish perfect recall.",
            "Command errors count WRONG, MISSED and UNINTENDED ratings on detections. Missed commands are separate from missed wakes.",
            "Manual environments take precedence over descriptive noise bins. Playback and speech can raise the measured floor.",
            "Distance is the reviewed mouth-to-phone range in cm. IN_POCKET describes placement. Older logs use UNKNOWN.",
            "Enrollment numbers identify distinct snapshots in this report only. Deltas are event minus saved reference. Spectrum overlap is similarity.",
            "The simulation rejects observed wakeDbfs below each stricter minimum. A null current minimum means filtering was off.",
            "The simulation includes only eligible reviewed detections. Manual misses are excluded. Selection bias prevents estimating true recall, false alarms per hour or looser gates.",
            "Inspect counts and verify on new sessions before tuning. No setting is changed.",
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("exports", nargs="+", type=Path)
    parser.add_argument("--output", type=Path, help="Write JSON to a new file. Defaults to standard output.")
    parser.add_argument("--threshold", type=int, action="append", choices=range(-60, -19), metavar="DBFS",
                        help="Test a speaker minimum from -60 to -20 dBFS. Repeat for more. Default step is 5 dB.")
    args = parser.parse_args()
    try:
        report = analyze(args.exports, args.threshold or DEFAULTS)
        text = json.dumps(report, indent=2, allow_nan=False)
    except (OSError, ValueError, AttributeError, KeyError, TypeError, RuntimeError,
            OverflowError, zipfile.BadZipFile):
        parser.error("Cannot read the wake export. Check the original ZIP and its schema.")
    if args.output:
        try:
            with args.output.open("x", encoding="utf-8") as file:
                file.write(text + "\n")
        except OSError:
            parser.error("Choose a writable output path that does not already exist.")
    else:
        print(text)


if __name__ == "__main__":
    main()

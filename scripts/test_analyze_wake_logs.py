"""Integration checks with synthetic exports. Run python scripts/test_analyze_wake_logs.py."""
import json
import subprocess
import sys
import tempfile
import unittest
import uuid
import zipfile
from pathlib import Path
from unittest.mock import patch

if __package__:
    from . import analyze_wake_logs as tool
else:
    import analyze_wake_logs as tool


def event(label="TP", command="CORRECT", level=-42, **updates):
    return dict({
        "schema": tool.SCHEMA, "id": str(uuid.uuid4()), "timeUtcMs": 1,
        "phrase": "Hey Notes", "inNote": False, "pocketBluetooth": False,
        "output": "phone_speaker", "transcripts": [{"text": "PRIVATE"}],
        "media": {"playingAtWake": True, "title": "PRIVATE"},
        "fields": {"wakeDbfs": level, "wakeInput": "PHONE", "wakeEngine": "wake_native",
                   "phoneSpeakerSelected": True, "wakeReferencePhrase": "Hey Notes"},
        "settings": {"personalVoiceEnabled": True, "filterSpeakerWakeLevel": False},
        "review": {"label": label, "command": command, "expected": "PRIVATE"},
    }, **updates)


def miss(intended="", **updates):
    row = event("FN", "UNKNOWN", outcome="missed_wake", **updates)
    row["phrase"] = "Missed wake"
    row["fields"]["wakeEngine"] = "manual_fn"
    row["review"]["intendedPhrase"] = intended
    return row


class TestAnalysis(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def export(self, *rows, stamp=1, **overrides):
        path = self.root / (str(uuid.uuid4()) + ".zip")
        with zipfile.ZipFile(path, "w") as archive:
            index = []
            refs = {r["referenceId"] for r in rows if "referenceId" in r}
            for ref in refs:
                archive.writestr(f"references/{ref}.json", '{"takes":["PRIVATE"]}')
            for row in rows:
                name = f"events/{row['id']}/event.json"
                index.append({"id": row["id"], "path": name})
                archive.writestr(name, json.dumps(row))
            manifest = dict({"schema": tool.SCHEMA, "exportedUtcMs": stamp, "referenceIds": list(refs),
                             "events": index, "eventCount": len(rows)}, **overrides)
            archive.writestr("manifest.json", json.dumps(manifest))
            archive.writestr("optional.wav", b"PRIVATE")
        return path

    def test_latest_reviewed_copy_wins_in_any_file_order_and_pending_does_not_infer_fp(self):
        row = event()
        old = self.export(row, stamp=1)
        latest = self.export(event("FP", "UNINTENDED", id=row["id"]), stamp=5)
        pending = self.export(event("PENDING", "UNKNOWN", id=row["id"]), stamp=9)
        report = tool.analyze([latest, old, pending, old])
        self.assertEqual(report["duplicatesRemoved"], 3)
        self.assertEqual(report["summary"]["FP"], 1)
        self.assertEqual(report["summary"]["commandErrors"], 1)
        self.assertEqual(report["summary"]["reviewedPrecision"], 0)
        self.assertIsNone(tool.analyze([pending])["summary"]["reviewedPrecision"])

    def test_distance_groups_are_optional_and_limited_to_known_ranges(self):
        near, far, pocket, malformed = event(), miss("Hey Notes"), event(), event()
        for row, value in zip((near, far, pocket, malformed), ("CM_20_49", "CM_300_PLUS", "IN_POCKET", "PRIVATE")):
            row["review"]["distanceRangeCm"] = value
        report = tool.analyze([self.export(near, far, pocket, malformed, event())])
        groups = {g["distanceRangeCm"]: g for g in report["groups"]}
        self.assertEqual(set(groups), {"CM_20_49", "CM_300_PLUS", "IN_POCKET", "UNKNOWN"})
        self.assertEqual(groups["CM_300_PLUS"]["FN"], 1)
        self.assertEqual(groups["UNKNOWN"]["events"], 2)
        self.assertNotIn("PRIVATE", json.dumps(report))

    def test_incorrect_command_does_not_relabel_a_true_wake(self):
        archive = self.export(event("TP", "WRONG"), event("TP", "MISSED"),
                              event("FP", "NONE"), event("PENDING", "UNKNOWN"))
        result = tool.analyze([archive])
        self.assertEqual(result["summary"]["commandErrors"], 2)
        self.assertEqual(result["summary"]["reviewedPrecision"], 0.66667)
        self.assertEqual(result["groups"][0]["TPEvidence"]["commandReviews"], {"WRONG": 1, "MISSED": 1})
        self.assertEqual(result["speakerSimulation"]["excluded"], {"pending": 1})

    def test_manual_miss_counts_once_separate_from_wakes_and_command_errors(self):
        manual = miss("Hey Notes")
        manual["review"]["command"] = "MISSED"
        report = tool.analyze([self.export(event(), event("TP", "MISSED"), event("FP", "NONE"),
                                           event("PENDING", "UNKNOWN"), manual)])
        self.assertEqual(len(report["groups"]), 1)
        for data in (report["summary"], report["groups"][0]):
            self.assertEqual((data["events"], data["detected"], data["FN"]), (5, 4, 1))
            self.assertEqual((data["TP"], data["FP"], data["pending"]), (2, 1, 1))
            self.assertEqual(data["reviewedPrecision"], 0.66667)
            self.assertEqual(data["reportedRecall"], 0.66667)
            self.assertEqual(data["commandErrors"], 1)
            self.assertEqual(sum(data["commandReviews"].values()), 4)
        self.assertEqual(report["speakerSimulation"]["excluded"], {"manual_miss": 1, "pending": 1})
        self.assertEqual(report["groups"][0]["FNEvidence"]["commandReviews"], {})

    def test_miss_only_and_no_intended_attempts_have_distinct_denominators(self):
        reported = tool.analyze([self.export(miss())])
        self.assertEqual(reported["summary"]["reportedRecall"], 0)
        self.assertIsNone(reported["summary"]["reviewedPrecision"])
        self.assertEqual(reported["groups"][0]["phrase"], "unknown")
        self.assertNotIn("speakerSimulation", reported["groups"][0])
        self.assertEqual(reported["speakerSimulation"]["byCurrentMinimum"], [])
        detections = tool.analyze([self.export(event("FP"), event("PENDING"))])
        self.assertIsNone(detections["summary"]["reportedRecall"])
        self.assertEqual(detections["summary"]["reviewedPrecision"], 0)

    def test_miss_review_edits_win_without_exposing_private_text_or_mixing_conditions(self):
        row = miss("Hey Notes")
        initial = self.export(row, stamp=1)
        row["review"].update(intendedPhrase="Panda Notes", environment="CAR")
        edited = self.export(row, stamp=2)
        other = miss()
        other["phrase"] = "Rider Notes"
        other["fields"]["wakeInput"] = "HEADSET"
        result = tool.analyze([edited, initial, self.export(other, miss("PRIVATE"))])
        self.assertEqual(result["duplicatesRemoved"], 1)
        self.assertEqual(result["summary"]["FN"], 3)
        self.assertEqual({(g["phrase"], g["wakeInput"], g["environment"]) for g in result["groups"]},
                         {("panda notes", "PHONE", "CAR"), ("rider notes", "HEADSET", "unknown"),
                          ("unknown", "PHONE", "unknown")})
        self.assertNotIn("PRIVATE", json.dumps(result))

    def test_marked_miss_never_enters_threshold_simulation_even_with_numeric_level(self):
        stale = miss()
        stale["review"]["label"] = "PENDING"
        result = tool.analyze([self.export(stale, event("FN", level=-58),
                                           event("TP", level=-42), event("FP", level=-52))], [-45])
        self.assertEqual(result["summary"]["pending"], 0)
        self.assertEqual(result["summary"]["reportedRecall"], 0.33333)
        self.assertEqual(result["summary"]["reviewedPrecision"], 0.5)
        self.assertEqual(result["speakerSimulation"]["excluded"], {"manual_miss": 2})
        self.assertEqual(result["speakerSimulation"]["byCurrentMinimum"][0]["stricterMinimums"],
                         [{"minimumDbfs": -45, "tpLost": 0, "fpBlocked": 1, "tpKept": 1, "fpKept": 0}])

    def test_route_playback_environment_and_personal_modes_stay_separate(self):
        rows = [event(wakeSignal={"noiseFloorDbfs": -58}) for _ in range(7)]
        rows[1]["fields"]["wakeInput"] = "HEADSET"
        rows[2]["media"]["playingAtWake"] = False
        rows[3]["review"]["environment"] = "CAR"
        rows[4]["settings"]["requiresEnrolledWake"] = True
        rows[5]["inNote"] = True
        rows[6]["fields"]["wakeReferencePhrase"] = "Tik-Tik Notes"
        groups = tool.analyze([self.export(*rows)])["groups"]
        self.assertEqual(len(groups), 7)
        self.assertEqual({g["environment"] for g in groups}, {"CAR", "floor < -55 dBFS"})
        self.assertEqual({g["personalMode"] for g in groups}, {"enhanced", "saved_only", "in_note_bypass"})

    def test_only_actual_eligible_wake_levels_and_strictly_higher_thresholds(self):
        rows = [event("TP", level=-40), event("FP", level=-41), event("FP", level=-43)]
        for row in rows[:2]:
            row["settings"].update(filterSpeakerWakeLevel=True, minimumSpeakerWakeDbfs=-45)
        for kwargs in ({"inNote": True}, {"output": "bluetooth"}, {"output": "unknown"},
                       {"pocketBluetooth": True}, {"level": None}, {"level": True}):
            rows.append(event("FP", wakeSignal={"signalDbfs": -50}, **kwargs))
        for fields in ({"wakeEngine": "inline_back"}, {"phoneSpeakerSelected": False},
                       {"wakeInput": "HEADSET"}, {"commandStage": "inline_back"}):
            other = event("FP")
            other["fields"].update(fields)
            rows.append(other)
        report = tool.analyze([self.export(*rows)], [-46, -45, -40])
        results = report["speakerSimulation"]
        self.assertEqual(sum(results["excluded"].values()), 10)
        by_prior = {g["currentMinimumDbfs"]: g["stricterMinimums"] for g in results["byCurrentMinimum"]}
        self.assertEqual(by_prior[-45], [{"minimumDbfs": -40, "tpLost": 0, "fpBlocked": 1,
                                          "tpKept": 1, "fpKept": 0}])
        self.assertEqual(len(by_prior[None]), 3)

    def test_reference_comparison_preserves_sign_and_ignores_wrong_phrase_or_mic(self):
        ref = "a" * 24
        rows = [event(referenceId=ref) for _ in range(4)]
        for index, row in enumerate(rows):
            row["referenceComparison"] = {
                "referenceId": ref, "status": "available", "input": "PHONE",
                "phraseId": "hey notes", "rmsDeltaDb": -6 + 2 * index, "limitations": ["clipping"],
            }
        rows[2]["referenceComparison"]["input"] = "HEADSET"
        rows[3]["referenceComparison"]["phraseId"] = "rider notes"
        summary = tool.analyze([self.export(*rows)])["groups"][0]["TPEvidence"]
        self.assertEqual(summary["vsEnrollment"]["rmsDeltaDb"], {"n": 2, "median": -5})
        self.assertEqual(summary["limitations"], {"clipping": 2})

    def test_read_only_event_json_and_never_report_private_fields(self):
        row = event(phrase="PRIVATE", referenceId="f" * 24)
        row["fields"]["wakeReferencePhrase"] = "PRIVATE"
        path = self.export(row)
        names = []
        original = zipfile.ZipFile.open

        def observe(archive, name, *args, **kwargs):
            names.append(name)
            return original(archive, name, *args, **kwargs)

        with patch.object(zipfile.ZipFile, "open", observe):
            output = json.dumps(tool.analyze([path]))
        self.assertEqual(names, ["manifest.json", f"events/{row['id']}/event.json"])
        for sensitive in ("PRIVATE", row["id"], row["referenceId"]):
            self.assertNotIn(sensitive, output)

    def test_invalid_export_is_rejected(self):
        for kwargs in ({"schema": "unknown"}, {"eventCount": 2},
                       {"events": [{"id": str(uuid.uuid4()), "path": "../data.json"}]}):
            with self.assertRaises(ValueError):
                tool.analyze([self.export(event(), **kwargs)])

    def test_cli_writes_new_report_and_does_not_overwrite_source(self):
        output = self.root / "report.json"
        path = self.export(event())
        command = [sys.executable, tool.__file__, str(path), "--threshold", "-41", "--output"]
        subprocess.run(command + [str(output)], check=True)
        self.assertEqual(json.loads(output.read_text())["summary"]["events"], 1)
        before = path.read_bytes()
        result = subprocess.run(command + [str(path)], capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(before, path.read_bytes())


if __name__ == "__main__":
    unittest.main()

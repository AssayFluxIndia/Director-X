import unittest

from directorx_ai.protocol import (
    ProtocolError,
    decode_frame,
    encode_frame,
    validate_edit_proposal,
    validate_request,
)


class ProtocolTests(unittest.TestCase):
    def setUp(self):
        self.request = {
            "protocol_version": 1,
            "request_id": "req-1",
            "project_fingerprint": "project-hash",
            "timeline_duration_ms": 60_000,
            "intent": "Create a concise highlight edit",
            "clips": [
                {
                    "clip_id": "clip-a",
                    "media_asset_id": "asset-a",
                    "timeline_start_ms": 0,
                    "timeline_end_ms": 12_000,
                }
            ],
        }

    def test_round_trip_length_prefixed_frame(self):
        encoded = encode_frame(self.request)
        self.assertEqual(decode_frame(encoded), self.request)

    def test_rejects_trailing_frame_bytes(self):
        with self.assertRaises(ProtocolError):
            decode_frame(encode_frame(self.request) + b"x")

    def test_rejects_unknown_or_duplicate_clip_ids(self):
        duplicate = dict(self.request)
        duplicate["clips"] = self.request["clips"] * 2
        with self.assertRaises(ProtocolError):
            validate_request(duplicate)

    def test_rejects_invalid_timeline_range(self):
        invalid = dict(self.request)
        invalid["clips"] = [dict(self.request["clips"][0], timeline_end_ms=0)]
        with self.assertRaises(ProtocolError):
            validate_request(invalid)

    def test_rejects_boolean_version_and_unknown_request_fields(self):
        for invalid in (
            dict(self.request, protocol_version=True),
            dict(self.request, executable="do-not-run"),
        ):
            with self.assertRaises(ProtocolError):
                validate_request(invalid)

    def test_accepts_bounded_edit_proposal(self):
        proposal = {
            "protocol_version": 1,
            "request_id": "req-1",
            "operations": [
                {"kind": "move", "clip_id": "clip-a",
                 "timeline_start_ms": 1_000, "duration_ms": 5_000},
                {"kind": "set_speed", "clip_id": "clip-a", "speed": 1.25},
            ],
        }
        self.assertEqual(
            validate_edit_proposal(
                proposal, known_clip_ids={"clip-a"}, timeline_duration_ms=60_000
            ),
            proposal,
        )

    def test_rejects_unknown_clip_and_arbitrary_command(self):
        for operation in (
            {"kind": "move", "clip_id": "other",
             "timeline_start_ms": 0, "duration_ms": 1_000},
            {"kind": "shell", "clip_id": "clip-a", "command": "rm -rf"},
            {"kind": "move", "clip_id": "clip-a",
             "timeline_start_ms": 0, "duration_ms": 1_000, "command": "exec"},
        ):
            proposal = {"protocol_version": 1, "request_id": "req-1",
                        "operations": [operation]}
            with self.assertRaises(ProtocolError):
                validate_edit_proposal(
                    proposal, known_clip_ids={"clip-a"}, timeline_duration_ms=60_000
                )


if __name__ == "__main__":
    unittest.main()

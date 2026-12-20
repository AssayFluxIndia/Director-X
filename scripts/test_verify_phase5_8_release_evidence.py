import hashlib
import tempfile
import unittest
from pathlib import Path

from verify_phase5_8_release_evidence import validate_manifest


class ReleaseEvidenceTests(unittest.TestCase):
    def manifest_for(self, artifact: Path):
        digest = hashlib.sha256(artifact.read_bytes()).hexdigest()
        return {
            "schema_version": 1,
            "phases": {
                phase: {"accepted": True, "checks": [True, True]}
                for phase in ("5", "6", "7", "8")
            },
            "artifacts": [{"path": artifact.name, "sha256": digest}],
            "signing": {"certificate_sha256": "a" * 64},
            "sbom_verified": True,
            "license_reviewed": True,
            "source_provenance_verified": True,
        }

    def test_accepts_complete_evidence_and_verified_artifact(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            artifact = root / "app.aab"
            artifact.write_bytes(b"release candidate")
            self.assertEqual(validate_manifest(self.manifest_for(artifact), root), [])

    def test_rejects_unaccepted_phase_and_bad_checksum(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            artifact = root / "app.aab"
            artifact.write_bytes(b"release candidate")
            manifest = self.manifest_for(artifact)
            manifest["phases"]["7"]["accepted"] = False
            manifest["artifacts"][0]["sha256"] = "0" * 64
            errors = validate_manifest(manifest, root)
            self.assertTrue(any("phase 7" in error for error in errors))
            self.assertTrue(any("checksum mismatch" in error for error in errors))

    def test_rejects_path_traversal(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            artifact = root / "app.aab"
            artifact.write_bytes(b"release candidate")
            manifest = self.manifest_for(artifact)
            manifest["artifacts"][0] = {"path": "../outside", "sha256": "a" * 64}
            self.assertTrue(any("escapes evidence root" in error
                                for error in validate_manifest(manifest, root)))


if __name__ == "__main__":
    unittest.main()

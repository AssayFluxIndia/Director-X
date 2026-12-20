import base64
import hashlib
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_ffmpeg_promotion_provenance as provenance


class DirectorXNativeProvenanceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.aar = self.root / "ffmpeg-kit-next-9.0.2.aar"
        self.pom = self.root / "ffmpeg-kit-next-9.0.2.pom"
        self.aar.write_bytes(b"built-five-abi-aar")
        self.pom.write_bytes(b"<project><artifactId>ffmpeg-kit-next</artifactId><version>9.0.2</version></project>")
        self.run_id = "123456789"
        self.head = "a" * 40
        self.built_at = "2026-12-16T00:00:00Z"
        self.archive_digest = hashlib.sha256(b"pinned-complete-artifact-archive").hexdigest()
        self.archive_size = 2048
        self.lock = {
            "source": {
                "repository": "https://github.com/AssayFlux/Director-X",
                "buildRunId": self.run_id,
                "buildHeadSha": self.head,
                "buildWorkflow": provenance.WORKFLOW_PATH,
                "buildBranch": "fix/ffmpeg-native-provenance",
                "builtAt": self.built_at,
            },
            "artifact": {
                "buildRunId": self.run_id,
                "buildArtifactName": provenance.ARTIFACT_NAME,
                "promotionArtifactSha256": self.archive_digest,
                "promotionArtifactSize": self.archive_size,
            },
        }
        self.git_patch = patch.object(
            provenance.subprocess, "check_output", side_effect=self.fake_git_show
        )
        self.git_patch.start()

    def fake_git_show(self, command, cwd=None, stderr=None):
        revision_path = command[-1]
        _, relative = revision_path.split(":", 1)
        if relative == provenance.WORKFLOW_PATH:
            relative = provenance.RELEASE_WORKFLOW_PATH
        return (provenance.ROOT / relative).read_bytes()

    def tearDown(self):
        self.git_patch.stop()
        self.temp.cleanup()

    def api_responses(self):
        run = {
            "repository": {"full_name": "AssayFlux/Director-X"},
            "head_sha": self.head,
            "head_branch": "fix/ffmpeg-native-provenance",
            "path": provenance.WORKFLOW_PATH,
            "event": "workflow_dispatch",
            "created_at": self.built_at,
            "status": "completed",
            "conclusion": "success",
            "html_url": f"https://github.com/AssayFlux/Director-X/actions/runs/{self.run_id}",
        }
        artifacts = {"artifacts": [{
            "id": 77,
            "name": provenance.ARTIFACT_NAME,
            "expired": False,
            "size_in_bytes": self.archive_size,
            "digest": f"sha256:{self.archive_digest}",
            "archive_download_url": "https://example.invalid/native.zip",
        }]}
        return run, artifacts

    def fake_api(self, url, run, artifacts):
        if url.endswith(f"/actions/runs/{self.run_id}"):
            return run
        if url.endswith(f"/actions/runs/{self.run_id}/artifacts?per_page=100"):
            return artifacts
        relative = url.split("/contents/", 1)[1].split("?ref=", 1)[0]
        if relative == provenance.WORKFLOW_PATH:
            relative = provenance.RELEASE_WORKFLOW_PATH
        data = (provenance.ROOT / relative).read_bytes()
        return {"content": base64.b64encode(data).decode("ascii"), "encoding": "base64"}

    def test_successful_run_and_pinned_artifact_digest_pass(self):
        run, artifacts = self.api_responses()
        with patch.object(
            provenance, "github_json",
            side_effect=lambda url: self.fake_api(url, run, artifacts),
        ):
            evidence = provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)
        self.assertEqual(evidence["artifactId"], 77)
        self.assertEqual(evidence["headSha"], self.head)
        self.assertEqual(evidence["repository"], "AssayFlux/Director-X")

    def test_wrong_repository_fails(self):
        run, artifacts = self.api_responses()
        run["repository"]["full_name"] = "attacker/Director-X"
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "different repository"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_wrong_head_fails(self):
        run, artifacts = self.api_responses()
        run["head_sha"] = "b" * 40
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "head SHA"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_wrong_workflow_or_non_manual_event_fails(self):
        for key, value in (("path", ".github/workflows/other.yml"), ("event", "push")):
            run, artifacts = self.api_responses()
            run[key] = value
            with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
                with self.assertRaises(SystemExit):
                    provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_wrong_run_timestamp_fails(self):
        run, artifacts = self.api_responses()
        run["created_at"] = "2026-12-15T00:00:00Z"
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "creation time"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_failed_run_fails(self):
        run, artifacts = self.api_responses()
        run["conclusion"] = "failure"
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "not completed successfully"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_missing_or_expired_artifact_fails(self):
        run, artifacts = self.api_responses()
        artifacts["artifacts"] = []
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "exactly one"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)
        run, artifacts = self.api_responses()
        artifacts["artifacts"][0]["expired"] = True
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "expired"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_artifact_digest_and_size_must_match_promotion_lock(self):
        for field, value, message in (
            ("digest", "sha256:" + "0" * 64, "digest does not match"),
            ("size_in_bytes", self.archive_size + 1, "size does not match"),
        ):
            run, artifacts = self.api_responses()
            artifacts["artifacts"][0][field] = value
            with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
                with self.assertRaisesRegex(SystemExit, message):
                    provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_missing_artifact_digest_fails_closed(self):
        run, artifacts = self.api_responses()
        artifacts["artifacts"][0]["digest"] = None
        with patch.object(provenance, "github_json", side_effect=lambda url: self.fake_api(url, run, artifacts)):
            with self.assertRaisesRegex(SystemExit, "digest is missing"):
                provenance.verify_directorx_run(self.lock, self.run_id, self.aar, self.pom)

    def test_production_signing_requires_native_evidence_when_workflow_exists(self):
        workflow_path = provenance.ROOT / ".github/workflows/google-play-aab-production.yml"
        if not workflow_path.is_file():
            # No production signing workflow is present in this checkout.
            # Keep native-runtime validation independent from a deleted release
            # workflow, while ensuring no alternative workflow signs an AAB.
            workflows = list((provenance.ROOT / ".github/workflows").glob("*.yml"))
            signing_workflows = [
                path for path in workflows
                if "Build signed release AAB" in path.read_text(encoding="utf-8")
            ]
            self.assertEqual([], signing_workflows)
            return
        workflow = workflow_path.read_text(encoding="utf-8")
        verify = workflow.index("Verify Director X FFmpeg promotion evidence")
        signing = workflow.index("Build signed release AAB and verify signing identity")
        self.assertLess(verify, signing)
        self.assertIn("--verify-directorx", workflow[verify:signing])
        self.assertIn("GH_TOKEN:", workflow[verify:signing])
        self.assertIn("NATIVE-BUILD-PROVENANCE.json", workflow)


if __name__ == "__main__":
    unittest.main()

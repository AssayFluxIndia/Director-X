package com.directorx.editor

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Locks the tracked-file set so cross-project artefacts can't sneak into git.
 *
 * Context: the working tree on contributor machines may contain leftover docs
 * from sibling projects (most notably HostShield's DNS/blocklist research). They
 * are correctly gitignored, but a contributor running `git add -A` without
 * looking could still slip them in. This test runs `git ls-files` and fails if
 * any tracked path matches the forbidden patterns.
 *
 * The test is a no-op when `git` is not on PATH (e.g. unusual CI environments)
 * so it never blocks builds for the wrong reason.
 */
class TrackedFilesAuditTest {

    @Test
    fun trackedFilesDoNotIncludeCrossProjectPollution() {
        val repoRoot = locateRepoRoot()
            ?: error(
                "Could not locate the repository root. The audit walks up from the " +
                    "test working directory looking for the .git folder; adjust this " +
                    "resolver if the repo layout moves."
            )
        val tracked = gitLsFiles(repoRoot) ?: run {
            assumeTrue("git command unavailable; skipping tracked-files audit", false)
            return
        }

        val offenders = tracked.filter { path ->
            FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        }

        assertTrue(
            "Tracked files include cross-project pollution. The following paths " +
                "must not be committed to Director X — they belong to a sibling project " +
                "(HostShield) and are blocked by .gitignore for that reason. Either " +
                "delete the file from the working tree or run `git rm --cached <path>`. " +
                "Offenders: $offenders",
            offenders.isEmpty()
        )
    }

    /**
     * Sanity check: the public local-build/release contract files must remain
     * tracked. Planning/research markdown remains local-only; the README,
     * release-contract documents, approved public engineering audit reports, and
     * explicitly approved Upgrade 2/3 delivery records are the tracked Markdown groups.
     */
    @Test
    fun requiredPublicFilesRemainTracked() {
        val repoRoot = locateRepoRoot() ?: return
        val tracked = gitLsFiles(repoRoot)?.toSet() ?: run {
            assumeTrue("git command unavailable; skipping tracked-docs audit", false)
            return
        }

        val missing = REQUIRED_TRACKED.filterNot { it in tracked }
        assertTrue(
            "Required public files must stay tracked. Missing: $missing",
            missing.isEmpty()
        )
    }

    @Test
    fun markdownDocsStayLocalExceptReadme() {
        val repoRoot = locateRepoRoot() ?: return
        val tracked = gitLsFiles(repoRoot) ?: run {
            assumeTrue("git command unavailable; skipping tracked-markdown audit", false)
            return
        }

        // The privacy policy and Data safety worksheet are part of the public
        // release contract: the Play listing's privacy URL points at the tracked
        // GitHub blob, so they must not be swept up by the local-only *.md rule.
        val releaseContractMarkdown = setOf(
            "agents.md",
            "README.md",
            "ACKNOWLEDGMENTS.md",
            "docs/README.md",
            "docs/CURRENT_STATUS.md",
            "docs/AI_MODEL_NOTICES.md",
            "docs/ANDROID_UPLOAD_SIGNING_KEY_RECORD.md",
            "docs/FIREBASE_BACKEND_SETUP.md",
            "docs/GOOGLE_PLAY_BILLING_IMPLEMENTATION.md",
            "docs/GOOGLE_PLAY_RELEASE_MASTER_CHECKLIST.md",
            "docs/LICENSING_STATUS.md",
            "docs/PLAY_STORE_AAB_RELEASE.md",
            "docs/SECRET_CODE_ADMIN_GUIDE.md",
            "docs/ffmpeg-native-promotion.md",
            "docs/appearance-customization-phase-0-audit.md",
            "docs/appearance-customization-phase-1.md",
            "docs/appearance-customization-phase-2.md",
            "docs/appearance-customization-phase-3.md",
            "docs/appearance-customization-phase-4.md",
            "docs/appearance-customization-phase-5.md",
            "docs/appearance-customization-stage-6.md",
            "docs/models.md",
            "docs/architecture/DIRECTOR-X-MULTI-LANGUAGE-ARCHITECTURE.md",
            "docs/architecture/IMPLEMENTATION-ROADMAP.md",
            "docs/native-media/PHASE-1-ARCHITECTURE.md",
            "docs/native-media/PHASE-2-NATIVE-BUILD.md",
            "docs/native-media/PHASE-3-NATIVE-OPERATIONS.md",
            "docs/play-data-safety.md",
            "docs/privacy-policy.md",
        )
        val trackedPrivateMarkdown = tracked.filter { path ->
            path.endsWith(".md") && path !in releaseContractMarkdown
        }

        assertTrue(
            "Only public release-contract markdown may be tracked; private planning docs " +
                "must stay local-only. Tracked private markdown: $trackedPrivateMarkdown",
            trackedPrivateMarkdown.isEmpty()
        )
    }

    @Test
    fun githubAutomationFilesStayUntracked() {
        val repoRoot = locateRepoRoot() ?: return
        val tracked = gitLsFiles(repoRoot) ?: run {
            assumeTrue("git command unavailable; skipping GitHub automation audit", false)
            return
        }

        val offenders = tracked.filter { path ->
            path !in APPROVED_AUTOMATION_FILES &&
                (FORBIDDEN_AUTOMATION_PREFIXES.any { path.startsWith(it) } ||
                    path in FORBIDDEN_AUTOMATION_FILES)
        }

        assertTrue(
            "Director X only tracks approved local CI automation. Unapproved GitHub workflow, " +
                "Dependabot, and Renovate files must not be tracked. Offenders: $offenders",
            offenders.isEmpty()
        )
    }

    @Test
    fun applicationSourcesDoNotUseGlobalScope() {
        val repoRoot = locateRepoRoot() ?: return
        val sourceRoot = File(repoRoot, "app/src/main/java")
        val offenders = sourceRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readText().contains("GlobalScope") }
            .map { file -> file.relativeTo(repoRoot).invariantSeparatorsPath }
            .toList()

        assertTrue(
            "Application source must use lifecycle-owned CoroutineScope instances " +
                "instead of GlobalScope. Offenders: $offenders",
            offenders.isEmpty()
        )
    }

    private fun gitLsFiles(repoRoot: File): List<String>? {
        return try {
            val process = ProcessBuilder("git", "ls-files")
                .directory(repoRoot)
                .redirectErrorStream(false)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readLines() }
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                null
            } else if (process.exitValue() != 0) {
                null
            } else {
                output.filter { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun locateRepoRoot(): File? {
        val userDir = System.getProperty("user.dir") ?: return null
        var dir: File? = File(userDir).absoluteFile
        repeat(6) {
            val current = dir ?: return null
            if (File(current, ".git").exists()) return current
            dir = current.parentFile
        }
        return null
    }

    companion object {
        private val FORBIDDEN_PREFIXES = listOf(
            "HostShield",
            "research/",
        )

        private val FORBIDDEN_AUTOMATION_PREFIXES = listOf(
            ".github/workflows/",
        )

        private val FORBIDDEN_AUTOMATION_FILES = setOf(
            ".github/dependabot.yml",
            "renovate.json",
        )

        private val APPROVED_AUTOMATION_FILES = setOf(
            ".github/workflows/ci.yml",
            ".github/workflows/ffmpeg-native-build-9.0.2.yml",
            ".github/workflows/android-jvm-unit-tests.yml",
            ".github/workflows/android-lint.yml",
            ".github/workflows/backend-functions.yml",
            ".github/workflows/deep-code-audit.yml",
            ".github/workflows/ffmpeg-native-build-9.0.2.yml",
            ".github/workflows/firebase-rules.yml",
            ".github/workflows/google-play-aab-production.yml",
            ".github/workflows/qa-apk-api-35.yml",
            ".github/workflows/qa-apk-api-36.yml",
            ".github/workflows/qa-apk-api-37-pixel-6.yml",
            ".github/workflows/qa-apk-package.yml",
            ".github/workflows/static-supply-chain.yml",
        )

        private val REQUIRED_TRACKED = listOf(
            "README.md",
            "LICENSE",
            "docs/privacy-policy.md",
            "docs/play-data-safety.md",
            "app/build.gradle.kts",
            "app/src/main/AndroidManifest.xml",
            "gradle/libs.versions.toml",
        )
    }
}

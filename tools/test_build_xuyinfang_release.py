#!/usr/bin/env python3
"""Verify release source selection without a remote Git connection."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import build_xuyinfang_release as release


class ReleaseSourceTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo = Path(temp.name).resolve()
        self.git_env = {**os.environ, "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull}
        self.git("init", "-b", "main")
        self.git("config", "user.name", "Release source test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("remote", "add", "origin", release.ORIGIN)
        self.source_file = self.repo / "source.txt"
        self.source_file.write_text("published source\n")
        self.git("add", "source.txt")
        self.git("commit", "-m", "published")
        self.published_sha = self.git("rev-parse", "HEAD").strip()
        self.git("update-ref", "refs/remotes/origin/main", self.published_sha)
        self.source_file.write_text("approved local source\n")
        self.git("commit", "-am", "approve local source")
        self.local_sha = self.git("rev-parse", "HEAD").strip()

    def git(self, *args):
        self.assertNotIn(args[0], {"ls-remote", "fetch", "pull", "push"})
        return subprocess.run(["git", *args], cwd=self.repo, env=self.git_env,
                              capture_output=True, text=True, check=True).stdout

    def check_source(self, sha):
        with patch.multiple(release, ROOT=self.repo, SOURCE=self.repo, git=self.git), \
             patch.object(sys, "argv", ["build_xuyinfang_release.py", "--commit", sha, "--source-only"]):
            return release.main()

    def test_accepts_local_commit_ahead_of_origin_main(self):
        self.assertNotEqual(self.local_sha, self.git("rev-parse", "origin/main").strip())
        self.assertEqual(self.check_source(self.local_sha), 0)

    def test_rejects_an_unapproved_head(self):
        with self.assertRaisesRegex(SystemExit, "at the approved commit"):
            self.check_source(self.published_sha)

    def test_rejects_uncommitted_changes(self):
        self.source_file.write_text("unreviewed changes\n")
        with self.assertRaisesRegex(SystemExit, "contains changes"):
            self.check_source(self.local_sha)


if __name__ == "__main__":
    unittest.main()

# SPDX-License-Identifier: Apache-2.0
"""The Java release version gate checks the root POM without Maven."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


CHECK = Path(__file__).with_name("check_release_version.py").resolve()


class ReleaseVersion(unittest.TestCase):
    def check_version(self, body, expected="1.2.3"):
        pom = '<project xmlns="http://maven.apache.org/POM/4.0.0">' + body + "</project>"
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "pom.xml"
            path.write_text(pom, encoding="utf-8")
            # No Maven or other commands on PATH, as in a checkout with only Python available.
            return subprocess.run(
                [sys.executable, CHECK, "pom.xml", expected], cwd=tmp,
                env={**os.environ, "PATH": ""}, capture_output=True, text=True,
            )

    def test_reads_only_the_direct_project_version_without_maven(self):
        result = self.check_version(
            "<parent><version>9.9.9</version></parent>"
            "<version>1.2.3</version>"
            "<dependencies><dependency><version>4.5.6</version></dependency></dependencies>"
        )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_names_both_versions_on_mismatch(self):
        result = self.check_version("<version>4.5.6</version>")
        self.assertEqual(result.returncode, 1)
        self.assertIn("pom.xml has version 4.5.6, the tag says 1.2.3", result.stderr)

    def test_requires_one_literal_project_version(self):
        for body in (
            "<parent><version>1.2.3</version></parent>",
            "<version/>",
            "<version>${revision}</version>",
            "<version>1.2.3</version><version>4.5.6</version>",
        ):
            with self.subTest(body=body):
                result = self.check_version(body)
                self.assertEqual(result.returncode, 1)
                self.assertIn("pom.xml must declare one literal project version", result.stderr)

    def test_names_malformed_pom(self):
        result = self.check_version("<version>1.2.3")
        self.assertEqual(result.returncode, 1)
        self.assertIn("cannot read pom.xml", result.stderr)

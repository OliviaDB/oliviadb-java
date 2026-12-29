#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Unit tests for tools/CheckApiDocs.java."""

from __future__ import annotations

import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
CHECKER = ROOT / "tools" / "CheckApiDocs.java"


class CheckApiDocsTest(unittest.TestCase):
    def _run(self, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["java", str(CHECKER), *args],
            capture_output=True,
            text=True,
            check=False,
        )

    def test_missing_javadoc_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = pathlib.Path(tmp) / "Demo.java"
            p.write_text(
                "public class Demo {\n"
                "    public int bare() { return 1; }\n"
                "}\n",
                encoding="utf-8",
            )
            r = self._run("--root", tmp)
            self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
            self.assertIn("missing javadoc: Demo.java:1: Demo", r.stdout)
            self.assertIn("missing javadoc: Demo.java:2: Demo.bare", r.stdout)

    def test_documented_hidden_and_override_pass(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = pathlib.Path(tmp) / "Good.java"
            p.write_text(
                "/** A documented type. */\n"
                "public class Good {\n"
                "    /** Return one.\n"
                "     * {@snippet :\n"
                "     * int x = 1 + 2;\n"
                "     * System.out.println(x);\n"
                "     * }\n"
                "     */\n"
                "    public int one() { return 1; }\n"
                "    /**\n"
                "     * Internal helper.\n"
                "     * @hidden\n"
                "     */\n"
                "    public void helper() {}\n"
                "    @Override\n"
                "    public String toString() { return \"Good\"; }\n"
                "}\n",
                encoding="utf-8",
            )
            r = self._run("--root", tmp, "--stats", "--compile-examples", "")
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn("0 missing", r.stdout)
            self.assertIn("1 hidden", r.stdout)
            self.assertIn("1 examples, 0 example errors", r.stdout)

    def test_broken_example_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = pathlib.Path(tmp) / "BadEx.java"
            p.write_text(
                "/**\n"
                " * Broken snippet.\n"
                " * {@snippet :\n"
                " * int x = \"not an int\";\n"
                " * }\n"
                " */\n"
                "public class BadEx {}\n",
                encoding="utf-8",
            )
            r = self._run("--root", tmp, "--compile-examples", "")
            self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
            self.assertIn("example error: BadEx.java", r.stdout)


if __name__ == "__main__":
    unittest.main()

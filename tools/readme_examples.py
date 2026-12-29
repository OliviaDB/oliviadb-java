#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Run the first example of each adapter README as written, after its own dependency
(OliviaDB/oliviadb#1187).

    . tools/test-server.sh && python3 tools/readme_examples.py [adapter ...]

For each adapter a new Maven project gets exactly the dependency of the README's first XML block
(in the version of this checkout, installed into the local repository first), then the README's
first Java block is compiled and run. The only changes are the server's address, and the CA file
is put where the block names it. Exit status: the number of adapters that failed.
"""

import argparse
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
ADAPTERS = sorted(p.parent.name for p in ROOT.glob("adapters/*/README.md"))
EXEC = "org.codehaus.mojo:exec-maven-plugin:3.5.0:java"

POM = """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId>
  <artifactId>example</artifactId>
  <version>1</version>
  <properties>
    <maven.compiler.release>21</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    {dependency}
  </dependencies>
</project>
"""


def first_block(text: str, language: str) -> str:
    found = re.search(rf"^```{language}\n(.*?)^```", text, re.M | re.S)
    if not found:
        raise SystemExit(f"no ```{language} block")
    return found[1]


def run_one(name: str, work: pathlib.Path, version: str) -> bool:
    readme = (ROOT / "adapters" / name / "README.md").read_text()
    dependency = re.sub(r"<version>.*?</version>", f"<version>{version}</version>", first_block(readme, "xml"))
    example = first_block(readme, "java").replace("https://localhost:8443", os.environ["OLIVIADB_SERVER_URL"])
    source = work / "src" / "main" / "java"
    source.mkdir(parents=True)
    (source / "Example.java").write_text(example)
    (work / "pom.xml").write_text(POM.format(dependency=dependency))
    shutil.copy(os.environ["OLIVIADB_CA_FILE"], work / "oliviadb-ca.pem")
    if subprocess.run(["mvn", "-B", "-q", "install", "-Dmaven.test.skip=true"], cwd=ROOT / "adapters" / name).returncode:
        return False
    run = ["mvn", "-B", "-q", "compile", EXEC, "-Dexec.mainClass=Example"]
    try:
        return subprocess.run(run, cwd=work, timeout=600).returncode == 0
    except subprocess.TimeoutExpired:
        print(f"{name}: the example did not end within 600 s")
        return False


def main() -> int:
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("adapter", nargs="*")
    opts = args.parse_args()
    found = re.search(r"<version>([^<]+)</version>", (ROOT / "pom.xml").read_text())
    assert found
    if subprocess.run(["mvn", "-B", "-q", "install", "-Dmaven.test.skip=true"], cwd=ROOT).returncode:
        return 1
    failed = []
    for name in opts.adapter or ADAPTERS:
        print(f"== {name}", flush=True)
        work = pathlib.Path(tempfile.mkdtemp(prefix=f"readme-{name}-"))
        ok = run_one(name, work, found[1])
        print(f"== {name}: {'ran' if ok else 'FAILED'}", flush=True)
        if not ok:
            failed.append(name)
        shutil.rmtree(work, ignore_errors=True)
    print(f"ran {len(opts.adapter or ADAPTERS) - len(failed)}, failed {len(failed)}: {' '.join(failed)}")
    return len(failed)


if __name__ == "__main__":
    sys.exit(main())

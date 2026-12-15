#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Fail when a module of the root pom <modules> is neither deployed by release.yml nor marked unpublished.

A module is deployed when release.yml runs `mvn ... -f <dir>/pom.xml ... deploy` for it, or lists its
artifactId in a `-pl` list of a deploy of the aggregator pom in its parent directory. A module that is
not published says so with `<!-- not-published -->` as a comment line in its pom (a module that is a
parent of published ones, for example).
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

NS = "{http://maven.apache.org/POM/4.0.0}"
root = Path(__file__).resolve().parent.parent
release = (root / ".github/workflows/release.yml").read_text()
joined = re.sub(r"\\\n\s*", " ", release)
deploys = re.findall(r"^\s*mvn .*\bdeploy\b.*$", joined, re.M)
bad = []


def modules(pom):
    return [m.text.strip() for m in ET.parse(pom).getroot().iter(NS + "module")]


def deployed(directory, artifact):
    for line in deploys:
        f = re.search(r"-f (\S+)/pom\.xml", line)
        if not f:
            continue
        if f.group(1) == directory:
            pl = re.search(r"-pl (\S+)", line)
            if not pl or artifact in pl.group(1).split(","):
                return True
        elif directory.startswith(f.group(1) + "/"):
            pl = re.search(r"-pl (\S+)", line)
            if pl and artifact in pl.group(1).split(","):
                return True
    return False


def check(directory):
    pom = root / directory / "pom.xml"
    for m in modules(pom):
        d = f"{directory}/{m}" if directory != "." else m
        sub = root / d / "pom.xml"
        if "<!-- not-published -->" in sub.read_text():
            continue
        aggregator = bool(modules(sub))
        artifact = ET.parse(sub).getroot().find(NS + "artifactId").text
        if aggregator:
            check(d)
        elif not deployed(d.rsplit("/", 1)[0] if "/" in d else d, artifact) and not deployed(d, artifact):
            bad.append(d)


check(".")
if bad:
    sys.exit("modules neither deployed by release.yml nor marked <!-- not-published -->: " + ", ".join(bad))
print("every module is deployed or marked not-published")

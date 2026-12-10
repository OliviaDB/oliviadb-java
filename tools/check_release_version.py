# SPDX-License-Identifier: Apache-2.0
"""Check the literal project version before Maven resolves the build.

This repository declares it in the root POM's project/version element
(Maven POM Reference, "Maven Coordinates": https://maven.apache.org/pom.html#Maven_Coordinates).
"""

import argparse
import sys
import xml.etree.ElementTree as ET


POM_NS = "{http://maven.apache.org/POM/4.0.0}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pom")
    parser.add_argument("version", help="release tag without the leading v")
    args = parser.parse_args()

    try:
        project = ET.parse(args.pom).getroot()
    except (OSError, ET.ParseError) as error:
        sys.exit(f"cannot read {args.pom}: {error}")
    if project.tag != POM_NS + "project":
        sys.exit(f"{args.pom} is not a Maven project POM")

    versions = project.findall(POM_NS + "version")
    have = (versions[0].text or "").strip() if len(versions) == 1 and not len(versions[0]) else ""
    if not have or "${" in have:
        sys.exit(f"{args.pom} must declare one literal project version")
    if have != args.version:
        sys.exit(f"{args.pom} has version {have}, the tag says {args.version}")
    print(f"{args.pom} version matches the tag: {have}")


if __name__ == "__main__":
    main()

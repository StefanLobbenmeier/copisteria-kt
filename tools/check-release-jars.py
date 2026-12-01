#!/usr/bin/env python3
"""Verify that the Maven publication archives contain no PDFs or key material."""

import re
import sys
from pathlib import Path, PurePosixPath
from zipfile import ZipFile


KEY_BLOCK = re.compile(rb"-----BEGIN (?:[A-Z0-9 ]*\b(?:PRIVATE|PUBLIC) KEY(?: BLOCK)?|CERTIFICATE|PGP SECRET KEY BLOCK)-----")
SSH_PUBLIC = re.compile(rb"(?m)^(?:ssh-(?:rsa|ed25519|dss)|ecdsa-sha2-\S+) [A-Za-z0-9+/=]{32,}")
FORBIDDEN_SUFFIXES = {".pdf", ".key", ".pem", ".pub", ".p8", ".p12", ".pfx", ".jks", ".keystore", ".gpg", ".pgp", ".asc"}
ARCHIVE_SUFFIXES = {".jar", ".zip", ".tar", ".gz", ".xz", ".7z", ".rar"}
KEY_NAMES = {"id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "secring", "pubring"}


def main(directory, version):
    for classifier in ("", "-sources", "-javadoc"):
        jar = directory / f"copisteria-kt-{version}{classifier}.jar"
        with ZipFile(jar) as archive:
            for entry in archive.infolist():
                if entry.is_dir():
                    continue
                path = PurePosixPath(entry.filename.lower())
                data = archive.read(entry)
                if (
                    path.suffix in FORBIDDEN_SUFFIXES
                    or path.name in KEY_NAMES
                    or path.suffix in ARCHIVE_SUFFIXES
                    or data.startswith(b"PK\x03\x04")
                    or re.search(rb"%PDF-[0-9]\.[0-9]", data[:1024])
                    or KEY_BLOCK.search(data)
                    or SSH_PUBLIC.search(data)
                ):
                    raise SystemExit(f"Forbidden PDF or key material in {jar.name}: {entry.filename}")
        print(f"Checked {jar.name}")


if __name__ == "__main__":
    main(Path(sys.argv[1]), sys.argv[2])

#!/usr/bin/env python3
"""Checks a built app for the texts of the link features (PLAN.md A12, "Store builds without fetching from links").

Usage: python3 -I tools/store-scan.py --absent|--present PATH...

  --absent   a store build: none of the link features' texts may be in it (exit 1 if one is)
  --present  a build outside the stores: the main ones must be there (exit 1 if one is missing), which shows the
             scan finds them where they are
  PATH       an .apk / .aab / .ipa (or any zip), an .app bundle or folder, or a single file (a binary)

The texts are every string of shared/src/linkTexts/full/.../LinkTexts.kt (the link features' texts, 10 characters or
more) plus a few the Swift and Compose code spells out. Each is searched as UTF-8 (Swift, dex, resources) and as
UTF-16LE (Kotlin/Native keeps its string literals so), in every file of the build, including inside archives.
"""
import os
import re
import sys
import zipfile

APP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LINK_TEXTS = os.path.join(APP_ROOT, "shared/src/linkTexts/full/kotlin/io/siggi/togethertunes/shared/viewmodel/LinkTexts.kt")

# The ones the plan names: a build outside the stores must have them (--present).
MAIN = ["Add from link", "Search online", "Request Link", "From a link", "Open in browser"]
# Texts outside LinkTexts that only the link features use.
EXTRA = ["online video service", "Online video service"]


def phrases():
    src = open(LINK_TEXTS, encoding="utf-8").read()
    found = []
    for lit in re.findall(r'"((?:[^"\\]|\\.)*)"', src):
        lit = lit.replace('\\"', '"')
        if len(lit) >= 10:
            found.append(lit)
    out = []
    for p in MAIN + found + EXTRA:
        if p not in out:
            out.append(p)
    return out


def needles(p):
    return [p.encode("utf-8"), p.encode("utf-16-le")]


def blobs(path):
    """(name, bytes) of every file in [path], opening zips (an .ipa, .apk, .aab and nested jars) as folders."""
    if os.path.isdir(path):
        for root, _dirs, files in os.walk(path):
            for f in files:
                full = os.path.join(root, f)
                if os.path.islink(full):
                    continue
                yield from file_blobs(full, os.path.relpath(full, path))
    else:
        yield from file_blobs(path, os.path.basename(path))


def file_blobs(full, name):
    with open(full, "rb") as fh:
        data = fh.read()
    yield from data_blobs(data, name)


def data_blobs(data, name):
    if data[:4] == b"PK\x03\x04":
        import io
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for info in z.infolist():
                    if info.is_dir():
                        continue
                    yield from data_blobs(z.read(info), name + "!" + info.filename)
            return
        except zipfile.BadZipFile:
            pass
    yield name, data


def main(argv):
    if len(argv) < 2 or argv[0] not in ("--absent", "--present"):
        print(__doc__.strip(), file=sys.stderr)
        return 2
    mode, paths = argv[0], argv[1:]
    texts = phrases() if mode == "--absent" else MAIN
    hits = {p: [] for p in texts}
    files = 0
    for path in paths:
        if not os.path.exists(path):
            print(f"store-scan: {path} doesn't exist", file=sys.stderr)
            return 2
        for name, data in blobs(path):
            files += 1
            for p in texts:
                if any(n in data for n in needles(p)):
                    hits[p].append(name)
    bad = False
    for p in texts:
        if mode == "--absent" and hits[p]:
            bad = True
            print(f"FOUND   {p!r} in " + ", ".join(sorted(set(hits[p]))[:5]))
        elif mode == "--present" and not hits[p]:
            bad = True
            print(f"MISSING {p!r}")
    verdict = "FAIL" if bad else "ok"
    what = "none of" if mode == "--absent" else "all of"
    print(f"store-scan: {verdict}: {what} {len(texts)} link texts expected in {files} files of " + ", ".join(paths))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

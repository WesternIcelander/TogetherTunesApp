#!/usr/bin/env python3
"""Checks a built app for any trace of the link features (PLAN.md A12, "Store builds with no trace of the link features").

Usage: python3 -I tools/store-scan.py --absent|--present [--list] PATH...

  --absent   a store build: nothing of the link features may be in it (exit 1 if anything is)
  --present  a build outside the stores: the main texts and names must be there (exit 1 if one is missing), which
             shows the scan finds them where they are
  --list     print every needle and exit
  PATH       an .apk / .aab / .ipa (or any zip), an .app bundle or folder, or a single file (a binary)

The needles (case-insensitive, each as UTF-8 and as UTF-16LE, in every file of the build including the framework,
Assets.car, plists, dex, resources, .so files and nested archives):
  - the service names of build-logic/.../uistrings/ServiceNames.kt and the service's short forms (`youtu`, `yt-`,
    `ytsucks`); the whole-word names only as whole words;
  - the server paths only the link features call;
  - every identifier declared in shared's and ui-compose's src/linkFeatures/full/ (classes, objects, interfaces,
    functions, properties, enum entries), except those common code or the store copies also declare (they are
    neutral by construction) and the few in ALLOWED below;
  - the link features' texts (shared/src/linkFeatures/full/.../LinkTexts.kt and the other string literals of the full
    source sets, 10 characters or more).
"""
import io
import os
import re
import sys
import zipfile

APP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SERVICE_NAMES = os.path.join(APP_ROOT, "build-logic/src/main/kotlin/io/siggi/togethertunes/buildlogic/uistrings/ServiceNames.kt")
FULL = [os.path.join(APP_ROOT, m, "src/linkFeatures/full/kotlin") for m in ("shared", "ui-compose")]
SWIFT_FULL = os.path.join(APP_ROOT, "apple/project.yml")
NEUTRAL = [os.path.join(APP_ROOT, m, "src", s) for m in ("shared", "ui-compose") for s in ("commonMain", "androidMain", "desktopMain",
           "appleMain", "iosMain", "macosMain", "linkFeatures/store")]

# Service names that aren't the link features': the app's own Discord status (PLAN.md A9) names Discord.
NOT_LINK_SERVICES = {"discord"}

# The service's short forms (PLAN.md A12).
SHORT_FORMS = ["youtu", "yt-", "ytsucks"]

# Server paths only the link features call.
PATHS = ["/api/imports", "/api/youtube", "/video-search", "youtube-service"]

# The test builds' update check (PLAN.md A12; -Ptogethertunes.testBuild=true, never in a store build).
TEST_BUILD = ["siggi.io/togethertunes"]

# Identifiers of the full source sets that are ordinary words other code uses too (in the libraries, the system
# frameworks or the server's JSON), so finding them says nothing:
ALLOWED = {
    "source",        # an item's `source` field: also UploadSource, MediaSource, AVFoundation and Compose name sources
    "label",         # ItemAction.label, a menu entry's label: every UI library has labels
    "status",        # VideoSearchState.status and others: every model has a status
    "error",         # the dialogs' errors
    "state",         # every view model's state
    "open",          # AddFromLinkViewModel.open: a common verb (files, sheets, sockets)
    "cancel",        # AddFromLinkViewModel.cancel: coroutines, dialogs
    "submit",        # a form's submit
    "search",        # OnlineResults.search: the library search too
    "clear",         # OnlineResults.clear: collections
    "close",         # every closeable
    "click",         # OnlineResults.click: the lists' clicks
    "rows",          # every list's rows
    "query",         # the search query
    "title",         # every item's title
    "detail",        # a row's detail line
    "thumbnail",     # image thumbnails (Coil, AVFoundation)
    "busy",          # a busy flag
    "notice",        # every view's notice
    "actions",       # every menu's actions
    "allowed",       # a common adjective
    "candidates",    # Kotlin's overload resolution and the lookup's album candidates
    "versions",      # library version strings
    "provider",      # Android's content providers, Apple's item providers
    "providers",
    "configured",
    "reachable",     # the server's reachability
    "updating",
    "result",        # every call's result
    "log",
    "url",
    "type",
    "kind",
    "items",
    "text",
    "value",
    "stage",
    "channel",       # coroutine channels
    "picking",       # a picker's state
    "online",        # the app's own online / offline availability (Availability.ONLINE)
    "fields",
    "formats",       # YoutubeLookupStage.FORMATS ("formats"): an English word the system frameworks use too
    "usable",        # ServiceBox's `usable`: an English word Android's framework strings use too
}

# Files that are third-party data, not code: OkHttp's list of public domain suffixes names every big site.
SKIPPED_FILES = ("PublicSuffixDatabase.list",)

# String literals of the full source sets that both builds have for other reasons:
ALLOWED_STRINGS = (
    "application",   # the media type ("application/x-ndjson"): every HTTP client names it
    "classify.",     # the media type question's identifiers: uploads ask it too
)


def strings_of(path):
    src = open(path, encoding="utf-8").read()
    return [m.replace('\\"', '"') for m in re.findall(r'"((?:[^"\\\n]|\\.)*)"', src)]


def kotlin_files(dirs):
    for d in dirs:
        if not os.path.isdir(d):
            continue
        for root, _dirs, files in os.walk(d):
            for f in files:
                if f.endswith(".kt"):
                    yield os.path.join(root, f)


def code(path):
    text = open(path, encoding="utf-8").read()
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(line.split("//")[0] for line in text.split("\n"))


DECL = re.compile(r"(?m)^\s{0,8}(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:private|internal|public|protected|override|data|sealed|enum|abstract|open|"
                  r"const|inline|suspend|fun|lateinit)\s+)*(?:class|object|interface|fun|val|var)\s+(?:<[^>]+>\s*)?(?:[\w.]+\.)?(\w+)")
CTOR_PARAM = re.compile(r"(?m)^\s{4,8}(?:override\s+)?(?:val|var)\s+(\w+)\s*:")
ENUM_ENTRY = re.compile(r"(?m)^\s{4}([A-Z][A-Z0-9_]+)\s*[,(]")


def declared(files):
    names = set()
    for f in files:
        c = code(f)
        names.update(DECL.findall(c))
        names.update(CTOR_PARAM.findall(c))
        if "enum class" in c:
            names.update(ENUM_ENTRY.findall(c))
    return names


SWIFT_APP = os.path.join(APP_ROOT, "apple/App")


def link_swift_files():
    """The Swift files the store builds leave out (project.yml's TT_LINK_FEATURE_FILES_YES)."""
    m = re.search(r'TT_LINK_FEATURE_FILES_YES:\s*"([^"]*)"', open(SWIFT_FULL, encoding="utf-8").read())
    return set(m.group(1).split()) if m else set()


def store_swift_code():
    """The code of the Swift files a store build compiles, without comments and `#if !APP_STORE` blocks."""
    excluded = link_swift_files()
    out = []
    for root, _dirs, files in os.walk(SWIFT_APP):
        for f in files:
            if not f.endswith(".swift") or f in excluded:
                continue
            text = code(os.path.join(root, f))
            kept, depth, skip = [], 0, None
            for line in text.split("\n"):
                t = line.strip()
                if t.startswith("#if"):
                    depth += 1
                    if skip is None and t.replace(" ", "") == "#if!APP_STORE":
                        skip = depth
                    continue
                if t.startswith("#else") and skip == depth:
                    skip = None
                    continue
                if t.startswith("#endif"):
                    if skip == depth:
                        skip = None
                    depth -= 1
                    continue
                if skip is None:
                    kept.append(line)
            out.append("\n".join(kept))
    return "\n".join(out)


def neutral_code():
    return "\n".join(code(f) for f in kotlin_files(NEUTRAL)) + "\n" + store_swift_code()


def neutral_words():
    """Every word the code of both builds uses (Kotlin common and store sources, the store build's Swift)."""
    return {w.lower() for w in re.findall(r"[A-Za-z_][A-Za-z0-9_]*", neutral_code())}


def neutral_strings():
    """Every string literal of the code both builds have."""
    return {m.lower() for m in re.findall(r'"((?:[^"\\\n]|\\.)*)"', neutral_code())}


def service_needles():
    src = open(SERVICE_NAMES, encoding="utf-8").read()
    anywhere = re.search(r"ANYWHERE = listOf\((.*?)\)", src, re.S).group(1)
    whole = re.search(r"WHOLE_WORD = listOf\((.*?)\)", src, re.S).group(1)
    out = [(n, False) for n in re.findall(r'"([^"]+)"', anywhere) if n.lower() not in NOT_LINK_SERVICES]
    out += [(n, True) for n in re.findall(r'"([^"]+)"', whole)]
    return out


def needles():
    """(needle, whole word) pairs for --absent."""
    out = service_needles() + [(s, False) for s in SHORT_FORMS] + [(p, False) for p in PATHS + TEST_BUILD]
    full_files = list(kotlin_files(FULL))
    neutral = {n.lower() for n in declared(kotlin_files(NEUTRAL))}
    used = neutral_words()
    for n in sorted(declared(full_files)):
        if n.lower() in neutral or n.lower() in used or n.lower() in ALLOWED or len(n) < 4:
            continue
        out.append((n, True))
    common_strings = neutral_strings()
    for f in full_files:
        for s in strings_of(f):
            low = s.lower()
            if len(s) < 10 or "$" in s or "\\" in s or low in common_strings or low in used or low.startswith(ALLOWED_STRINGS):
                continue
            out.append((s, False))
    seen, uniq = set(), []
    for n, w in out:
        if n.lower() not in seen:
            seen.add(n.lower())
            uniq.append((n, w))
    return uniq


# What a full build must have (--present).
MAIN = ["Add from link", "Search online", "Request Link", "From a link", "Open in browser", "AddFromLinkViewModel", "/api/imports/youtube"]


def blobs(path):
    """(name, bytes) of every file in [path], opening zips (an .ipa, .apk, .aab and nested jars) as folders."""
    if os.path.isdir(path):
        for root, _dirs, files in os.walk(path):
            for f in files:
                full = os.path.join(root, f)
                if os.path.islink(full):
                    continue
                with open(full, "rb") as fh:
                    yield from data_blobs(fh.read(), os.path.relpath(full, path))
    else:
        with open(path, "rb") as fh:
            yield from data_blobs(fh.read(), os.path.basename(path))


def dex_strings(data):
    """The string table of a .dex file (class, method and field names and every literal), one per line: compiled code
    is otherwise full of byte sequences that spell short words by chance."""
    import struct
    count, off = struct.unpack_from("<II", data, 0x38)
    out = []
    for i in range(count):
        p = struct.unpack_from("<I", data, off + 4 * i)[0]
        while data[p] & 0x80:  # the ULEB128 length
            p += 1
        p += 1
        end = data.index(b"\x00", p)
        out.append(data[p:end])
    return b"\n".join(out)


def data_blobs(data, name):
    if data[:4] == b"dex\n":
        yield name, dex_strings(data)
        return
    if data[:4] == b"PK\x03\x04":
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for info in z.infolist():
                    if not info.is_dir():
                        yield from data_blobs(z.read(info), name + "!" + info.filename)
            return
        except zipfile.BadZipFile:
            pass
    yield name, data


SPECIAL = {
    # "youtu" starting a word or a camelCase part ("youtube", "YouTube", "canYoutube"), not inside "layoutUtil".
    "youtu": [re.compile(rb"(?<![a-zA-Z])[yY][oO][uU][tT][uU]"), re.compile(rb"[a-z]You[tT]u"),
              re.compile(rb"(?<![a-zA-Z]\x00)[yY]\x00[oO]\x00[uU]\x00[tT]\x00[uU]\x00"), re.compile(rb"[a-z]\x00Y\x00o\x00u\x00[tT]\x00u\x00")],
    # "yt-" as in "yt-dlp", not a byte sequence of compiled code.
    "yt-": [re.compile(rb"(?<![a-z0-9])yt-[a-z]", re.I), re.compile(rb"(?<![a-z0-9]\x00)y\x00t\x00-\x00[a-z]\x00", re.I)],
}


def matcher(needle, whole):
    """A test of a lowercased blob: plain substring search (fast), whole words with a regex."""
    if needle in SPECIAL:
        pats = SPECIAL[needle]
        return lambda data, low: any(p.search(data) for p in pats)
    if not whole:
        subs = [needle.lower().encode(enc) for enc in ("utf-8", "utf-16-le")]
        return lambda data, low: any(b in low for b in subs)
    pats = []
    for enc in ("utf-8", "utf-16-le"):
        b = re.escape(needle.lower().encode(enc))
        # A whole word in text: the bytes around it are text too (a string's start or end, a space, punctuation), not
        # a letter, and not machine code that spells the word by chance (x86's push r12, push rbx is "ATS").
        if enc == "utf-8":
            b = rb"(?:(?<=[\x00\n\r\t -/:-@\[-^`{-~])|^)" + b + rb"(?=[\x00\n\r\t -/:-@\[-^`{-~]|$)"
        else:
            b = rb"(?:(?<=[\x00\n\r\t -/:-@\[-^`{-~]\x00)|^)" + b + rb"(?=[\n\r\t -/:-@\[-^`{-~]\x00|\x00\x00|$)"
        pats.append((needle.lower().encode(enc), re.compile(b)))
    # A plain substring search first (fast); the regex only where the word is there at all.
    if needle.isupper():
        # An acronym ("ATS", "ETS2") counts only in capitals: "Ats" in a mangled name isn't one.
        exact = [(n.encode(enc), re.compile(p.pattern.replace(re.escape(n.lower().encode(enc)), re.escape(n.encode(enc)))))
                 for (sub, p), enc, n in zip(pats, ("utf-8", "utf-16-le"), (needle, needle))]
        return lambda data, low: any(sub in data and p.search(data) for sub, p in exact)
    return lambda data, low: any(sub in low and p.search(low) for sub, p in pats)


def main(argv):
    if not argv or argv[0] not in ("--absent", "--present", "--list"):
        print(__doc__.strip(), file=sys.stderr)
        return 2
    mode, paths = argv[0], argv[1:]
    items = needles() if mode != "--present" else [(m, False) for m in MAIN]
    if mode == "--list":
        for n, w in items:
            print(("[word] " if w else "") + n)
        return 0
    compiled = [(n, matcher(n, w)) for n, w in items]
    hits = {n: [] for n, _ in items}
    files = 0
    for path in paths:
        if not os.path.exists(path):
            print(f"store-scan: {path} doesn't exist", file=sys.stderr)
            return 2
        for name, data in blobs(path):
            if name.endswith(SKIPPED_FILES):
                continue
            files += 1
            low = data.lower()
            for n, test in compiled:
                if test(data, low):
                    hits[n].append(name)
    bad = False
    for n, _ in items:
        if mode == "--absent" and hits[n]:
            bad = True
            print(f"FOUND   {n!r} in " + ", ".join(sorted(set(hits[n]))[:5]))
        elif mode == "--present" and not hits[n]:
            bad = True
            print(f"MISSING {n!r}")
    verdict = "FAIL" if bad else "ok"
    what = "none of" if mode == "--absent" else "all of"
    print(f"store-scan: {verdict}: {what} {len(items)} needles expected in {files} files of " + ", ".join(paths))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

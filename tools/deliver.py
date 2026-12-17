#!/usr/bin/env python3
"""Plan or deliver a built mod jar to destinations for its Minecraft version."""
import argparse
from contextlib import ExitStack, contextmanager
import datetime as dt
import hashlib
import io
import json
import os
from pathlib import Path, PureWindowsPath
import re
import stat
import shutil
import subprocess
import sys
import tempfile
import threading
import zipfile

if os.name == "nt":
    import msvcrt
else:
    import fcntl


USERPROFILE = Path(os.environ.get("USERPROFILE", Path.home()))
DEFAULT_INSTALLER_ROOT = USERPROFILE / "Desktop" / "Open-Map AIO installers"
DEFAULT_PROFILE_MODS = (USERPROFILE / "AppData" / "Roaming" / "ModrinthApp" /
                        "profiles" / "Fabric-26.2-migrated" / "mods")
# Minecraft version of the profile.
PROFILE_MINECRAFT_VERSION = "26.2"
# Jar list key of the target profile snapshot.
PROFILE_FIXTURE_JARS = "jars"
_HELD_LOCKS = set()
_HELD_LOCKS_GUARD = threading.Lock()
MOD_ID_PATTERN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
APPROVED_HASH_PATTERN = re.compile(r"^[0-9a-f]{64}$")
SHORT_NAME = re.compile(r"~\d+$")
MODRINTH_SHORT_NAME = re.compile(r"^modrin~\d+$")


class Refusal(Exception):
    """A preflight failure that leaves all destination files unchanged."""


def sha256(path):
    """Return the sha256 of a regular file without loading it all at once."""
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def read_jar_bytes(path):
    """Return the jar byte image once, so the hash and the copy share one read."""
    try:
        return Path(path).read_bytes()
    except OSError as error:
        raise Refusal("built jar cannot be read: %s" % path) from error


WINDOWS_DEVICE_NAMES = frozenset(
    ["CON", "PRN", "AUX", "NUL"]
    + ["COM%d" % number for number in range(1, 10)]
    + ["LPT%d" % number for number in range(1, 10)])


def is_hex64(value):
    """Return true only for 64 lowercase hex characters."""
    return isinstance(value, str) and APPROVED_HASH_PATTERN.fullmatch(value) is not None


def bare_file_name(name):
    """Return true only for one bare file name; a path is never a jar name."""
    if not isinstance(name, str) or name in ("", ".", ".."):
        return False
    if "/" in name or "\\" in name:
        return False
    if name != name.strip() or name.endswith("."):
        return False
    if any(ord(ch) < 32 or ch in '<>:"|?*' for ch in name):
        return False
    if name.split(".", 1)[0].upper() in WINDOWS_DEVICE_NAMES:
        return False
    return PureWindowsPath(name).name == name


def load_approved(path):
    """Load the approved jar list. Any malformed list is a refusal.

    The file is one JSON object of bare file name to 64 lowercase hex
    characters. There is no default list, and an empty object is a refusal.
    """
    try:
        text = Path(path).read_text(encoding="utf-8")
    except (OSError, UnicodeError) as error:
        raise Refusal("approved list cannot be read: %s" % path) from error
    try:
        approved = json.loads(text)
    except json.JSONDecodeError as error:
        raise Refusal("approved list is not JSON: %s" % path) from error
    if not isinstance(approved, dict):
        raise Refusal("approved list must be one JSON object: %s" % path)
    if not approved:
        raise Refusal("approved list is empty: %s" % path)
    for name, digest in approved.items():
        if not bare_file_name(name):
            raise Refusal("approved name is not a bare file name: %r" % (name,))
        if not is_hex64(digest):
            raise Refusal("approved hash is not 64 lowercase hex: %s" % name)
    return approved


def require_mapping(approved):
    """Refuse a missing or empty approved mapping; never deliver on a guess."""
    if not isinstance(approved, dict) or not approved:
        raise Refusal("delivery needs an approved list of jar names and sha256 values")


def hash_accepted(name, digest, approved):
    """Return true only when the name and the bytes are both on the list."""
    return isinstance(approved, dict) and approved.get(name) == digest


def approval_state(jar, approved):
    """Return the plan-mode approved word, without ever refusing."""
    if not isinstance(approved, dict) or not approved:
        return "no list given"
    try:
        digest = hashlib.sha256(read_jar_bytes(jar)).hexdigest()
    except Refusal:
        return "no"
    return "yes" if hash_accepted(Path(jar).name, digest, approved) else "no"


def jar_minecraft_version(jar):
    """Return the Minecraft version in a built jar's name (name-1.0.1+26.3.jar), or None."""
    stem = Path(jar).name
    if stem.endswith(".jar"):
        stem = stem[:-len(".jar")]
    if "+" not in stem:
        return None
    return stem.rsplit("+", 1)[1]


def _refuse_reparse_path(path, label):
    """Refuse when path or any parent component is a symlink or reparse point."""
    raw = os.fspath(path)
    if isinstance(raw, bytes):
        raw = raw.decode("utf-8", "surrogateescape")
    if "\x00" in raw:
        raise Refusal("linked or reparse %s path: %s" % (label, path))
    candidates = []
    seen = set()
    p = Path(raw)
    if p.parts:
        cur = Path(p.parts[0])
        if cur.parent != cur:
            seen.add(os.path.normcase(os.path.abspath(cur)))
            candidates.append(cur)
        for part in p.parts[1:]:
            cur = cur / part
            key = os.path.normcase(os.path.abspath(cur))
            if key not in seen:
                seen.add(key)
                candidates.append(cur)
    abs_path = Path(os.path.abspath(raw))
    for anc in (abs_path, *abs_path.parents):
        if anc.parent == anc:
            continue
        key = os.path.normcase(str(anc))
        if key not in seen:
            seen.add(key)
            candidates.append(anc)
    reparse_flag = getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x400)
    for item in candidates:
        try:
            info = item.lstat()
        except FileNotFoundError:
            continue
        except OSError as error:
            raise Refusal("cannot inspect %s path: %s" % (label, item)) from error
        if (stat.S_ISLNK(info.st_mode)
                or getattr(info, "st_file_attributes", 0) & reparse_flag):
            raise Refusal("linked or reparse %s path: %s" % (label, item))


def destination_paths(jar, mod, installer_root, profile_mods, *, profile_version=None,
                      resolve_links=True):
    """Route a jar to its installer folder, and to a profile only for 26.2.

    A 26.3 jar goes to the AIO "Mods 26.3" folder and nowhere else: a profile path
    or a profile version refuses it. A plan passes resolve_links=False. The
    destinations are then plain paths and no path under the installer or the
    profile is resolved, listed or opened. A delivery keeps the linked-destination
    and out-of-root refusals.
    """
    jar = Path(jar)
    if (not mod.strip() or mod == "." or ".." in mod or mod.endswith((" ", "."))
            or any(ch in mod for ch in '/\\:') or "\x00" in mod):
        raise Refusal("mod label must be one relative directory name: %r" % mod)
    installer_root = Path(installer_root)
    version = jar_minecraft_version(jar)
    if version is None:
        version = PROFILE_MINECRAFT_VERSION
    branch = "Mods 26.3" if version == "26.3" else "Mods"
    installer = installer_root / branch / mod / jar.name
    if resolve_links:
        root = installer_root.resolve()
        folder = installer.parent.resolve()
        if folder == root or not folder.is_relative_to(root):
            raise Refusal("destination is outside the installer root: %s" % installer)
    if version == "26.3":
        if profile_mods is not None or profile_version is not None:
            raise Refusal("a 26.3 jar goes only to the AIO Mods 26.3 folder, "
                          "not to a profile")
        return (installer,)

    if version != PROFILE_MINECRAFT_VERSION:
        raise Refusal("unsupported Minecraft jar version %s: %s" % (version, jar.name))
    if profile_mods is None:
        raise Refusal("profile delivery for %s requires a Minecraft 26.2 profile path" % jar.name)
    if profile_version is not None and profile_version != version:
        raise Refusal("a Minecraft %s jar cannot be delivered to a Minecraft %s profile" %
                      (version, profile_version))
    if resolve_links:
        _refuse_reparse_path(profile_mods, "profile mods")
    return installer, Path(profile_mods) / jar.name


def _strip_lenient_json(text):
    """Remove // and /* */ comments and valid trailing commas outside JSON strings."""
    out = []
    i = 0
    n = len(text)
    in_string = False
    escaped = False
    while i < n:
        ch = text[i]
        if in_string:
            out.append(ch)
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            i += 1
        elif ch == '"':
            in_string = True
            out.append(ch)
            i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "/":
            i += 2
            while i < n and text[i] not in "\r\n":
                i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            if end < 0:
                raise ValueError("unterminated block comment")
            out.append(" ")
            i = end + 2
        else:
            out.append(ch)
            i += 1
    stripped = "".join(out)
    result = []
    last_sig = ""
    i = 0
    n = len(stripped)
    in_string = False
    escaped = False
    while i < n:
        ch = stripped[i]
        if in_string:
            result.append(ch)
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
                last_sig = '"'
            i += 1
        elif ch == '"':
            in_string = True
            result.append(ch)
            i += 1
        elif ch == "," and last_sig not in ("", "[", "{", ","):
            j = i + 1
            while j < n and stripped[j] in " \t\r\n":
                j += 1
            if j < n and stripped[j] in "}]":
                i += 1
            else:
                result.append(ch)
                last_sig = ","
                i += 1
        else:
            result.append(ch)
            if ch not in " \t\r\n":
                last_sig = ch
            i += 1
    return "".join(result)


def fabric_mod_id(jar, *, source=False, data=None):
    """Return a typed (kind, id) identity or None when no manifest or build ID exists."""
    target = io.BytesIO(data) if data is not None else jar
    try:
        archive = zipfile.ZipFile(target)
    except zipfile.BadZipFile as error:
        if source:
            raise Refusal("built jar is not a valid ZIP: %s" % jar) from error
        return None
    label = "Fabric"
    kind = "mod"
    try:
        with archive:
            names = set(archive.namelist())
            if "fabric.mod.json" in names:
                manifest = archive.read("fabric.mod.json").decode("utf-8-sig")
                mod_id = json.loads(_strip_lenient_json(manifest), strict=False)["id"]
            elif "sandpaper-build.json" in names:
                label = "build"
                metadata = json.loads(archive.read("sandpaper-build.json"))
                if not isinstance(metadata, dict):
                    raise ValueError("expected an object")
                is_engine = "packages" in metadata
                if "mod_id" not in metadata:
                    if is_engine:
                        if source:
                            raise Refusal("engine jar cannot be delivered as a mod: %s" % jar)
                        return ("engine", "")
                    return None
                mod_id = metadata["mod_id"]
                kind = "engine" if is_engine else "mod"
            else:
                return None
    except Refusal:
        raise
    except (zipfile.BadZipFile, UnicodeError, ValueError, KeyError, TypeError) as error:
        raise Refusal("invalid %s manifest: %s" % (label, jar)) from error
    if not isinstance(mod_id, str) or not MOD_ID_PATTERN.fullmatch(mod_id):
        raise Refusal("invalid %s mod ID: %s" % (label, jar))
    if source and kind == "engine":
        raise Refusal("engine jar cannot be delivered as a mod: %s" % jar)
    return (kind, mod_id)


def destination_file(path):
    """Check a destination without following links, including Windows reparse points."""
    try:
        info = path.lstat()
    except FileNotFoundError:
        return False
    if (stat.S_ISLNK(info.st_mode)
            or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
        raise Refusal("linked destination jar: %s" % path)
    if not stat.S_ISREG(info.st_mode):
        raise Refusal("destination jar is not a regular file: %s" % path)
    return True


def replaced_jars(mod, mod_id, destinations, *, allow_read=False):
    """Find existing jars with the same identity or the exact destination name.

    Only a delivery that already checked the approved list passes allow_read=True.
    Any other caller is refused, so a plan can never list a delivery target folder.
    """
    if not allow_read:
        raise Refusal("delivery targets are read only for an approved delivery")
    found = {}
    legacy_name = re.compile(
        rf"^{re.escape(mod)}-\d+(?:\.\d+)+(?:[-+._][a-z0-9.+_-]+)?\.jar$", re.IGNORECASE)
    for destination in destinations:
        candidates = sorted(destination.parent.glob("*.jar", case_sensitive=False))
        for candidate in dict.fromkeys([*candidates, destination]):
            if not destination_file(candidate):
                continue
            candidate_id = fabric_mod_id(candidate)
            if candidate == destination:
                if candidate_id is not None and candidate_id != mod_id:
                    raise Refusal("destination name belongs to a different mod: %s" % candidate)
                found[candidate] = None
            elif (mod_id is not None and candidate_id == mod_id
                  or mod_id is None and candidate_id is None and legacy_name.fullmatch(candidate.name)):
                found[candidate] = None
    return list(found)


def remove_lock_file(lock):
    try:
        lock.unlink(missing_ok=True)
    except OSError:
        pass


@contextmanager
def destination_lock(directory):
    with _HELD_LOCKS_GUARD:
        if directory in _HELD_LOCKS:
            raise Refusal("delivery already in progress: %s" % directory)
        _HELD_LOCKS.add(directory)
    try:
        lock = directory / ".sandpaper-deliver.lock"
        destination_file(lock)
        descriptor = os.open(lock, os.O_CREAT | os.O_RDWR | getattr(os, "O_NOFOLLOW", 0), 0o600)
        locked = False
        try:
            try:
                if os.name == "nt":
                    msvcrt.locking(descriptor, msvcrt.LK_NBLCK, 1)
                else:
                    fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    if not os.path.samestat(os.fstat(descriptor), lock.stat()):
                        raise Refusal("delivery already in progress: %s" % directory)
            except OSError as error:
                raise Refusal("delivery already in progress: %s" % directory) from error
            locked = True
            yield
        finally:
            try:
                if locked and os.name != "nt":
                    # Unlink before close, so no stale descriptor reaches next delivery.
                    remove_lock_file(lock)
            finally:
                os.close(descriptor)
                if locked and os.name == "nt":
                    remove_lock_file(lock)
    finally:
        with _HELD_LOCKS_GUARD:
            _HELD_LOCKS.remove(directory)


def lock_destinations(destinations, locks, archive_root=None):
    directories = set()
    for destination in destinations:
        directory = destination.parent
        if not directory.is_dir():
            raise Refusal("destination is not a directory: %s" % directory)
        directories.add(directory.resolve())
    if archive_root is not None:
        archive_path = Path(archive_root)
        if not archive_path.is_dir():
            raise Refusal("archive root is not a directory: %s" % archive_root)
        directories.add(archive_path.resolve())
    for directory in sorted(directories):
        locks.enter_context(destination_lock(directory))


def tasklist_path():
    """Return the pinned System32 tasklist.exe; PATH is never searched."""
    return Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "tasklist.exe"


def game_is_running():
    """Return true when javaw.exe runs or the pinned tasklist cannot report (fail closed)."""
    tasklist = tasklist_path()
    if not tasklist.is_file():
        return True
    try:
        result = subprocess.run(
            [str(tasklist), "/FI", "IMAGENAME eq javaw.exe"],
            capture_output=True, text=True, check=True,
            cwd=os.environ.get("SystemRoot", r"C:\Windows"), timeout=30)
    except (OSError, subprocess.SubprocessError):
        return True
    return "javaw.exe" in result.stdout.lower()


def preflight(jar, mod, installer_root, profile_mods, archive_root,
              expected_sha256=None, assume_game_running=False, *, profile_version=None,
              source_digest=None, source_bytes=None, archive_date=None, allow_read=False):
    """Validate every delivery precondition before archive or copy work begins.

    Every check that needs only the text of a path runs first, then the allow_read
    gate, then the calls that touch a destination. Only a delivery that already
    checked the approved list passes allow_read=True; any other caller is refused
    before the first read of a delivery target.
    """
    jar = Path(jar)
    if source_bytes is None and not jar.is_file():
        raise Refusal("built jar is missing: %s" % jar)
    destinations = destination_paths(jar, mod, installer_root, profile_mods,
                                     profile_version=profile_version,
                                     resolve_links=False)
    mod_id = fabric_mod_id(jar, source=True, data=source_bytes)
    if not allow_read:
        raise Refusal("delivery targets are read only for an approved delivery")
    destinations = destination_paths(jar, mod, installer_root, profile_mods,
                                     profile_version=profile_version)
    labels = ("installer destination", "profile destination")
    for label, destination in zip(labels, destinations):
        if not destination.parent.is_dir():
            raise Refusal("%s is not a directory: %s" % (label, destination.parent))
    archive_root = Path(archive_root)
    _refuse_reparse_path(archive_root, "archive root")
    if not archive_root.is_dir():
        raise Refusal("archive root is not a directory: %s" % archive_root)
    day_label = archive_date if archive_date is not None else dt.date.today().isoformat()
    archive = archive_root / ("superseded-" + day_label)
    _refuse_reparse_path(archive, "archive destination")
    if archive.exists() and not archive.is_dir():
        raise Refusal("archive destination is not a directory: %s" % archive)
    candidates = replaced_jars(mod, mod_id, destinations, allow_read=allow_read)
    archive_names = set()
    for candidate in candidates:
        archived_name = candidate.parent.name + "__" + candidate.name
        archive_key = os.path.normcase(archived_name)
        if archive_key in archive_names or (archive / archived_name).exists():
            # A repeated archive name on one day is refused.
            raise Refusal("archive target already exists or is shared: %s" %
                          (archive / archived_name))
        archive_names.add(archive_key)
    actual_sha256 = source_digest if source_digest is not None else sha256(jar)
    if expected_sha256 and actual_sha256.lower() != expected_sha256.lower():
        raise Refusal("built jar digest does not match expected digest:\n"
                      "  expected: %s\n  actual  : %s" %
                      (expected_sha256, actual_sha256))
    if assume_game_running or game_is_running():
        raise Refusal("Minecraft is running (javaw.exe); delivery was not started")
    return destinations, candidates, actual_sha256, archive, mod_id


def read_profile_fixture(path):
    """Read the target profile snapshot and return its profile name and jar list.

    Any other shape is a refusal. A plan must never guess a profile jar set. The
    message carries only the path the operator gave, so a traceback can never name
    a protected path that this tool did not receive.
    """
    try:
        text = Path(path).read_text(encoding="utf-8")
    except (OSError, UnicodeError) as error:
        raise Refusal("profile fixture cannot be read: %s" % path) from error
    try:
        data = json.loads(text)
    except (json.JSONDecodeError, RecursionError) as error:
        raise Refusal("profile fixture is not JSON: %s" % path) from error
    if not isinstance(data, dict) or not isinstance(data.get(PROFILE_FIXTURE_JARS), list):
        raise Refusal("profile fixture holds no jar list: %s" % path)
    jars = []
    for entry in data[PROFILE_FIXTURE_JARS]:
        if not isinstance(entry, dict) or not bare_file_name(entry.get("filename")):
            raise Refusal("profile fixture holds a bad jar entry: %s" % path)
        jars.append(entry)
    return data.get("profile"), jars


def profile_folder(profile_mods):
    """Return the profile folder above a `mods` folder, by text only; else None."""
    if profile_mods is None:
        return None
    path = os.path.abspath(profile_mods)
    if os.path.basename(path).lower() != "mods":
        return None
    return os.path.dirname(path)


def path_segments(path):
    """Return the lowercase segments of an absolute path, trailing dots and spaces cut."""
    parts = [part.rstrip(". ").lower()
             for part in os.path.normcase(os.path.abspath(path)).split(os.sep)]
    return ["modrinthapp" if MODRINTH_SHORT_NAME.fullmatch(part) else part for part in parts]


def protected_segments(parts):
    """Return true for ModrinthApp/profiles or a short (8.3) name that can hide a profile."""
    for index, part in enumerate(parts):
        following = parts[index + 1] if index + 1 < len(parts) else None
        if following == "profiles" and (part == "modrinthapp" or SHORT_NAME.search(part)):
            return True
        if part == "appdata" and following is not None and SHORT_NAME.search(following):
            return True
        if part == "appdata" and following == "roaming" and any(
                SHORT_NAME.search(later) for later in parts[index + 2:]):
            return True
    return False


def fixture_under_a_target(fixture, *targets):
    """Return true when the fixture lies under a delivery target or a profile folder.

    The text checks run first and make no file system call. Only a fixture that
    passes them is resolved, so a link or junction into a profile is refused too.
    No target is resolved: a plan never touches a target.
    """
    roots = [path_segments(target) for target in targets if target is not None]

    def refused(path):
        parts = path_segments(path)
        return protected_segments(parts) or any(parts[:len(root)] == root for root in roots)

    return refused(fixture) or refused(os.path.realpath(fixture))


def fixture_replacements(jars, mod, mod_id):
    """Return the fixture jars a delivery of this mod would replace in the profile.

    The rule is the one replaced_jars uses: the same manifest mod ID, or the legacy
    name pattern when the built jar carries no ID. Nothing is read from a folder.
    """
    legacy_name = re.compile(
        rf"^{re.escape(mod)}-\d+(?:\.\d+)+(?:[-+._][a-z0-9.+_-]+)?\.jar$", re.IGNORECASE)
    wanted = mod_id[1] if isinstance(mod_id, tuple) and mod_id[1] else None
    found = []
    for entry in jars:
        if wanted is not None:
            if entry.get("mod_id") == wanted:
                found.append(entry)
        elif entry.get("mod_id") in (None, "") and legacy_name.fullmatch(entry["filename"]):
            found.append(entry)
    return found


def plan(jar, mod, installer_root, profile_mods, archive_root, *, approved=None,
         profile_version=None, fixture=None):
    """Print the destinations and the approval state without reading any target.

    The destinations are plain paths, so nothing under the installer or the profile
    is resolved, listed or opened. The plan prints one line that says so. When a
    fixture names a target profile snapshot, the plan reads that file and
    reports the jars a delivery would replace in the profile.
    """
    jar = Path(jar)
    if fixture is not None and fixture_under_a_target(
            fixture, installer_root, profile_mods, profile_folder(profile_mods), archive_root,
            DEFAULT_INSTALLER_ROOT, DEFAULT_PROFILE_MODS):
        raise Refusal("profile fixture path lies under a delivery target: %s" % fixture)
    print("Delivery plan only. Pass --deliver to publish.")
    print("  jar      : %s" % jar)
    print("  approved : %s" % approval_state(jar, approved))
    installer, *profiles = destination_paths(
        jar, mod, installer_root, profile_mods, profile_version=profile_version,
        resolve_links=False)
    print("  installer: %s" % installer)
    print("  profile  : %s" % (profiles[0] if profiles else "skipped"))
    print("  archive  : %s" % archive_root)
    print("  delivery targets not read (plan only)")
    if fixture is None or not profiles:
        return
    fixture_profile, jars = read_profile_fixture(fixture)
    mod_id = fabric_mod_id(jar, source=True) if jar.is_file() else None
    print("  profile set: %s (fixture, %d jars)" % (fixture, len(jars)))
    target_profile = Path(profile_mods).parent.name
    if (not isinstance(fixture_profile, str)
            or os.path.normcase(fixture_profile) != os.path.normcase(target_profile)):
        print("  fixture profile differs; no replacement list")
        return
    replacements = fixture_replacements(jars, mod, mod_id)
    if not replacements:
        print("  replace in profile (fixture): none")
        return
    print("  replace in profile (fixture):")
    for entry in replacements:
        print("    %s (%s bytes, version %s)" % (
            entry["filename"], entry.get("size_bytes", "?"), entry.get("version", "?")))


def _copy_atomically(source, destination, data=None):
    """Copy beside destination and replace only after its digest matches.

    When data is given it is the exact byte image the approved check hashed,
    so the copy does not read the source a second time.
    """
    descriptor, temporary_name = tempfile.mkstemp(
        prefix=destination.name + ".", suffix=".new", dir=destination.parent)
    os.close(descriptor)
    temporary = Path(temporary_name)
    try:
        if data is None:
            shutil.copy2(source, temporary)
            expected = sha256(source)
        else:
            temporary.write_bytes(data)
            shutil.copystat(source, temporary)
            expected = hashlib.sha256(data).hexdigest()
        if sha256(temporary) != expected:
            raise RuntimeError("staged copy digest differs: %s" % destination)
        os.replace(temporary, destination)
    finally:
        if temporary.exists():
            temporary.unlink()


def _clean_archive(copies):
    errors = []
    for path in copies:
        try:
            path.unlink(missing_ok=True)
        except OSError as error:
            errors.append(f"{path}: {error}")
    return errors


def _stage_archive(candidates, archive, copies):
    archive.mkdir(parents=False, exist_ok=True)
    for candidate in candidates:
        archived_path = archive / (candidate.parent.name + "__" + candidate.name)
        staging = None
        failed = None
        try:
            with tempfile.NamedTemporaryFile(
                    mode="wb", delete=False,
                    prefix=archived_path.name + ".", suffix=".staging",
                    dir=archive) as handle:
                staging = Path(handle.name)
            shutil.copy2(candidate, staging)
            if sha256(candidate) != sha256(staging):
                raise RuntimeError("archive digest differs: %s" % candidate)
            os.link(staging, archived_path)
            copies[candidate] = archived_path
        except BaseException as error:
            failed = error
            if staging is not None and copies.get(candidate) != archived_path:
                same = False
                try:
                    same = os.path.samestat(os.lstat(staging), os.lstat(archived_path))
                except FileNotFoundError:
                    same = False
                except OSError as lookup_error:
                    error.add_note(
                        f"Archive ownership check failed: {archived_path}: {lookup_error}")
                if same:
                    errors = _clean_archive((archived_path,))
                    if errors:
                        error.add_note("Archive cleanup failed: " + "; ".join(errors))
            raise
        finally:
            if staging is not None:
                try:
                    staging.unlink(missing_ok=True)
                except OSError as cleanup_error:
                    if failed is not None:
                        failed.add_note(f"Staging cleanup failed: {staging}: {cleanup_error}")
                    else:
                        raise RuntimeError(
                            f"staging cleanup failed: {staging}: {cleanup_error}") from cleanup_error


def _restore_destinations(changed, copies):
    errors = []
    for path in reversed(changed):
        try:
            original = copies.get(path)
            exists = destination_file(path)
            if original is None:
                if exists:
                    path.unlink()
                if path.exists():
                    raise RuntimeError("unexpected file after rollback")
            else:
                expected = sha256(original)
                if not exists or sha256(path) != expected:
                    _copy_atomically(original, path)
                if sha256(path) != expected:
                    raise RuntimeError("restored digest differs")
        except BaseException as error:
            errors.append(f"{path}: {error}")
    return errors


def _install_jars(jar, mod, mod_id, destinations, source_digest, copies, changed, data):
    for destination in destinations:
        changed.append(destination)
        _copy_atomically(jar, destination, data)
    for candidate in copies:
        if candidate not in destinations:
            changed.append(candidate)
            candidate.unlink()
    paths = (jar,) + destinations
    digests = [source_digest] + [sha256(path) for path in destinations]
    if any(value != source_digest for value in digests):
        raise RuntimeError("delivery digest mismatch:\n  " + "\n  ".join(
            "%s: %s" % (path, digest) for path, digest in zip(paths, digests)))
    for destination in destinations:
        if replaced_jars(mod, mod_id, (destination,), allow_read=True) != [destination]:
            label = mod_id[1] if mod_id is not None else mod
            raise RuntimeError("expected one installed jar for %s: %s" % (label, destination.parent))
    return digests


def deliver(jar, mod, installer_root, profile_mods, archive_root, approved,
            expected_sha256=None, assume_game_running=False, *, profile_version=None):
    """Archive replacements, copy to the selected destinations, and verify digests.

    The approved list is checked first: a missing list, an unlisted jar name or a
    different byte hash refuses the whole command before any lock or write. The
    bytes that were hashed are the bytes that are copied.
    """
    jar = Path(jar)
    require_mapping(approved)
    data = read_jar_bytes(jar)
    source_digest = hashlib.sha256(data).hexdigest()
    if not hash_accepted(jar.name, source_digest, approved):
        raise Refusal("%s is not on the approved list, or its hash differs" % jar.name)
    destinations = destination_paths(jar, mod, installer_root, profile_mods,
                                     profile_version=profile_version)
    archive_root = Path(archive_root)
    _refuse_reparse_path(archive_root, "archive root")
    archive_date = dt.date.today().isoformat()
    _refuse_reparse_path(archive_root / ("superseded-" + archive_date),
                         "archive destination")
    with ExitStack() as locks:
        lock_destinations(destinations, locks, archive_root=archive_root)
        destinations, candidates, source_digest, archive, mod_id = preflight(
            jar, mod, installer_root, profile_mods, archive_root, expected_sha256,
            assume_game_running, profile_version=profile_version,
            source_digest=source_digest, source_bytes=data,
            archive_date=archive_date, allow_read=True)
        copies = {}
        changed = []
        installing = False
        try:
            _stage_archive(candidates, archive, copies)
            installing = True
            digests = _install_jars(jar, mod, mod_id, destinations, source_digest, copies,
                                   changed, data)
            if game_is_running():
                raise Refusal("Minecraft started during delivery (javaw.exe)")
        except BaseException as error:
            problems = _restore_destinations(changed, copies)
            if problems:
                status = "restoration also failed: " + "; ".join(problems)
            else:
                status = "changed destinations were restored: %s" % error if changed else str(error)
                cleanup_errors = _clean_archive(copies.values())
                if cleanup_errors:
                    status += "; archive cleanup failed: " + "; ".join(cleanup_errors)
            if isinstance(error, Exception):
                phase = "delivery failed after preflight; " if installing else "archive failed: "
                raise RuntimeError(phase + status) from error
            if status:
                error.add_note(status)
            raise
    print("Delivered with matching sha256:")
    for path, digest in zip((jar,) + destinations, digests):
        print("  %s: %s" % (path, digest))


def publish_or_plan(jar, mod, should_deliver, approved=None, *, fixture=None):
    """Use the default paths for a build result; publish only onto the approved list.

    A plan writes nothing, reads no target and names the approval state. A delivery
    refuses when the approved list is missing or empty.
    """
    archive_root = DEFAULT_INSTALLER_ROOT / "Old"
    profile_mods = None if jar_minecraft_version(jar) == "26.3" else DEFAULT_PROFILE_MODS
    if should_deliver:
        deliver(jar, mod, DEFAULT_INSTALLER_ROOT, profile_mods, archive_root, approved)
    else:
        plan(jar, mod, DEFAULT_INSTALLER_ROOT, profile_mods, archive_root, approved=approved,
             fixture=fixture)


def main():
    """Provide a direct interface for delivery and isolated preflight probes."""
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--mod", required=True)
    parser.add_argument("--installer-root", type=Path, default=DEFAULT_INSTALLER_ROOT)
    parser.add_argument("--profile-mods", type=Path)
    parser.add_argument("--profile-version", choices=(PROFILE_MINECRAFT_VERSION,),
                        help="Minecraft version of the supplied --profile-mods path")
    parser.add_argument("--archive-root", type=Path)
    parser.add_argument("--deliver", action="store_true")
    parser.add_argument("--approved", type=Path,
                        help="JSON object of approved jar names and sha256 values; "
                             "there is no default list")
    parser.add_argument("--fixture", type=Path,
                        help="profile snapshot JSON that stands in for the play profile in a plan")
    parser.add_argument("--expected-sha256")
    parser.add_argument("--assume-game-running", action="store_true",
                        help="probe only: exercise the game-running refusal")
    args = parser.parse_args()
    if args.profile_version is not None and args.profile_mods is None:
        parser.error("--profile-version requires --profile-mods")
    if args.fixture is not None and args.deliver:
        parser.error("--fixture is for a plan only; a delivery reads the real targets")
    profile_mods = args.profile_mods
    if profile_mods is None and jar_minecraft_version(args.jar) != "26.3":
        profile_mods = DEFAULT_PROFILE_MODS
    archive_root = args.archive_root or args.installer_root / "Old"
    try:
        if args.deliver:
            if args.approved is None:
                raise Refusal("--deliver requires --approved <path>; "
                              "no default approved list exists")
            approved = load_approved(args.approved)
            deliver(args.jar, args.mod, args.installer_root, profile_mods,
                    archive_root, approved, args.expected_sha256, args.assume_game_running,
                    profile_version=args.profile_version)
        else:
            approved = load_approved(args.approved) if args.approved is not None else None
            plan(args.jar, args.mod, args.installer_root, profile_mods,
                 archive_root, approved=approved, profile_version=args.profile_version,
                 fixture=args.fixture)
    except Refusal as error:
        print("REFUSED: %s" % error, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())

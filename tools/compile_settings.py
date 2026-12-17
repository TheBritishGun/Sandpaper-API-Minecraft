import glob
import hashlib
import json
import os
import re
import sys
_pl_dir = os.path.dirname(os.path.abspath(__file__))
if os.path.isfile(os.path.join(_pl_dir, 'port_layout.py')) and _pl_dir not in sys.path:
    sys.path.insert(0, _pl_dir)
import port_layout as _pl

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# A real folder beside libs/, never a junction or packed.
COMPILE_ONLY = "libs-compile"

# One "<sha256>  <file> ..." line per jar in that folder.
SUMS = "SHA256SUMS.txt"


def version_key(name):
    parts, digits = [], ""
    for ch in name:
        if ch in "0123456789":
            digits += ch
        elif digits:
            parts.append(int(digits))
            digits = ""
    if digits:
        parts.append(int(digits))
    return (parts, name)


def jars(libs):
    # libs/ first, so the Minecraft and loader jars keep priority.
    ordered = sorted((path.replace("\\", "/") for path in glob.glob(os.path.join(libs, "*.jar"))),
                     key=lambda path: version_key(os.path.basename(path)), reverse=True)
    return ordered + compile_only_jars(os.path.dirname(os.path.abspath(libs)))


def runtime_jars(libs):
    # Never loaded by a JVM; the game ships LWJGL.
    folder = os.path.join(os.path.dirname(os.path.abspath(libs)), COMPILE_ONLY)
    return [jar for jar in jars(libs) if os.path.dirname(os.path.abspath(jar)) != folder]


def digest(path):
    hasher = hashlib.sha256()
    with open(path, "rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def checksums(folder):
    path = os.path.join(folder, SUMS)
    if not os.path.isfile(path):
        sys.exit(f"{folder} holds compile-only jars but no {SUMS}, so nothing proves them.")
    listed = {}
    with open(path, encoding="utf-8") as source:
        for number, line in enumerate(source, 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            if len(parts) < 2 or len(parts[0]) != 64:
                sys.exit(f"{path} line {number} is not '<sha256>  <file> ...'.")
            if parts[1] in listed:
                sys.exit(f"{path} line {number} lists {parts[1]} twice.")
            listed[parts[1]] = parts[0].lower()
    if not listed:
        sys.exit(f"{path} lists no jar, so a folder of unproven jars would compile the tree.")
    return listed


def compile_only_jars(root):
    # Compile-only jars last and hash checked, or nothing.
    folder = os.path.join(root, COMPILE_ONLY)
    if not os.path.isdir(folder):
        return []
    present = {name for name in os.listdir(folder) if name.endswith(".jar")}
    if not present:
        sys.exit(f"{folder} holds no jar, so it should not be here at all.")
    listed = checksums(folder)
    missing = sorted(set(listed) - present)
    if missing:
        sys.exit(f"{folder} is missing {', '.join(missing)} that {SUMS} lists.")
    unlisted = sorted(present - set(listed))
    if unlisted:
        sys.exit(f"{folder} holds {', '.join(unlisted)} that {SUMS} does not list.")
    for name in sorted(listed):
        found = digest(os.path.join(folder, name))
        if found != listed[name]:
            sys.exit(f"{folder}/{name} is not the jar {SUMS} records:\n"
                     f"  records {listed[name]}\n  found   {found}")
    return [os.path.join(folder, name).replace("\\", "/") for name in sorted(listed)]


def java_version():
    path = os.path.join(ROOT, "gradle.properties")
    if not os.path.isfile(path):
        sys.exit(f"no gradle.properties at {path}.")
    values = {}
    with open(path, encoding="utf-8") as source:
        for line in source:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                key, value = line.split("=", 1)
                values[key.strip()] = value.strip()
    raw = values.get("java_version")
    if raw is None or not raw.isdigit():
        sys.exit(f"{path} has no numeric java_version.")
    return int(raw)


def declared_java_floor():
    path = _pl.resolve_file(ROOT, "src", "main", "resources", "fabric.mod.json")
    if not os.path.isfile(path):
        sys.exit(f"no fabric.mod.json at {path}.")
    with open(path, encoding="utf-8") as source:
        raw = json.load(source).get("depends", {}).get("java")
    if raw is None:
        sys.exit(f'{path} has no "java" key under "depends".')
    match = re.match(r"^>=\s*(\d+)$", raw.strip())
    if not match:
        sys.exit(f'{path} declares "java": {raw!r}, not ">=N".')
    return int(match.group(1))


def class_major_version(path):
    with open(path, "rb") as source:
        header = source.read(8)
    if len(header) < 8 or header[:4] != b"\xca\xfe\xba\xbe":
        sys.exit(f"{path} does not open with the class file magic number (CAFEBABE).")
    return int.from_bytes(header[6:8], "big")


def check_java_floor(classes_dir, label):
    release = java_version()
    floor = declared_java_floor()
    if release != floor:
        sys.exit(f"gradle.properties declares java_version={release}, but fabric.mod.json promises Java {floor}.")
    classes = [os.path.join(directory, name) for directory, _, names in os.walk(classes_dir)
               for name in names if name.endswith(".class")]
    if not classes:
        sys.exit(f"no .class files under {classes_dir} for the {label} compile.")
    bad = [(path, class_major_version(path), class_major_version(path) - 44) for path in classes]
    bad = [(path, major, produced) for path, major, produced in bad if produced != floor]
    if bad:
        print(f"JAVA FLOOR VIOLATION: the {label} compile needs Java {floor}; "
              f"{len(bad)} of {len(classes)} class files differ:")
        for path, major, produced in sorted(bad)[:10]:
            print(f"  major={major} (Java {produced})  {os.path.relpath(path, classes_dir)}")
        if len(bad) > 10:
            print(f"  ... and {len(bad) - 10} more")
        sys.exit(f"{label} compile produced bytecode different from the manifest's Java floor")
    print(f"java floor: {len(classes)} {label} class files exactly Java {floor} (major {floor + 44})")

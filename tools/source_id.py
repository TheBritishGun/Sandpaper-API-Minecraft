#!/usr/bin/env python3
"""Compute Sandpaper's build identity: a digest of its shipped sources.

Usage:  python source_id.py [<sandpaper root>]
"""
import hashlib
import json
import os
import sys
_pl_dir = os.path.dirname(os.path.abspath(__file__))
if os.path.isfile(os.path.join(_pl_dir, 'port_layout.py')) and _pl_dir not in sys.path:
    sys.path.insert(0, _pl_dir)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Source roots hashed into the digest.
DIGESTED = (("src", "main", "java"), ("src", "main", "resources"))

# Jar entry name for the build record.
RECORD = "sandpaper-build.json"


def props(path):
    out = {}
    if not os.path.exists(path):
        return out
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


import port_layout as _pl


def source_id(root=ROOT):
    """sha256 over Sandpaper's shipped sources: every path, then every byte."""
    h = hashlib.sha256()
    found = []
    for parts in DIGESTED:
        prefix = "/".join(parts) + "/"
        for rel, full in _pl.merged_files(root, *parts):
            found.append((prefix + rel, full))
    if not found:
        raise SystemExit("no Sandpaper sources under %s; check the path" % root)
    for rel, full in sorted(found):
        data = open(full, "rb").read()
        h.update(("%s%s%d%s" % (rel, chr(0), len(data), chr(0))).encode("utf-8"))
        h.update(data)
    return h.hexdigest()


def jar_name(root=ROOT):
    """The jar Sandpaper's build writes, named from Sandpaper's own gradle.properties."""
    p = props(os.path.join(root, "gradle.properties"))
    return "%s-%s+%s.jar" % (p.get("mod_id", "sandpaper"),
                             p.get("mod_version", "0.0.0"),
                             p.get("minecraft_version", "unknown"))


def identity(root=ROOT):
    """What every artifact records about the Sandpaper it was built from."""
    p = props(os.path.join(root, "gradle.properties"))
    return {
        "mod_id": p.get("mod_id", "sandpaper"),
        "mod_version": p.get("mod_version", "0.0.0"),
        "minecraft_version": p.get("minecraft_version", "unknown"),
        "source_sha256": source_id(root),
    }


def recorded(jar_path):
    """The identity a built jar carries, or None if it carries none."""
    import zipfile
    if not os.path.exists(jar_path):
        return None
    with zipfile.ZipFile(jar_path) as z:
        if RECORD not in z.namelist():
            return None
        return json.loads(z.read(RECORD).decode("utf-8"))


if __name__ == "__main__":
    root = sys.argv[1] if len(sys.argv) > 1 else ROOT
    print(json.dumps(identity(root), indent=2, sort_keys=True))

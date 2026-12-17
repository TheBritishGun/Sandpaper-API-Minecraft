"""Locate shared/ sibling sources and port-specific settings for multi-port Sandpaper trees."""
import os
from pathlib import Path


def shared_root(root):
    cur = Path(root).resolve()
    for _ in range(3):
        parent = cur.parent
        if parent == cur:
            break
        cand = parent / "shared"
        if cand.is_dir() and ((cand / "src").is_dir() or (cand / "tools").is_dir()):
            return str(cand)
        cur = parent
    return None


def read_props(root):
    out = {}
    path = os.path.join(root, "gradle.properties")
    if os.path.isfile(path):
        with open(path, encoding="utf-8") as stream:
            for line in stream:
                line = line.strip()
                if line and not line.startswith("#") and "=" in line:
                    k, v = line.split("=", 1)
                    out[k.strip()] = v.strip()
    return out


def port_vk_package(root):
    mc = read_props(root).get("minecraft_version", "26.2")
    return "port263" if mc.startswith("26.3") else "port262"


def merged_files(root, *rel_parts, suffix=None):
    found = {}
    sroot = shared_root(root)
    bases = ([os.path.join(sroot, *rel_parts)] if sroot else []) + [os.path.join(root, *rel_parts)]
    for base in bases:
        if not os.path.isdir(base):
            continue
        for d, dirs, fs in os.walk(base):
            dirs.sort()
            for fn in sorted(fs):
                if suffix and not fn.endswith(suffix):
                    continue
                full = os.path.join(d, fn)
                rel = os.path.relpath(full, base).replace("\\", "/")
                found[rel] = full.replace("\\", "/")
    return sorted(found.items())


def resolve_file(root, *rel_parts):
    local = os.path.join(root, *rel_parts)
    if os.path.isfile(local):
        return local
    sroot = shared_root(root)
    if sroot:
        cand = os.path.join(sroot, *rel_parts)
        if os.path.isfile(cand):
            return cand
    return local

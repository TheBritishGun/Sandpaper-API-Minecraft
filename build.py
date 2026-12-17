#!/usr/bin/env python3
"""Build Sandpaper without Gradle: compile libs/ jars into a mod jar with javac and jar.

Usage:  python build.py [--jdk <path>] [--clean]
"""
import argparse, hashlib, importlib.util, json, os, shutil, stat, subprocess, sys, tempfile, zipfile
from contextlib import ExitStack
from pathlib import Path

ROOT = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(ROOT, "tools"))
_shared_tools_dir = os.path.dirname(os.path.abspath(__file__))
if _shared_tools_dir not in sys.path:
    sys.path.insert(0, _shared_tools_dir)
import port_layout  # noqa: E402
import source_id  # noqa: E402
import deliver  # noqa: E402
import pack_jar  # noqa: E402
_compile_settings_spec = importlib.util.spec_from_file_location(
    "compile_settings", port_layout.resolve_file(ROOT, "tools", "compile_settings.py"))
compile_settings = importlib.util.module_from_spec(_compile_settings_spec)
_compile_settings_spec.loader.exec_module(compile_settings)

LIBS = os.path.join(ROOT, "libs")
SRC_MAIN = os.path.join(ROOT, "src", "main", "java")
RES_MAIN = os.path.join(ROOT, "src", "main", "resources")
BUILD = os.path.join(ROOT, "build")
CLASSES = os.path.join(BUILD, "classes")
RESOURCES = os.path.join(BUILD, "resources")

# Package prefixes compiled into the engine jar.
ENGINE_PACKAGES = ("dev/sandpaper/core/",)
ENGINE_ROOT_CLASSES = ()

# Package names the engine jar must not contain.
ENGINE_FORBIDDEN = (b"net/minecraft", b"org/slf4j", b"com/google/gson",
                    b"net/fabricmc", b"com/mojang", b"org/lwjgl", b"org/joml")

# Output directory for the engine jar.
ENGINE_DIR = os.path.join(BUILD, "engine")

REPRODUCIBLE_ZIP_TIME = (2026, 1, 1, 0, 0, 0)
REPRODUCIBLE_FILE_ATTR = 0o644 << 16


def props(path):
    out = {}
    if not os.path.exists(path):
        return out
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                out[k.strip()] = v.strip()
    return out


def version_key(name):
    """Sort key that compares each run of digits in name as a number, not text."""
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


def is_jdk(directory):
    return os.path.isdir(directory) and any(
        os.path.isfile(os.path.join(directory, "bin", name)) for name in ("javac.exe", "javac")
    )


def find_jdk(explicit):
    if explicit is not None:
        if not is_jdk(explicit):
            sys.exit("Invalid --jdk directory: %s" % explicit)
        return explicit
    java_home = os.environ.get("JAVA_HOME")
    if java_home and is_jdk(java_home):
        return java_home
    tools = os.path.join(os.path.expanduser("~"), "tools")
    if os.path.isdir(tools):
        names = [name for name in os.listdir(tools)
                 if name.startswith("jdk-25") and is_jdk(os.path.join(tools, name))]
        if names:
            return os.path.join(tools, max(names, key=compile_settings.version_key))
    sys.exit("No JDK 25 found. Pass --jdk <path> or set JAVA_HOME.")


def tool(jdk, name):
    exe = os.path.join(jdk, "bin", name + ".exe")
    return exe if os.path.isfile(exe) else os.path.join(jdk, "bin", name)


def sources(root):
    if os.path.abspath(root) == os.path.abspath(SRC_MAIN) and port_layout.shared_root(ROOT):
        return [full for _, full in port_layout.merged_files(ROOT, "src", "main", "java", suffix=".java")]
    found = []
    for d, dirs, fs in os.walk(root):
        dirs.sort()
        for f in sorted(fs):
            if f.endswith(".java"):
                found.append(os.path.join(d, f).replace("\\", "/"))
    return sorted(found)


def require_local_directory(path, parent):
    resolved = path.resolve()
    try:
        info = path.lstat()
    except FileNotFoundError:
        linked = False
    else:
        linked = (not stat.S_ISDIR(info.st_mode)
                  or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT)
    if linked or resolved == parent or not resolved.is_relative_to(parent):
        sys.exit(f"Refusing a linked or out-of-tree build directory: {path}")
    return resolved


def checked_build_directory():
    return require_local_directory(Path(BUILD), Path(ROOT).resolve())


def clear_outputs(*dirs):
    build = Path(BUILD).absolute()
    parent = checked_build_directory()
    retired = build / "retired"
    require_local_directory(retired, parent)
    for directory in dirs:
        path = Path(directory).absolute()
        if path.parent != build:
            sys.exit(f"Refusing to move a linked or out-of-tree compile output: {directory}")
        require_local_directory(path, parent)
    for directory in dirs:
        if os.path.isdir(directory):
            retired.mkdir(exist_ok=True)
            slot = tempfile.mkdtemp(prefix="build-output-", dir=retired)
            os.rename(directory, os.path.join(slot, os.path.basename(directory)))
        os.makedirs(directory, exist_ok=True)


def engine_jar_path(ident):
    return os.path.join(ENGINE_DIR, f"{ident['mod_id']}-engine-{ident['mod_version']}.jar")


def refuse_stuck_version(out_jar, ident, root=ROOT):
    """Exit if the sources changed but mod_version did not move; allow a jar with no record."""
    was = source_id.recorded(out_jar)
    if was is not None and was.get("source_sha256") != ident["source_sha256"]:
        sys.exit("Sandpaper sources changed, but mod_version did not move.\n"
                 "  jar     : %s\n"
                 "  records : %s\n"
                 "  sources : %s\n"
                 "  Increase mod_version in %s, then run this build again."
                 % (out_jar, was.get("source_sha256", "?"), ident["source_sha256"],
                    os.path.join(root, "gradle.properties")))


def engine_class_files(classes_dir):
    """Every compiled class under the engine packages, found by walking classes_dir."""
    found = []
    for d, dirs, fs in os.walk(classes_dir):
        dirs.sort()
        for fn in sorted(fs):
            if not fn.endswith(".class"):
                continue
            full = os.path.join(d, fn)
            rel = os.path.relpath(full, classes_dir).replace("\\", "/")
            stem = rel[:-len(".class")].split("$", 1)[0]
            if rel.startswith(ENGINE_PACKAGES) or stem in ENGINE_ROOT_CLASSES:
                found.append((full, rel))
    return sorted(found, key=lambda pair: pair[1])


def refuse_third_party(found):
    """Exit if any engine class names the game or a third-party library, by its bytes."""
    named = []
    for full, rel in found:
        with open(full, "rb") as stream:
            data = stream.read()
        for bad in ENGINE_FORBIDDEN:
            if bad in data:
                named.append("%s  names  %s" % (rel, bad.decode()))
    if named:
        sys.exit("The engine jar links against nothing. These classes break that:\n"
                 + "".join("  %s\n" % n for n in named)
                 + "  Route the call through dev.sandpaper.core.CoreLog, or move the\n"
                 "  class to the mod jar.")


def _zip_info(arcname):
    info = zipfile.ZipInfo(filename=arcname, date_time=REPRODUCIBLE_ZIP_TIME)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = REPRODUCIBLE_FILE_ATTR
    info.create_system = 3
    return info


def _write_zip_file(archive, full, arcname):
    with open(full, "rb") as stream:
        archive.writestr(_zip_info(arcname), stream.read(), compress_type=zipfile.ZIP_DEFLATED)


def _collect_jar_entries(*bases):
    entries = {}
    for base in bases:
        if not os.path.isdir(base):
            continue
        for directory, dirs, files in os.walk(base):
            dirs.sort()
            for name in sorted(files):
                full = os.path.join(directory, name)
                rel = os.path.relpath(full, base).replace("\\", "/")
                entries[rel] = full
    return sorted(entries.items())


def write_engine_jar(out, ident, found):
    """Pack validated engine classes and the build record into their own jar."""
    record = dict(ident, packages=[q.strip("/").split("/")[-1] for q in ENGINE_PACKAGES])
    record_bytes = (json.dumps(record, indent=2, sort_keys=True) + "\n").encode("utf-8")
    entries = {rel: full for full, rel in found}
    entries[source_id.RECORD] = None
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
        for rel in sorted(entries):
            full = entries[rel]
            if full is None:
                archive.writestr(_zip_info(rel), record_bytes, compress_type=zipfile.ZIP_DEFLATED)
            else:
                _write_zip_file(archive, full, rel)


def write_mod_jar(out, ident):
    record_bytes = (json.dumps(ident, indent=2, sort_keys=True) + "\n").encode("utf-8")
    entries = dict(_collect_jar_entries(CLASSES, RESOURCES))
    entries[source_id.RECORD] = None
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
        for rel in sorted(entries):
            full = entries[rel]
            if full is None:
                archive.writestr(_zip_info(rel), record_bytes, compress_type=zipfile.ZIP_DEFLATED)
            else:
                _write_zip_file(archive, full, rel)


def staging_path(destination, cleanup=None):
    descriptor, name = tempfile.mkstemp(prefix=destination.name + ".", suffix=".new", dir=destination.parent)
    path = Path(name)
    if cleanup is not None:
        cleanup.callback(path.unlink, missing_ok=True)
    os.close(descriptor)
    return path


def write_staged_raw_jars(mod_path, engine_path, ident, engine_classes):
    """Write both raw jars under the build stage. Release paths stay untouched."""
    mod = Path(mod_path)
    engine = Path(engine_path)
    parent = checked_build_directory()
    require_local_directory(mod.parent, parent)
    require_local_directory(engine.parent, parent)
    mod.parent.mkdir(parents=True, exist_ok=True)
    engine.parent.mkdir(parents=True, exist_ok=True)
    with ExitStack() as cleanup:
        staged_mod = staging_path(mod, cleanup)
        staged_engine = staging_path(engine, cleanup)
        write_mod_jar(staged_mod, ident)
        write_engine_jar(staged_engine, ident, engine_classes)
        for staged in (staged_mod, staged_engine):
            with zipfile.ZipFile(staged) as archive:
                invalid = archive.testzip()
                if invalid is not None:
                    raise OSError("Invalid ZIP entry %s in %s" % (invalid, staged))
        os.replace(staged_mod, mod)
        os.replace(staged_engine, engine)


def publish_jars(out, ident, engine_classes):
    mod = Path(out)
    engine = Path(engine_jar_path(ident))
    require_local_directory(engine.parent, checked_build_directory())
    engine.parent.mkdir(exist_ok=True)
    with ExitStack() as cleanup:
        staged_mod = staging_path(mod, cleanup)
        staged_engine = staging_path(engine, cleanup)
        write_mod_jar(staged_mod, ident)
        write_engine_jar(staged_engine, ident, engine_classes)
        for staged in (staged_mod, staged_engine):
            with zipfile.ZipFile(staged) as archive:
                invalid = archive.testzip()
                if invalid is not None:
                    raise OSError(f"Invalid ZIP entry {invalid} in {staged}")
        previous_mod = None
        preserve_backup = False
        try:
            if mod.exists():
                previous_mod = staging_path(mod)
                shutil.copy2(mod, previous_mod)
            os.replace(staged_mod, mod)
            os.replace(staged_engine, engine)
        except BaseException as error:
            if not staged_mod.exists() and staged_engine.exists():
                try:
                    if previous_mod is None:
                        mod.unlink()
                    else:
                        os.replace(previous_mod, mod)
                except BaseException as restore_error:
                    preserve_backup = True
                    backup = f". Previous mod preserved at {previous_mod}" if previous_mod is not None else ""
                    error.add_note(f"Could not restore {mod}: {restore_error}{backup}")
            raise
        finally:
            if previous_mod is not None and not preserve_backup:
                previous_mod.unlink(missing_ok=True)
    print(f"jar      : {mod}  ({mod.stat().st_size / 1024:.1f} KB)")
    print(f"engine   : {engine}  ({engine.stat().st_size / 1024:.1f} KB, {len(engine_classes)} classes)")


def _sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _retire_build_file(path):
    retired = os.path.join(BUILD, "retired")
    os.makedirs(retired, exist_ok=True)
    dest = os.path.join(retired, "%s-%s" % (os.path.basename(path), os.getpid()))
    suffix = 0
    while os.path.exists(dest):
        suffix += 1
        dest = os.path.join(retired, "%s-%s-%s" % (os.path.basename(path), os.getpid(), suffix))
    os.replace(path, dest)


def publish_optimized_pair(pairs):
    """Replace the release pair only after every staged jar and map is ready."""
    ready = []
    for stage, final in pairs:
        if not os.path.isfile(stage) or os.path.getsize(stage) <= 0:
            sys.exit("packer did not write %s" % stage)
        ready.append((stage, final, _sha256_file(stage)))
    saved = []
    placed = []
    try:
        for stage, final, digest in ready:
            if os.path.exists(final):
                backup = final + ".pre-pack"
                if os.path.exists(backup):
                    _retire_build_file(backup)
                os.replace(final, backup)
                saved.append((backup, final))
            os.replace(stage, final)
            placed.append(final)
            if _sha256_file(final) != digest:
                raise OSError("release file does not match the packed bytes: %s" % final)
    except OSError as error:
        for final in reversed(placed):
            if os.path.exists(final):
                _retire_build_file(final)
        for backup, final in reversed(saved):
            if os.path.exists(backup) and not os.path.exists(final):
                os.replace(backup, final)
        sys.exit("packer failed before the jar pair was replaced: %s" % error)
    for backup, _final in saved:
        if os.path.exists(backup):
            _retire_build_file(backup)


def run_javac(jdk, argfile):
    try:
        result = subprocess.run(
            [tool(jdk, "javac"), "@" + argfile.replace("\\", "/")],
            cwd=ROOT,
            timeout=300,
        )
    except subprocess.TimeoutExpired:
        sys.exit("javac timed out after 300 seconds")
    if result.returncode != 0:
        sys.exit("compile failed")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--jdk")
    ap.add_argument("--clean", action="store_true",
                    help="refresh classes and resources, as in a standard build")
    ap.add_argument("--deliver", action="store_true",
                    help="publish the finished jar after all delivery checks pass")
    ap.add_argument("--approved",
                    help="JSON object of approved jar names and sha256 values; "
                         "--deliver needs it")
    ap.add_argument("--fixture",
                    help="profile snapshot JSON for the plan; the plan reads no target")
    args = ap.parse_args()
    if args.deliver and not args.approved:
        ap.error("--deliver requires --approved <path>; no default approved list exists")
    if args.deliver and args.fixture:
        ap.error("--fixture is for a plan only; a delivery reads the real targets")

    jdk = find_jdk(args.jdk)
    p = props(os.path.join(ROOT, "gradle.properties"))

    ident = source_id.identity(ROOT)
    mod_id = ident["mod_id"]
    version = f"{ident['mod_version']}+{ident['minecraft_version']}"
    out_jar = os.path.join(BUILD, f"{mod_id}-{version}.jar")

    build_root = checked_build_directory()
    require_local_directory(Path(ENGINE_DIR), build_root)
    refuse_stuck_version(out_jar, ident)
    refuse_stuck_version(engine_jar_path(ident), ident)
    skip_shrink = os.environ.get("SANDPAPER_SKIP_SHRINK") == "1"
    require_shrink = os.environ.get("SANDPAPER_REQUIRE_SHRINK") == "1"
    has_proguard = os.path.isfile(pack_jar.PROGUARD_JAR)
    if not skip_shrink and require_shrink and not has_proguard:
        sys.exit("release build needs the packer: %s" % pack_jar.PROGUARD_JAR)
    do_shrink = (not skip_shrink) and has_proguard
    clear_outputs(CLASSES, RESOURCES)

    jars = compile_settings.jars(LIBS)
    if not jars:
        sys.exit(f"No jars in {LIBS}. Run: python tools/fetch_deps.py.")
    cp = os.pathsep.join(jar.replace("\\", "/") for jar in jars)

    srcs = sources(SRC_MAIN)
    argfile = os.path.join(BUILD, "javac.args")
    with open(argfile, "w", encoding="utf-8") as f:
        f.write("--release %d\n" % compile_settings.java_version())
        f.write('-d "%s"\n' % CLASSES.replace("\\", "/"))
        f.write('-cp "%s"\n' % cp)
        f.write("-Xlint:all\n")
        for s in srcs:
            f.write('"%s"\n' % s)

    print(f"jdk      : {jdk}")
    print(f"sources  : {len(srcs)}")
    print(f"classpath: {len(jars)} jars")
    run_javac(jdk, argfile)
    print("compile  : OK")
    compile_settings.check_java_floor(CLASSES, "main")
    engine_classes = engine_class_files(CLASSES)
    if not engine_classes:
        sys.exit("No engine classes under %s. ENGINE_PACKAGES may be wrong." % CLASSES)
    refuse_third_party(engine_classes)

    subs = {
        "version": version,
        "minecraft_version": p.get("minecraft_version", ""),
        "loader_version": p.get("loader_version", ""),
    }
    if os.path.abspath(RES_MAIN) == os.path.abspath(os.path.join(ROOT, "src", "main", "resources")) and port_layout.shared_root(ROOT):
        _res_items = [(rel.replace("/", os.sep), full) for rel, full in port_layout.merged_files(ROOT, "src", "main", "resources")]
    else:
        _res_items = []
        for d, dirs, fs in os.walk(RES_MAIN):
            dirs.sort()
            for fn in sorted(fs):
                _src = os.path.join(d, fn)
                _res_items.append((os.path.relpath(_src, RES_MAIN), _src))
    for rel, src in _res_items:
            fn = os.path.basename(src)
            dst = os.path.join(RESOURCES, rel)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            if fn == "fabric.mod.json":
                with open(src, encoding="utf-8") as stream:
                    text = stream.read()
                for k, v in subs.items():
                    text = text.replace("${%s}" % k, v)
                with open(dst, "w", encoding="utf-8", newline="\n") as stream:
                    stream.write(text)
            else:
                shutil.copy2(src, dst)

    eng_jar = engine_jar_path(ident)
    if not do_shrink:
        publish_jars(out_jar, ident, engine_classes)
        reason = "SANDPAPER_SKIP_SHRINK=1" if skip_shrink else f"ProGuard not found at {pack_jar.PROGUARD_JAR}"
        print(f"shrink   : skipped ({reason})")
    else:
        stage_dir = os.path.join(BUILD, "pack-stage")
        os.makedirs(stage_dir, exist_ok=True)
        raw_mod = os.path.join(stage_dir, "raw-" + os.path.basename(out_jar))
        raw_eng = os.path.join(stage_dir, "raw-" + os.path.basename(eng_jar))
        write_staged_raw_jars(raw_mod, raw_eng, ident, engine_classes)
        mod_stage = os.path.join(stage_dir, os.path.basename(out_jar))
        eng_stage = os.path.join(stage_dir, os.path.basename(eng_jar))
        if not pack_jar.shrink_jar(jdk, BUILD, raw_mod, mod_stage, mod_stage + ".map", jars, True):
            sys.exit("release build packer failed for %s" % out_jar)
        if not pack_jar.shrink_jar(jdk, BUILD, raw_eng, eng_stage, eng_stage + ".map", jars, False):
            sys.exit("release build packer failed for %s" % eng_jar)
        require_local_directory(Path(eng_jar).parent, checked_build_directory())
        Path(eng_jar).parent.mkdir(exist_ok=True)
        publish_optimized_pair([
            (mod_stage, out_jar),
            (mod_stage + ".map", out_jar + ".map"),
            (eng_stage, eng_jar),
            (eng_stage + ".map", eng_jar + ".map"),
        ])
        print(f"jar-opt  : {out_jar}  ({os.path.getsize(out_jar) / 1024:.1f} KB)")
        print(f"eng-opt  : {eng_jar}  ({os.path.getsize(eng_jar) / 1024:.1f} KB)")
    print(f"source   : {ident['source_sha256']}")
    try:
        deliver.publish_or_plan(out_jar, mod_id, args.deliver,
                                deliver.load_approved(args.approved) if args.approved else None,
                                fixture=args.fixture)
    except deliver.Refusal as error:
        # A refusal exits 2, like an argument parser error.
        print("REFUSED: %s" % error, file=sys.stderr)
        sys.exit(2)


if __name__ == "__main__":
    main()

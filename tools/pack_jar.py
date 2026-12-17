"""Shrink and repack delivered Sandpaper JARs via ProGuard 7.10.0 + RestorePublicMeta + unique ReTrace + optimal ZIP."""
import json, os, struct, subprocess, sys, zipfile, zlib

PROGUARD_JAR = os.environ.get("PROGUARD_JAR") or os.path.join(os.path.expanduser("~"), "tools", "proguard-7.10.0", "lib", "proguard.jar")
ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

RESTORE_META_JAVA = r"""import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.*;
import java.util.*;
import java.util.jar.*;

public class RestorePublicMeta {
    static final int PUB_PROT = Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED;

    static final class Meta {
        final List<String> interfaces;
        final Map<String, Integer> methodIdx;
        final Map<String, Integer> fieldIdx;
        final List<InnerClassNode> inners;
        Meta(List<String> interfaces, Map<String, Integer> methodIdx, Map<String, Integer> fieldIdx, List<InnerClassNode> inners) {
            this.interfaces = interfaces;
            this.methodIdx = methodIdx;
            this.fieldIdx = fieldIdx;
            this.inners = inners;
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, Meta> orig = new HashMap<>();
        try (JarFile jf = new JarFile(args[0])) {
            for (var en = jf.entries(); en.hasMoreElements();) {
                JarEntry e = en.nextElement();
                if (!e.getName().endsWith(".class")) continue;
                byte[] b;
                try (InputStream s = jf.getInputStream(e)) { b = s.readAllBytes(); }
                ClassNode cn = new ClassNode();
                new ClassReader(b).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                if ((cn.access & PUB_PROT) == 0) continue;
                Map<String, Integer> mi = new HashMap<>();
                for (int i = 0; i < cn.methods.size(); i++) {
                    MethodNode m = cn.methods.get(i);
                    if ((m.access & PUB_PROT) != 0) mi.put(m.name + m.desc, i);
                }
                Map<String, Integer> fi = new HashMap<>();
                for (int i = 0; i < cn.fields.size(); i++) {
                    FieldNode f = cn.fields.get(i);
                    if ((f.access & PUB_PROT) != 0) fi.put(f.name + ":" + f.desc, i);
                }
                List<InnerClassNode> keepIn = new ArrayList<>();
                if (cn.innerClasses != null) {
                    for (InnerClassNode ic : cn.innerClasses) {
                        if (ic.innerName != null && (ic.access & PUB_PROT) != 0) keepIn.add(ic);
                    }
                }
                orig.put(e.getName(), new Meta(
                        cn.interfaces == null ? List.of() : new ArrayList<>(cn.interfaces),
                        mi, fi, keepIn));
            }
        }
        try (JarFile jf = new JarFile(args[1]); JarOutputStream jos = new JarOutputStream(new FileOutputStream(args[2]))) {
            for (var en = jf.entries(); en.hasMoreElements();) {
                JarEntry e = en.nextElement();
                jos.putNextEntry(new JarEntry(e.getName()));
                byte[] b;
                try (InputStream s = jf.getInputStream(e)) { b = s.readAllBytes(); }
                Meta m = orig.get(e.getName());
                if (m != null) {
                    ClassNode cn = new ClassNode();
                    new ClassReader(b).accept(cn, 0);
                    boolean dirty = false;
                    if (cn.interfaces != null && cn.interfaces.size() == m.interfaces.size()
                            && new HashSet<>(cn.interfaces).equals(new HashSet<>(m.interfaces))
                            && !cn.interfaces.equals(m.interfaces)) {
                        cn.interfaces = new ArrayList<>(m.interfaces);
                        dirty = true;
                    }
                    if (cn.methods != null && cn.methods.size() > 1 && !m.methodIdx.isEmpty()) {
                        List<MethodNode> before = new ArrayList<>(cn.methods);
                        cn.methods.sort(Comparator.comparingInt(mn ->
                                ((mn.access & PUB_PROT) != 0 && m.methodIdx.containsKey(mn.name + mn.desc))
                                        ? m.methodIdx.get(mn.name + mn.desc) : Integer.MAX_VALUE));
                        if (!before.equals(cn.methods)) dirty = true;
                    }
                    if (cn.fields != null && cn.fields.size() > 1 && !m.fieldIdx.isEmpty()) {
                        List<FieldNode> before = new ArrayList<>(cn.fields);
                        cn.fields.sort(Comparator.comparingInt(fn ->
                                ((fn.access & PUB_PROT) != 0 && m.fieldIdx.containsKey(fn.name + ":" + fn.desc))
                                        ? m.fieldIdx.get(fn.name + ":" + fn.desc) : Integer.MAX_VALUE));
                        if (!before.equals(cn.fields)) dirty = true;
                    }
                    if (!m.inners.isEmpty() || (cn.innerClasses != null && !cn.innerClasses.isEmpty())) {
                        cn.innerClasses = new ArrayList<>(m.inners);
                        dirty = true;
                    }
                    if (dirty) {
                        ClassWriter cw = new ClassWriter(0);
                        cn.accept(cw);
                        b = cw.toByteArray();
                    }
                } else if (e.getName().endsWith(".class") && !e.getName().endsWith("module-info.class")) {
                    ClassNode cn = new ClassNode();
                    new ClassReader(b).accept(cn, 0);
                    if ((cn.access & PUB_PROT) == 0) {
                        boolean dirty = false;
                        if (cn.signature != null) { cn.signature = null; dirty = true; }
                        if (cn.innerClasses != null && !cn.innerClasses.isEmpty()) { cn.innerClasses.clear(); dirty = true; }
                        if (cn.fields != null) {
                            for (FieldNode fn : cn.fields) {
                                if (fn.signature != null) { fn.signature = null; dirty = true; }
                            }
                        }
                        if (cn.methods != null) {
                            for (MethodNode mn : cn.methods) {
                                if (mn.signature != null) { mn.signature = null; dirty = true; }
                                if (mn.exceptions != null && !mn.exceptions.isEmpty()) { mn.exceptions.clear(); dirty = true; }
                            }
                        }
                        if (dirty) {
                            ClassWriter cw = new ClassWriter(0);
                            cn.accept(cw);
                            b = cw.toByteArray();
                        }
                    }
                }
                jos.write(b);
                jos.closeEntry();
            }
        }
    }
}"""


def _gen_name(idx):
    if idx < len(ALPHABET):
        return ALPHABET[idx]
    idx -= len(ALPHABET)
    return ALPHABET[idx // len(ALPHABET)] + ALPHABET[idx % len(ALPHABET)]


def _make_unique_method_map(in_map_path, out_map_path):
    """Assign strictly unique obfuscated method names within each class so ReTrace has zero ambiguity."""
    lines = open(in_map_path, encoding="utf-8").read().splitlines()
    blocks = []
    cur_hdr, cur_body = None, []
    for l in lines:
        if not l.startswith(" "):
            if cur_hdr is not None:
                blocks.append((cur_hdr, cur_body))
            cur_hdr, cur_body = l, []
        else:
            cur_body.append(l)
    if cur_hdr is not None:
        blocks.append((cur_hdr, cur_body))

    # Counts overridden method signatures across all classes.
    sig_classes = {}
    for hdr, body in blocks:
        for l in body:
            if "(" in l and " -> " in l:
                left, right = l.rsplit(" -> ", 1)
                tok = left.strip().split("(")[0].split()[-1]
                if ":" in tok:
                    tok = tok.split(":")[-1]
                params = "(" + left.split("(", 1)[1]
                if tok != right and tok not in ("<init>", "<clinit>"):
                    sig_classes[(tok, params)] = sig_classes.get((tok, params), 0) + 1

    out = []
    for hdr, body in blocks:
        out.append(hdr)
        used = set()
        parsed = []
        for l in body:
            if "(" in l and " -> " in l:
                left, right = l.rsplit(" -> ", 1)
                tok = left.strip().split("(")[0].split()[-1]
                if ":" in tok:
                    tok = tok.split(":")[-1]
                params = "(" + left.split("(", 1)[1]
                # Keep unchanged names, constructors, and multi-class override signatures fixed
                fixed = (tok == right or tok in ("<init>", "<clinit>") or sig_classes.get((tok, params), 0) > 1)
                parsed.append(("M", l, left, right, fixed))
                if fixed:
                    used.add(right)
            else:
                parsed.append(("F", l, None, None, True))
        next_idx = 0
        for kind, raw, left, right, fixed in parsed:
            if kind != "M" or fixed:
                out.append(raw)
                continue
            while True:
                cand = _gen_name(next_idx)
                next_idx += 1
                if cand not in used:
                    used.add(cand)
                    break
            out.append(f"{left} -> {cand}")
    with open(out_map_path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(out) + "\n")


def _ensure_jrt(jdk, cache_dir):
    rt_dir = os.path.join(cache_dir, "jdk25-rt")
    marker = os.path.join(rt_dir, "java.base", "java", "lang", "Object.class")
    if not os.path.isfile(marker):
        os.makedirs(rt_dir, exist_ok=True)
        jimage = os.path.join(jdk, "bin", "jimage.exe")
        if not os.path.isfile(jimage):
            jimage = os.path.join(jdk, "bin", "jimage")
        mods = r"regex:/(java\.base|java\.desktop|java\.logging|java\.xml|java\.management|jdk\.unsupported)/.*"
        res = subprocess.run([jimage, "extract", f"--include={mods}", "--dir", rt_dir,
                              os.path.join(jdk, "lib", "modules")], cwd=cache_dir, timeout=120)
        if res.returncode != 0:
            sys.exit("jimage extract failed")
    return [os.path.join(rt_dir, m) for m in sorted(os.listdir(rt_dir))
            if os.path.isdir(os.path.join(rt_dir, m))]


def _ensure_restore_helper(jdk, cache_dir, asm_cp):
    cls = os.path.join(cache_dir, "RestorePublicMeta.class")
    src = os.path.join(cache_dir, "RestorePublicMeta.java")
    up_to_date = os.path.isfile(cls) and os.path.isfile(src) and open(src, encoding="utf-8").read() == RESTORE_META_JAVA
    if not up_to_date:
        with open(src, "w", encoding="utf-8", newline="\n") as f:
            f.write(RESTORE_META_JAVA)
        javac = os.path.join(jdk, "bin", "javac.exe")
        res = subprocess.run([javac, "--release", "25", "-cp", asm_cp, src], cwd=cache_dir, timeout=60)
        if res.returncode != 0:
            sys.exit("RestorePublicMeta compile failed")
    return cache_dir


def _write_optimal_zip(in_jar, out_jar):
    with zipfile.ZipFile(in_jar) as zin:
        items = []
        for info in zin.infolist():
            raw = zin.read(info.filename)
            if info.filename.endswith(".json"):
                raw = json.dumps(json.loads(raw.decode("utf-8")), separators=(",", ":"), sort_keys=True).encode("utf-8")
            items.append((info.filename, raw))
    items.sort(key=lambda x: x[0])
    out, central = bytearray(), bytearray()
    dos_date = ((2026 - 1980) << 9) | (1 << 5) | 1
    for name, raw in items:
        nb = name.encode("utf-8")
        crc = zlib.crc32(raw) & 0xFFFFFFFF
        best_m, best_d = 0, raw
        for lvl in (6, 9):
            for mem in (8, 9):
                for strat in (zlib.Z_DEFAULT_STRATEGY, zlib.Z_FILTERED):
                    co = zlib.compressobj(lvl, zlib.DEFLATED, -15, mem, strat)
                    c = co.compress(raw) + co.flush()
                    if len(c) < len(best_d):
                        best_m, best_d = 8, c
        off = len(out)
        out.extend(struct.pack("<IHHHHHIIIHH", 0x04034B50, 20, 0, best_m, 0, dos_date,
                               crc, len(best_d), len(raw), len(nb), 0))
        out.extend(nb)
        out.extend(best_d)
        central.extend(struct.pack("<IHHHHHHIIIHHHHHII", 0x02014B50, (3 << 8) | 20, 20, 0, best_m, 0, dos_date,
                                   crc, len(best_d), len(raw), len(nb), 0, 0, 0, 0, 0o644 << 16, off))
        central.extend(nb)
    cd_off = len(out)
    out.extend(central)
    out.extend(struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(items), len(items), len(central), cd_off, 0))
    with open(out_jar, "wb") as f:
        f.write(out)
    with zipfile.ZipFile(out_jar) as zt:
        bad = zt.testzip()
        if bad is not None:
            sys.exit(f"Corrupt ZIP entry after repack: {bad}")


def shrink_jar(jdk, build_dir, in_jar, out_jar, map_path, lib_jars, is_mod):
    if not os.path.isfile(PROGUARD_JAR):
        return False
    cache_dir = os.path.join(build_dir, "pack-cache")
    os.makedirs(cache_dir, exist_ok=True)
    rt_dirs = _ensure_jrt(jdk, cache_dir)
    java_exe = os.path.join(jdk, "bin", "java.exe")
    base_name = os.path.basename(out_jar)
    pg_pass1 = os.path.join(cache_dir, base_name + ".p1.jar")
    map_pass1 = os.path.join(cache_dir, base_name + ".p1.map")
    uniq_map = os.path.join(cache_dir, base_name + ".uniq.map")
    pg_out = os.path.join(cache_dir, base_name + ".pg.jar")
    cfg1 = os.path.join(cache_dir, base_name + ".p1.pro")
    cfg2 = os.path.join(cache_dir, base_name + ".p2.pro")
    keep_lnt = os.environ.get("SANDPAPER_KEEP_LINE_NUMBERS") == "1"
    keep_attrs = "*Annotation*,Signature,Record,Exceptions,MethodParameters" + (",SourceFile,LineNumberTable" if keep_lnt else "")
    sf_flag = '-renamesourcefileattribute ""' if keep_lnt else ""
    libs_txt = "\n".join(
        [f'-libraryjars "{d}"(!module-info.class)' for d in rt_dirs]
        + [f'-libraryjars "{j}"' for j in lib_jars]
    )
    common = f"""{libs_txt}
-target 25
-dontwarn **
-optimizationpasses 9
-optimizations !code/allocation/variable,!method/marking/final,!class/marking/final
-mergeinterfacesaggressively
{sf_flag}
-keepattributes {keep_attrs}
-keep public class ** {{ public protected *; }}
-keepclassmembers public class * extends java.lang.Record {{ private <fields>; }}
-keep interface dev.sandpaper.client.vk.port263.PearlCaptureSink {{ *; }}
-keep class dev.sandpaper.mixin.** {{ *; }}
-keep class dev.sandpaper.client.vk.port262.mixin.** {{ *; }}
-keep class dev.sandpaper.client.vk.port263.mixin.** {{ *; }}
-keep class dev.sandpaper.core.WindowsCores {{ <init>(); }}
-keep class dev.sandpaper.core.Cadenced {{ *** value; }}
-keep class dev.sandpaper.core.Scheduler {{ long tickValuesEngaged; }}
-keep class dev.sandpaper.core.Scheduler$Entry {{ long costEmaNanos; long peakCostNanos; long deferrals; long overruns; long runs; }}
-keep class dev.sandpaper.core.WorkPool$Task {{ long header; }}
-keep class dev.sandpaper.core.WorkPool$Receipt {{ int state; }}
-keep class dev.sandpaper.core.WorkPoolWorkerThread {{ java.lang.String activeOwner; }}
-keepclassmembers class dev.sandpaper.core.WorkPool$PaddedLong {{ long p*; }}
-keepclassmembers class dev.sandpaper.core.WorkPool$PaddedInteger {{ long p*; }}
-keepclassmembers enum * {{ public static **[] values(); public static ** valueOf(java.lang.String); }}
"""
    if keep_lnt:
        with open(cfg2, "w", encoding="utf-8", newline="\n") as f:
            f.write(f'-injars "{in_jar}"\n-outjars "{pg_out}"\n-printmapping "{map_path}"\n-overloadaggressively\n' + common)
        res = subprocess.run([java_exe, "-Xmx2g", "-jar", PROGUARD_JAR, "@" + cfg2],
                             cwd=cache_dir, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
        if res.returncode != 0:
            sys.exit("ProGuard failed:\n" + res.stdout.decode("utf-8", errors="replace")[-1500:])
    else:
        with open(cfg1, "w", encoding="utf-8", newline="\n") as f:
            f.write(f'-injars "{in_jar}"\n-outjars "{pg_pass1}"\n-printmapping "{map_pass1}"\n-overloadaggressively\n' + common)
        r1 = subprocess.run([java_exe, "-Xmx2g", "-jar", PROGUARD_JAR, "@" + cfg1],
                            cwd=cache_dir, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
        if r1.returncode != 0:
            sys.exit("ProGuard pass1 failed:\n" + r1.stdout.decode("utf-8", errors="replace")[-1500:])
        _make_unique_method_map(map_pass1, uniq_map)
        with open(cfg2, "w", encoding="utf-8", newline="\n") as f:
            f.write(f'-injars "{in_jar}"\n-outjars "{pg_out}"\n-printmapping "{map_path}"\n-applymapping "{uniq_map}"\n' + common)
        r2 = subprocess.run([java_exe, "-Xmx2g", "-jar", PROGUARD_JAR, "@" + cfg2],
                            cwd=cache_dir, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
        if r2.returncode != 0:
            sys.exit("ProGuard pass2 failed:\n" + r2.stdout.decode("utf-8", errors="replace")[-1500:])

    stage = pg_out
    asm_jar = next((j for j in lib_jars if os.path.basename(j).startswith("asm-9.")), None)
    asm_tree_jar = next((j for j in lib_jars if os.path.basename(j).startswith("asm-tree-9.")), None)
    if asm_jar and asm_tree_jar:
        asm_cp = asm_jar + os.pathsep + asm_tree_jar
        _ensure_restore_helper(jdk, cache_dir, asm_cp)
        restored = os.path.join(cache_dir, base_name + ".restored.jar")
        rm = subprocess.run([java_exe, "-cp", f"{cache_dir}{os.pathsep}{asm_cp}",
                             "RestorePublicMeta", str(in_jar), pg_out, restored], cwd=cache_dir, timeout=60)
        if rm.returncode != 0:
            sys.exit("RestorePublicMeta failed")
        stage = restored
    _write_optimal_zip(stage, out_jar)
    return True

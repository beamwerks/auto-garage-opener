#!/usr/bin/env python3
"""Builds the NEMESIS package Auto Garage Opener (id garage.field).

    python build.py          compile, check against Android 4.4 (API 19), package
    python build.py test     the same, then run the host tests

Output:
    dist/garage.field.zip                  the package (Manager, `nemesis install`, Package Store)
    dist/usb/NEMESIS.data + packages/...   copy the contents of dist/usb/ to the root of a USB stick

Needs a JDK 11+ (javac, java) and the Android SDK: build-tools (d8, R8) and any platform's android.jar.
The SDK is found through ANDROID_HOME, ANDROID_SDK_ROOT or %LOCALAPPDATA%\\Android\\Sdk.

lib/ holds BouncyCastle (bcprov, bctls, bcutil; jdk15to18 builds) for TLS 1.2/1.3: Android 4.4 has no
AES-GCM or ChaCha20, which most HTTPS servers now require. R8 keeps only the parts the package uses.
"""
from __future__ import annotations

import os
import re
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src"
TEST = ROOT / "test"
PKG = ROOT / "package"
BUILD = ROOT / "build"
DIST = ROOT / "dist"
LIB = ROOT / "lib"
PKG_ID = "garage.field"
MIN_API = 19
TEXT_SUFFIXES = (".sh", ".data", ".pem", ".txt", ".md")


def die(msg: str) -> None:
    raise SystemExit("build: " + msg)


def run(cmd: list, **kw) -> None:
    print("  $", " ".join(str(c) for c in cmd))
    r = subprocess.run([str(c) for c in cmd], **kw)
    if r.returncode != 0:
        die(f"{Path(str(cmd[0])).name} exited {r.returncode}")


def version_key(p: Path):
    return [int(x) if x.isdigit() else x for x in re.split(r"[.-]", p.name)]


def find_sdk() -> Path:
    for v in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(v) and Path(os.environ[v]).is_dir():
            return Path(os.environ[v])
    local = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"
    if local.is_dir():
        return local
    die("Android SDK not found: set ANDROID_HOME")


def find_platform(sdk: Path) -> Path:
    plats = [p for p in (sdk / "platforms").glob("android-*") if (p / "android.jar").is_file()]
    if not plats:
        die(f"no platforms/android-*/android.jar under {sdk}")
    return max(plats, key=lambda p: int(re.sub(r"\D", "", p.name) or 0))


def find_d8(sdk: Path) -> Path:
    name = "d8.bat" if os.name == "nt" else "d8"
    tools = sorted((p for p in (sdk / "build-tools").glob("*") if (p / name).is_file()), key=version_key)
    if not tools:
        die(f"no build-tools/*/{name} under {sdk}")
    return tools[-1] / name


def lib_jars() -> list:
    jars = sorted(LIB.glob("*.jar"))
    for need in ("bcprov-", "bctls-", "bcutil-"):
        if not any(j.name.startswith(need) for j in jars):
            die(f"lib/{need}*.jar is missing (BouncyCastle jdk15to18, from Maven Central)")
    return jars


def find_jdk_tool(name: str) -> Path:
    exe = name + (".exe" if os.name == "nt" else "")
    if os.environ.get("JAVA_HOME"):
        p = Path(os.environ["JAVA_HOME"]) / "bin" / exe
        if p.is_file():
            return p
    p = shutil.which(name)
    if not p:
        die(f"{name} not found: install a JDK or set JAVA_HOME")
    return Path(p)


# ---- API level check ---------------------------------------------------------------------------
# javac only knows the newest android.jar, so a call added after KitKat would compile and then
# fail on the head unit with NoSuchMethodError. The SDK's api-versions.xml says when each class,
# method and field arrived; every reference in the compiled classes is checked against it.

def class_refs(data: bytes):
    """(kind, owner, name+descriptor) for each class, method and field a class file refers to."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        return
    n = struct.unpack(">H", data[8:10])[0]
    pool: list = [None] * n
    i, at = 1, 10
    while i < n:
        tag = data[at]
        if tag == 1:
            ln = struct.unpack(">H", data[at + 1:at + 3])[0]
            pool[i] = ("utf8", data[at + 3:at + 3 + ln].decode("utf-8", "replace"))
            at += 3 + ln
        elif tag in (3, 4):
            at += 5
        elif tag in (5, 6):
            at += 9
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            pool[i] = ("ref1", tag, struct.unpack(">H", data[at + 1:at + 3])[0])
            at += 3
        elif tag in (9, 10, 11, 12, 17, 18):
            a, b = struct.unpack(">HH", data[at + 1:at + 5])
            pool[i] = ("ref2", tag, a, b)
            at += 5
        elif tag == 15:
            at += 4
        else:
            die(f"unknown constant pool tag {tag}")
        i += 1

    def utf(k):
        return pool[k][1]

    for e in pool:
        if not e:
            continue
        if e[0] == "ref1" and e[1] == 7:
            name = utf(e[2])
            while name.startswith("["):
                name = name[1:]
            if name.startswith("L") and name.endswith(";"):
                name = name[1:-1]
            if len(name) > 1:
                yield ("class", name, "")
        elif e[0] == "ref2" and e[1] in (9, 10, 11):
            owner = utf(pool[e[2]][2])
            nt = pool[e[3]]
            nm, desc = utf(nt[2]), utf(nt[3])
            yield ("field" if e[1] == 9 else "method", owner, nm if e[1] == 9 else nm + desc)


def load_api(xml_path: Path):
    classes = {}
    for _, el in ET.iterparse(xml_path):
        if el.tag != "class":
            continue
        since = int(el.get("since", "1"))
        members, supers = {}, []
        for ch in el:
            if ch.tag in ("method", "field"):
                members[ch.get("name")] = int(ch.get("since", since))
            elif ch.tag in ("extends", "implements"):
                supers.append(ch.get("name"))
        classes[el.get("name")] = (since, members, supers)
        el.clear()
    return classes


def member_since(api, owner: str, member: str, seen=None):
    seen = seen or set()
    if owner in seen or owner not in api:
        return None
    seen.add(owner)
    since, members, supers = api[owner]
    if member in members:
        return members[member]
    found = [s for s in (member_since(api, sup, member, seen) for sup in supers) if s is not None]
    return min(found) if found else None


def check_api(classes_dir: Path, xml_path: Path) -> None:
    if not xml_path.is_file():
        print(f"  (no {xml_path.name}; API {MIN_API} check skipped)")
        return
    api = load_api(xml_path)
    ours = {p.relative_to(classes_dir).with_suffix("").as_posix() for p in classes_dir.rglob("*.class")}
    problems = set()
    for cf in classes_dir.rglob("*.class"):
        who = cf.relative_to(classes_dir).with_suffix("").as_posix()
        for kind, owner, member in class_refs(cf.read_bytes()):
            if owner in ours or owner.startswith("["):     # an array's clone() and Object methods
                continue
            if owner not in api:
                problems.add(f"{who}: {owner} is not public API")
                continue
            if api[owner][0] > MIN_API:
                problems.add(f"{who}: {owner} needs API {api[owner][0]}")
            if kind == "class":
                continue
            s = member_since(api, owner, member)
            if s is None:
                problems.add(f"{who}: {owner}.{member} is not public API")
            elif s > MIN_API:
                problems.add(f"{who}: {owner}.{member} needs API {s}")
    if problems:
        die("calls Android 4.4 does not have:\n    " + "\n    ".join(sorted(problems)))
    print(f"  every framework reference exists on API {MIN_API}")


# ---- steps -------------------------------------------------------------------------------------

def compile_java(javac: Path, android_jar: Path, out: Path) -> None:
    srcs = sorted(SRC.rglob("*.java"))
    out.mkdir(parents=True)
    # -bootclasspath: java.* resolves against Android's own core library, not the JDK's
    # -deprecation: deprecated on API 34 is required on 19 (Looper.prepareMainLooper, onStatusChanged)
    run([javac, "-source", "8", "-target", "8", "-bootclasspath", android_jar, "-classpath",
         os.pathsep.join(str(j) for j in lib_jars()), "-encoding", "UTF-8",
         "-Xlint:all,-options,-deprecation", "-Werror", "-g:source,lines", "-d", out] + srcs)


R8_RULES = """
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod
-keep class com.beamwerks.garage.** { *; }
"""


def shrink(d8: Path, android_jar: Path, classes: Path, out_dir: Path) -> None:
    """Our classes plus the BouncyCastle code they reach, as class files (checked, then dexed)."""
    app = BUILD / "app.jar"
    with zipfile.ZipFile(app, "w", zipfile.ZIP_DEFLATED) as z:
        for p in sorted(classes.rglob("*.class")):
            z.write(p, p.relative_to(classes).as_posix())
    rules = BUILD / "r8-rules.pro"
    rules.write_text(R8_RULES.lstrip(), "utf-8")
    # the jars' own manifests and signatures have no place in the output
    libs = []
    for j in lib_jars():
        bare = BUILD / "lib" / j.name
        bare.parent.mkdir(exist_ok=True)
        with zipfile.ZipFile(j) as zi, zipfile.ZipFile(bare, "w", zipfile.ZIP_DEFLATED) as zo:
            for n in zi.namelist():
                if n.endswith(".class") and not n.startswith("META-INF/"):
                    zo.writestr(n, zi.read(n))
        libs.append(bare)
    shrunk = BUILD / "shrunk.jar"
    r8_jar = d8.parent / "lib" / "d8.jar"
    if not r8_jar.is_file():
        die(f"{r8_jar} not found (R8 ships in build-tools/*/lib/d8.jar)")
    run([find_jdk_tool("java"), "-cp", r8_jar, "com.android.tools.r8.R8", "--release", "--classfile",
         "--lib", android_jar, "--pg-conf", rules, "--output", shrunk, app] + libs)
    out_dir.mkdir(parents=True)
    with zipfile.ZipFile(shrunk) as z:
        names = [n for n in z.namelist() if n.endswith(".class")]
        for n in names:
            if ".." in n or n.startswith("/"):
                die(f"odd path in {shrunk.name}: {n}")
        z.extractall(out_dir, names)
    bc = sum(1 for n in names if n.startswith("org/bouncycastle/"))
    print(f"  {len(names)} classes kept, {bc} of them BouncyCastle")


def dex(d8: Path, android_jar: Path, classes_jar: Path, jar: Path) -> None:
    dexdir = BUILD / "dex"
    dexdir.mkdir(parents=True)
    run([d8, "--release", "--min-api", MIN_API, "--lib", android_jar, "--output", dexdir, classes_jar])
    dexes = sorted(dexdir.glob("*.dex"))
    if [p.name for p in dexes] != ["classes.dex"]:
        die(f"d8 made {[p.name for p in dexes]}, expected one classes.dex")
    with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(dexes[0], "classes.dex")


def stage(pkg: Path) -> None:
    shutil.copytree(PKG, pkg, ignore=shutil.ignore_patterns(".*", "garage.jar"))
    for p in pkg.rglob("*"):
        if p.is_file() and p.suffix in TEXT_SUFFIXES:
            b = p.read_bytes()
            fixed = b.replace(b"\r\n", b"\n")
            if fixed != b:
                p.write_bytes(fixed)
            if p.suffix == ".sh" and not fixed.startswith(b"#!/system/bin/sh\n"):
                die(f"{p.relative_to(pkg)} must start with #!/system/bin/sh")


def descriptor_version(pkg: Path) -> str:
    m = re.search(r"^package-version=(\S+)", (pkg / "NEMESIS.data").read_text("utf-8"), re.M)
    return m.group(1) if m else "?"


def check_version() -> None:
    """Main.VERSION goes in the log; it has to say the same as the descriptor."""
    want = descriptor_version(ROOT / "package")
    m = re.search(r'static final String VERSION = "([^"]*)";',
                  (SRC / "com" / "beamwerks" / "garage" / "Main.java").read_text("utf-8"))
    if not m or m.group(1) != want:
        die(f"Main.VERSION is {m.group(1) if m else 'missing'}, package-version is {want}: make them match")


def usb_layout(zip_path: Path) -> None:
    usb = DIST / "usb"
    (usb / "packages").mkdir(parents=True)
    shutil.copy2(zip_path, usb / "packages" / zip_path.name)
    (usb / "NEMESIS.data").write_bytes(
        f"[nemesis]\nversion=1.0\ntype=install\npath=packages/{zip_path.name}\n".encode("ascii"))


def run_tests(javac: Path, android_jar: Path) -> None:
    java = find_jdk_tool("java")
    out = BUILD / "test-classes"
    out.mkdir(parents=True)
    srcs = sorted(SRC.rglob("*.java")) + sorted(TEST.rglob("*.java"))
    libs = [str(j) for j in lib_jars()]
    # android.jar only to compile GpsKeeper, which the host tests never load
    run([javac, "--release", "8", "-cp", os.pathsep.join([str(android_jar)] + libs), "-encoding", "UTF-8",
         "-Xlint:all,-options,-deprecation", "-d", out] + srcs)
    env = dict(os.environ, GARAGE_ROOTS=str(PKG / "roots.pem"))
    run([java, "-cp", os.pathsep.join([str(out)] + libs), "com.beamwerks.garage.Tests", TEST / "fixtures"], env=env)


def main() -> None:
    sys.stdout.reconfigure(line_buffering=True)
    want_tests = "test" in sys.argv[1:]
    sdk = find_sdk()
    plat = find_platform(sdk)
    android_jar = plat / "android.jar"
    d8 = find_d8(sdk)
    javac = find_jdk_tool("javac")
    print(f"SDK {sdk}\n  {plat.name}, {d8.parent.name} d8, {javac}")
    check_version()

    if BUILD.exists():
        shutil.rmtree(BUILD)
    if DIST.exists():
        shutil.rmtree(DIST)
    BUILD.mkdir()
    DIST.mkdir()

    print("compile")
    compile_java(javac, android_jar, BUILD / "classes")
    print("shrink")
    shrink(d8, android_jar, BUILD / "classes", BUILD / "shrunk")
    print(f"check API {MIN_API}")
    check_api(BUILD / "shrunk", plat / "data" / "api-versions.xml")
    print("stage")
    pkg = BUILD / "pkg"
    stage(pkg)
    print("dex")
    dex(d8, android_jar, BUILD / "shrunk.jar", pkg / "garage.jar")
    print("package")
    zip_path = DIST / f"{PKG_ID}.zip"
    run([sys.executable, ROOT / "tools" / "make_nemesis_package.py", pkg, "-o", zip_path])
    usb_layout(zip_path)
    if want_tests:
        print("test")
        run_tests(javac, android_jar)
    print(f"\nAuto Garage Opener {descriptor_version(pkg)}:\n  {zip_path}\n  {DIST / 'usb'}  (copy its contents to a USB stick)")


if __name__ == "__main__":
    main()

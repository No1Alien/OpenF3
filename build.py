#!/usr/bin/env python3
"""Build & test OpenF3 using local JDK 17 + Android SDK 35 + build-tools 35.0.0 (no Gradle)."""

import json
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
WORKSPACE = ROOT.parent
BUILD = ROOT / "build"


def find_sdk_roots():
    roots = []
    for env_key in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        val = os.environ.get(env_key)
        if val:
            roots.append(Path(val).expanduser())
    roots.extend([
        Path.home() / "Android/Sdk",
        Path("/opt/android-sdk"),
        Path("/usr/lib/android-sdk"),
        Path.home() / "Library/Android/sdk",
    ])
    return roots


def find_android_jar() -> Path:
    if os.environ.get("ANDROID_JAR"):
        return Path(os.environ["ANDROID_JAR"]).expanduser()
    for root in find_sdk_roots():
        for api in ("android-35", "android-34", "android-36"):
            cand = root / "platforms" / api / "android.jar"
            if cand.exists():
                return cand
    return Path.home() / "Android/Sdk/platforms/android-35/android.jar"


def find_build_tools() -> Path:
    if os.environ.get("BUILD_TOOLS"):
        return Path(os.environ["BUILD_TOOLS"]).expanduser()
    for root in find_sdk_roots():
        bt_root = root / "build-tools"
        if bt_root.is_dir():
            versions = sorted([p for p in bt_root.iterdir() if p.is_dir() and (p / "aapt2").exists()], reverse=True)
            if versions:
                return versions[0]
    return Path("/opt/android-sdk/build-tools/35.0.0")


def find_jdk_bin() -> Path:
    if os.environ.get("JDK_BIN"):
        return Path(os.environ["JDK_BIN"]).expanduser()
    cands = []
    if os.environ.get("JAVA_HOME"):
        cands.append(Path(os.environ["JAVA_HOME"]).expanduser() / "bin")
    cands.extend([
        Path("/usr/lib/jvm/java-17-openjdk/bin"),
        Path("/usr/lib/jvm/default/bin"),
    ])
    for c in cands:
        if (c / "javac").exists():
            return c
    which = shutil.which("javac")
    return Path(which).resolve().parent if which else Path("/usr/lib/jvm/java-17-openjdk/bin")


ANDROID_JAR = find_android_jar()
BUILD_TOOLS = find_build_tools()
JDK_BIN = find_jdk_bin()
KEY_JSON = WORKSPACE / ".pairing_key.json"
KEYSTORE = Path(os.environ.get("OPENF3_KEYSTORE", str(BUILD / "openf3.jks"))).expanduser()
KEYSTORE_PASS = os.environ.get("OPENF3_KEYSTORE_PASS", "android")
KEY_ALIAS = os.environ.get("OPENF3_KEY_ALIAS", "openf3")
KEY_PASS = os.environ.get("OPENF3_KEY_PASS", KEYSTORE_PASS)
OUT_APK = Path(os.environ.get("OPENF3_OUT_APK", str(BUILD / "OpenF3-debug.apk"))).expanduser()


def run(args, env=None):
    r = subprocess.run([str(x) for x in args], capture_output=True, text=True, env=env)
    if r.returncode != 0:
        print(r.stdout)
        print(r.stderr, file=sys.stderr)
        raise SystemExit(r.returncode)
    if r.stderr.strip():
        print(r.stderr.strip())
    return r.stdout


def run_tests():
    tdir = BUILD / "tests"
    shutil.rmtree(tdir, ignore_errors=True)
    tdir.mkdir(parents=True)
    srcs = [
        ROOT / "src/dev/openf3/app/proto/Encryption2.java",
        ROOT / "src/dev/openf3/app/proto/FrameBuffer.java",
        ROOT / "tests/CryptoTest.java",
    ]
    run([JDK_BIN / "javac", "--release", "11", "-d", tdir, *srcs])
    out = run([JDK_BIN / "java", "-cp", tdir, "CryptoTest"])
    print(out.strip())


def gen_build_defaults(gen_dir: Path):
    mac = ""
    bt_name = ""
    serial = ""
    key_hex = ""
    if KEY_JSON.exists() and "--no-seed" not in sys.argv:
        data = json.loads(KEY_JSON.read_text())
        if data:
            mac, entry = next(iter(data.items()))
            bt_name = entry.get("name", "")
            serial = entry.get("serial", bt_name)
            key_hex = entry.get("password_hex", "")
            print(f"Seeding local debug defaults from .pairing_key.json ({mac} / {serial})")
    pkg_dir = gen_dir / "dev" / "openf3" / "app"
    pkg_dir.mkdir(parents=True, exist_ok=True)
    (pkg_dir / "BuildDefaults.java").write_text(
        "package dev.openf3.app;\n"
        "public final class BuildDefaults {\n"
        "    private BuildDefaults() {}\n"
        f'    public static final String MAC = "{mac}";\n'
        f'    public static final String BT_NAME = "{bt_name}";\n'
        f'    public static final String SERIAL = "{serial}";\n'
        f'    public static final String PAIRING_KEY_HEX = "{key_hex}";\n'
        "}\n"
    )


def build_apk():
    if not ANDROID_JAR.exists():
        raise SystemExit(f"Missing {ANDROID_JAR}")
    if not (BUILD_TOOLS / "aapt2").exists():
        raise SystemExit(f"Missing build-tools at {BUILD_TOOLS}")

    java_env = os.environ.copy()
    java_env["JAVA_HOME"] = str(JDK_BIN.parent)
    java_env["PATH"] = f"{JDK_BIN}:{java_env.get('PATH', '')}"

    gen_dir = BUILD / "gen"
    classes_dir = BUILD / "classes"
    dex_dir = BUILD / "dex"
    for d in (gen_dir, classes_dir, dex_dir):
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir(parents=True)

    gen_build_defaults(gen_dir)

    res_zip = BUILD / "res.zip"
    unsigned_apk = BUILD / "unsigned.apk"
    aligned_apk = BUILD / "aligned.apk"
    app_jar = BUILD / "app.jar"

    # 1. Compile & link resources (emits R.java)
    run([BUILD_TOOLS / "aapt2", "compile", "--dir", ROOT / "res", "-o", res_zip])
    run([
        BUILD_TOOLS / "aapt2", "link",
        "-o", unsigned_apk,
        "-I", ANDROID_JAR,
        "--manifest", ROOT / "AndroidManifest.xml",
        "--java", gen_dir,
        "--min-sdk-version", "26",
        "--target-sdk-version", "35",
        res_zip,
    ])

    # 2. Compile Java sources
    java_files = sorted(list((ROOT / "src").rglob("*.java")) + list(gen_dir.rglob("*.java")))
    run([
        JDK_BIN / "javac",
        "--release", "11",
        "-encoding", "UTF-8",
        "-Xlint:-deprecation",
        "-cp", ANDROID_JAR,
        "-d", classes_dir,
        *java_files,
    ])

    # 3. Package jar + dex with d8
    with zipfile.ZipFile(app_jar, "w") as z:
        for p in sorted(classes_dir.rglob("*.class")):
            z.write(p, p.relative_to(classes_dir))
    run([
        BUILD_TOOLS / "d8",
        "--release",
        "--min-api", "26",
        "--lib", ANDROID_JAR,
        "--output", dex_dir,
        app_jar,
    ], env=java_env)

    # 4. Append classes.dex stored uncompressed (best practice for ART)
    with zipfile.ZipFile(unsigned_apk, "a") as z:
        for dex in sorted(dex_dir.glob("*.dex")):
            z.write(dex, dex.name, compress_type=zipfile.ZIP_STORED)

    # 5. Zipalign
    run([BUILD_TOOLS / "zipalign", "-f", "-p", "4", unsigned_apk, aligned_apk])

    # 6. Sign & verify
    if not KEYSTORE.exists():
        KEYSTORE.parent.mkdir(parents=True, exist_ok=True)
        run([
            JDK_BIN / "keytool", "-genkeypair",
            "-keystore", KEYSTORE,
            "-storepass", KEYSTORE_PASS,
            "-keypass", KEY_PASS,
            "-alias", KEY_ALIAS,
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "3650",
            "-dname", "CN=OpenF3 Local",
        ])
    OUT_APK.parent.mkdir(parents=True, exist_ok=True)
    run([
        BUILD_TOOLS / "apksigner", "sign",
        "--v4-signing-enabled", "false",
        "--ks", KEYSTORE,
        "--ks-pass", f"pass:{KEYSTORE_PASS}",
        "--key-pass", f"pass:{KEY_PASS}",
        "--ks-key-alias", KEY_ALIAS,
        "--out", OUT_APK,
        aligned_apk,
    ], env=java_env)
    verify_out = run([BUILD_TOOLS / "apksigner", "verify", "--verbose", OUT_APK], env=java_env)
    print(verify_out.strip().splitlines()[0])
    print(f"APK built: {OUT_APK} ({OUT_APK.stat().st_size:,} bytes)")


def main():
    BUILD.mkdir(parents=True, exist_ok=True)
    if "--test-only" in sys.argv:
        run_tests()
        return
    run_tests()
    build_apk()


if __name__ == "__main__":
    main()

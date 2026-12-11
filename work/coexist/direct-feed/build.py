"""Build the loader-free, signed 9.4.0 coexist client from its verified baseline."""
import argparse
import copy
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

from baseline_profile import PROFILE_ASSETS, build_profiles


SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parent
PROJECT = ROOT / "filter-project"
APP = PROJECT / "app/src/main/java/dev/tongyu/bilifilter"
ENGINE = PROJECT / "engine/src/main/kotlin/dev/tongyu/bilifilter/engine"
# The 0.2.2 audit imports these paths for byte-for-byte checks of its archived companion.
STAGE = PROJECT / "work/sdk-build/offline-release"
RULES = STAGE / "BiliFilter-debug.apk"
sys.path.insert(0, str(ROOT))
from validate_pair import BUILD_TOOLS, CERT, JDK, cert, sha

SDK = Path(os.getenv("BILIFILTER_SDK", r"C:\Program Files (x86)\Android\android-sdk"))
ANDROID = SDK / "platforms/android-35/android.jar"
KOTLIN = Path(os.getenv("BILIFILTER_KOTLIN", r"D:\ASR\plugins\Kotlin\kotlinc"))
JAVA = JDK / "bin/java.exe"
JAVAC = JDK / "bin/javac.exe"
BASE = ROOT / "client-base.apk"
BASE_SHA = "987ddcdddd0c3a43e8e0378aae72cc925c5478cc70eadd389ada877ab3adbf0b"
CLIENT = "02-BiliFilter-Client-9.4.0-DirectFeed-R2.apk"
RULES_VERSION = re.search(r'versionName\s*=\s*"([^"]+)"', (PROJECT / "app/build.gradle.kts").read_text("utf-8"))[1]
RULES_NAME = f"01-BiliFilter-Rules-{RULES_VERSION}-Coexist.apk"
CHANGED = ["classes11.dex", "classes15.dex", "classes21.dex"]
V1_SIGNATURE = {"META-INF/ANDROIDD.SF", "META-INF/ANDROIDD.RSA", "META-INF/MANIFEST.MF"}
KOTLIN_FILES = [
    SOURCE / "Feed940.kt", SOURCE / "ProviderOnly.kt",
    *[APP / "hook" / f for f in ("HomeBatch.kt", "HomeHook.kt", "StoryItems.kt", "StoryHook.kt",
                                   "FeedPoints.kt", "KnownBili940.kt")],
    *[APP / "config" / f for f in ("ConfigClient.kt", "RuleStore.kt", "RuntimeStatus.kt")],
    ENGINE / "FilterEngine.kt", ENGINE / "CircuitBreaker.kt",
]


def run(*args):
    subprocess.run([str(a) for a in args], check=True)


def cp(*items):
    return os.pathsep.join(map(str, items))


def member_digest(archive, name):
    with archive.open(name) as stream:
        return hashlib.file_digest(stream, "sha256").digest()


def tools_cp():
    lib = SDK / "cmdline-tools/latest/lib/external/com"
    smali = sorted((lib / "android/tools/smali").rglob("*.jar"))
    guava, = (lib / "google/guava").rglob("guava-*-jre.jar")
    failure, = (lib / "google/guava").rglob("failureaccess-*.jar")
    return cp(*smali, guava, failure)


def compile_sources(work):
    module = work / "feed.jar"
    run(JAVA, "-Xmx1200m", "-cp", KOTLIN / "lib/*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-kotlin-home", KOTLIN, "-language-version", "2.1", "-api-version", "2.1", "-jvm-target", "1.8",
        "-cp", ANDROID, "-d", module, *KOTLIN_FILES)
    kept = work / "direct.pro"
    kept.write_text("-keep class dev.tongyu.bilifilter.hook.Feed940 { public static *; }\n"
                    "-repackageclasses dev.tongyu.bilifilter.direct.internal\n", encoding="ascii")
    dex = work / "helper"
    dex.mkdir(exist_ok=True)
    run(JAVA, "-Xmx1500m", "-cp", BUILD_TOOLS / "lib/d8.jar", "com.android.tools.r8.R8", "--release",
        "--min-api", "24", "--lib", ANDROID, "--pg-conf", kept, "--output", dex, module,
        KOTLIN / "lib/kotlin-stdlib.jar",
        KOTLIN / "lib/annotations-13.0.jar")
    return dex / "classes.dex"


def integrate(work):
    old, new = work / "base", work / "new"
    old.mkdir(exist_ok=True)
    new.mkdir(exist_ok=True)
    with zipfile.ZipFile(BASE) as base:
        for name in CHANGED:
            (old / name).write_bytes(base.read(name))
    classes = work / "builder"
    classes.mkdir(exist_ok=True)
    libraries = tools_cp()
    run(JAVAC, "--release", "17", "-encoding", "UTF-8", "-cp", libraries, "-d", classes,
        SOURCE / "BuildFeed940.java")
    run(JAVA, "-Xmx1300m", "-cp", cp(classes, libraries), "BuildFeed940", old, new)
    return new


def assemble(work, helper, changed):
    unsigned, aligned, signed = [work / n for n in ("unsigned.apk", "aligned.apk", CLIENT)]
    replacements = {name: changed / name for name in CHANGED}
    replacements.update(build_profiles(work, BASE, replacements, helper, JAVA, SDK))
    with zipfile.ZipFile(BASE) as old, zipfile.ZipFile(unsigned, "w") as out:
        assert "classes31.dex" not in old.namelist()
        for item in old.infolist():
            source = replacements[item.filename].open("rb") if item.filename in replacements else old.open(item)
            with source, out.open(copy.copy(item), "w") as dest:
                shutil.copyfileobj(source, dest, 1 << 20)
        dex_info = copy.copy(old.getinfo("classes30.dex"))
        dex_info.filename = "classes31.dex"
        with out.open(dex_info, "w") as dest:
            dest.write(helper.read_bytes())
    run(BUILD_TOOLS / "zipalign.exe", "-f", "-P", "16", "4", unsigned, aligned)
    run(JAVA, "-jar", BUILD_TOOLS / "lib/apksigner.jar", "sign", "--ks", ROOT / "filter-project/work/sdk-build/debug.keystore",
        "--ks-key-alias", "androiddebugkey", "--ks-pass", "pass:android", "--key-pass", "pass:android",
        "--v1-signing-enabled", "true", "--v4-signing-enabled", "false", "--alignment-preserved", "true", "--out", signed, aligned)
    return signed


def verify_archive(signed, helper, changed, rules):
    assert cert(signed) == CERT and cert(rules) == CERT
    run(BUILD_TOOLS / "zipalign.exe", "-c", "-P", "16", "4", signed)
    with zipfile.ZipFile(BASE) as base, zipfile.ZipFile(signed) as out:
        names = out.namelist()
        assert len(names) == len(set(names)) and set(names) == set(base.namelist()) | {"classes31.dex"}
        assert all("lspatch" not in name.lower() for name in names)
        for old in base.infolist():
            name = old.filename
            if name in V1_SIGNATURE:
                continue  # The APK signer regenerates the JAR digests for the modified DEX files.
            if name in PROFILE_ASSETS:
                expected = bytes.fromhex(sha(signed.parent / 'startup-profile' / Path(name).name))
            else:
                expected = bytes.fromhex(sha(changed / name)) if name in CHANGED else member_digest(base, name)
            assert member_digest(out, name) == expected and out.getinfo(name).compress_type == old.compress_type, name
        assert member_digest(out, "classes31.dex") == bytes.fromhex(sha(helper))
        assert out.testzip() is None
        print("All baseline entries compared, including manifest, resources and",
              sum(n.startswith("lib/") and n.endswith(".so") for n in names), "native libraries.", flush=True)


def deliver(work, signed, rules, target):
    files = sorted(set([*KOTLIN_FILES, *SOURCE.glob("*.java"), *SOURCE.glob("*.py"),
                        *SOURCE.glob("*.kt"), ROOT / "validate_pair.py", ROOT / "prepare_client.py",
                        PROJECT / "work/dexinspect.py", *[PROJECT / "work/sdk-build" / name for name in
                        ("assemble-verify.py", "compile-module.ps1", "r8.pro")]]))
    staged = work / "release.zip"
    with zipfile.ZipFile(staged, "w", zipfile.ZIP_DEFLATED, compresslevel=4) as out:
        out.write(rules, RULES_NAME)
        out.write(signed, CLIENT)
        for path in files:
            out.write(path, "build/" + path.relative_to(ROOT).as_posix())
        with zipfile.ZipFile(rules.parent / "BiliFilter-source.zip") as sources:
            for name in sources.namelist():
                bundled = "build/filter-project/" + name.removeprefix("BiliFilter/")
                if bundled not in out.NameToInfo:
                    out.writestr(bundled, sources.read(name))
    with zipfile.ZipFile(staged) as delivery:
        assert delivery.testzip() is None and member_digest(delivery, CLIENT) == bytes.fromhex(sha(signed))
        assert member_digest(delivery, RULES_NAME) == bytes.fromhex(sha(rules))
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists():
        raise FileExistsError(target)
    shutil.copyfile(staged, target)
    assert sha(target) == sha(staged)
    print("Release verified", target.name, target.stat().st_size, sha(target), flush=True)


def build(work, target):
    if sha(BASE) != BASE_SHA or cert(BASE) != CERT:
        raise ValueError("Use the signed 9.4.0 coexist baseline")
    rules_stage = work / "rules"
    subprocess.run(["pwsh", "-NoProfile", "-File", PROJECT / "work/sdk-build/compile-module.ps1"],
                   env={**os.environ, "BILIFILTER_RULES_STAGE": str(rules_stage)}, check=True)
    rules = rules_stage / "BiliFilter-debug.apk"
    helper = compile_sources(work)
    changed = integrate(work)
    signed = assemble(work, helper, changed)
    verify_archive(signed, helper, changed, rules)
    run(sys.executable, SOURCE / "verify.py", work)
    deliver(work, signed, rules, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path)
    parser.add_argument("--out", type=Path, default=ROOT.parent.parent / "outputs/BiliFilter-9.4.0-Coexist-DirectFeed-R2.zip")
    args = parser.parse_args()
    if args.work:
        args.work.mkdir(parents=True, exist_ok=True)
        build(args.work.resolve(), args.out.resolve())
    else:
        with tempfile.TemporaryDirectory(prefix="bilifilter-feed-") as tmp:
            build(Path(tmp), args.out.resolve())

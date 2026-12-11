"""Offline regressions for the signed feed client and its pre-optimization JVM code."""
from pathlib import Path
import re
import sys
import zipfile

import build as b
sys.path.insert(0, str(b.PROJECT / "work"))
from dexinspect import Dex


def runtime_tests(work):
    tests = work / "qa"
    tests.mkdir(exist_ok=True)
    log = tests / "Log.java"
    log.write_text("package android.util; public class Log {"
                   "public static int d(String t,String m){return 0;}"
                   "public static int d(String t,String m,Throwable e){return 0;}"
                   "public static int w(String t,String m,Throwable e){return 0;}}", encoding="ascii")
    klass = b.cp(tests, work / "feed.jar", b.KOTLIN / "lib/kotlin-stdlib.jar", b.ANDROID)
    b.run(b.JAVAC, "--release", "17", "-encoding", "UTF-8", "-cp", klass, "-d", tests, log,
          b.SOURCE / "FeedRegression.java")
    b.run(b.JAVA, "-cp", klass, "FeedRegression")


def audit_host(work):
    tests = work / "audit"
    tests.mkdir(exist_ok=True)
    dependencies = b.tools_cp()
    b.run(b.JAVAC, "--release", "17", "-encoding", "UTF-8", "-cp", dependencies, "-d", tests, b.SOURCE / "VerifyFeed940.java")
    b.run(b.JAVA, "-Xmx1500m", "-cp", b.cp(tests, dependencies), "VerifyFeed940", work)


def dex_checks(work):
    with zipfile.ZipFile(work / b.CLIENT) as apk:
        for name in b.CHANGED:
            assert apk.read(name) == (work / "new" / name).read_bytes(), name
        raw = apk.read("classes31.dex")
        assert raw == (work / "helper/classes.dex").read_bytes()
        helper = Dex(raw)
        definitions = {c for c, *_ in helper.defs()}
        assert all(c.startswith("Ldev/tongyu/bilifilter/") for c in definitions)
        assert all(not any(s in c.lower() for s in ["lsposed", "xposed", "dexkit", "lspatch"]) for c in helper.types)
        for name in apk.namelist():
            if name == "classes31.dex" or not re.fullmatch(r"classes\d*\.dex", name):
                continue
            dex = Dex(apk.read(name))
            assert definitions.isdisjoint(c for c, *_ in dex.defs()), name
        with zipfile.ZipFile(b.ANDROID) as jar:
            android = {"L" + n[:-6] + ";" for n in jar.namelist() if n.endswith(".class")}
        external = {t.lstrip("[") for t in helper.types if t.lstrip("[").startswith("L")} - definitions
        missing = {t for t in external - android if not t.startswith("Ldalvik/annotation/")}
        assert not missing, sorted(missing)
        print(f"Linked {len(definitions)} local filter classes with no new native or unresolved dependencies.", flush=True)


if __name__ == "__main__":
    work = Path(sys.argv[1]).resolve()
    runtime_tests(work)
    audit_host(work)
    dex_checks(work)

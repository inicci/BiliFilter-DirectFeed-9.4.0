"""Build DirectFeed on the pinned stock archive, retaining the on-disk layout of unchanged entries."""
import argparse
from pathlib import Path
import shutil
import sys
import zipfile

import build_native as native
import verify_native

b = native.base
sys.path.insert(0, str(native.HERE.parents[1] / "identity-qa"))
from build_r1_original_id_trial import add_rules_query
from build_r1_resource_trial import add_channel, signing, STOCK_CERT, VERIFIED_SHA256
from prepare_client import CLIENT, OFFICIAL, SETTINGS, clone_manifest
from validate_pair import manifest

HOST_NAME = "DirectFeed-9.4.0-OriginalID-QA.apk"
COEXIST_NAME = "DirectFeed-9.4.0-Coexist-Layout-QA.apk"


def original_sources(folder, stock):
    folder.mkdir(exist_ok=True)
    rules = b.APP / "config/RuleStore.kt"
    known = b.APP / "hook/KnownBili940.kt"
    replacements = {}
    for source in (rules, known, native.HERE / "AndroidManifest.xml"):
        content = source.read_text("utf-8-sig")
        if content.count(CLIENT) != 1:
            raise ValueError(f"Expected exactly one host name in {source.name}")
        content = content.replace(CLIENT, OFFICIAL)
        if source == known:
            if b.BASE_SHA not in content or "213977802L" not in content:
                raise ValueError("Unknown DEX scanner profile")
            content = content.replace(b.BASE_SHA, VERIFIED_SHA256).replace("213977802L", f"{stock.stat().st_size}L")
        updated = folder / source.name
        updated.write_text(content, "utf-8")
        replacements[source] = updated
    return replacements


def check_result(stock, result, changes, companion, stage, coexist):
    if signing(result, b.CERT) != {"v2", "v3"} or b.cert(companion) != b.CERT:
        raise ValueError("Unexpected project signing identity or schemes")
    b.run(b.BUILD_TOOLS / "zipalign.exe", "-c", "-P", "16", "4", result)
    with zipfile.ZipFile(stock) as before, zipfile.ZipFile(result) as after:
        if len(after.namelist()) != len(set(after.namelist())) or set(after.namelist()) != set(before.namelist()) | {"classes31.dex"}:
            raise ValueError("Unexpected entries in original-ID host")
        count = 0
        for old in before.infolist():
            name = old.filename
            new = after.getinfo(name)
            if name in changes:
                if after.read(name) != changes[name].read_bytes():
                    raise ValueError(f"Incorrect replacement for {name}")
            else:
                if (old.header_offset, old.compress_type, old.compress_size) != (new.header_offset, new.compress_type, new.compress_size):
                    raise ValueError(f"Unexpected layout change in {name}")
                if b.member_digest(before, name) != b.member_digest(after, name):
                    raise ValueError(f"Unexpected payload change in {name}")
                count += 1
        if after.read("classes31.dex") != changes["classes31.dex"].read_bytes() or after.testzip() is not None:
            raise ValueError("New DEX or ZIP integrity check failed")
        # AAPT on Windows may not accept a Unicode absolute path.
        probe = stage / "original-manifest.apk"
        with zipfile.ZipFile(probe, "w") as mini:
            mini.writestr("AndroidManifest.xml", before.read("AndroidManifest.xml"))
        print(f"Verified {count} unmodified ZIP entries and offsets, including all native libraries.", flush=True)
    def declarations(path):
        return [(e.tag, e.parent.tag if e.parent else "", e.attrs) for e in manifest(path)]
    actual = declarations(result)
    query = ("package", "queries", {"name": SETTINGS})
    if actual.count(query) != 1:
        raise ValueError("Missing companion query")
    host = CLIENT if coexist else OFFICIAL
    if coexist:
        # Check against the independently built, device-tested coexistence manifest.
        expected = declarations(b.ROOT / "client-base.apk")
    else:
        actual.remove(query)
        expected = declarations(probe)
    if actual != expected or ("package", "queries", {"name": host}) not in declarations(companion):
        raise ValueError("Mismatched app namespaces or activity routes")


def build(stock, stage, coexist=False):
    if b.sha(stock) != VERIFIED_SHA256 or signing(stock, STOCK_CERT) != {"v2", "v3"}:
        raise ValueError("Expected the pinned original 9.4.0 APK")
    stage.mkdir(parents=True, exist_ok=True)
    sources = {} if coexist else original_sources(stage / "flavor", stock)
    companion = native.build_settings(stage, sources.get(native.HERE / "AndroidManifest.xml"),
                                      [sources.get(p, p) for p in native.COMPANION])
    b.KOTLIN_FILES = [sources.get(p, p) for p in native.HELPER]
    helper = b.compile_sources(stage)
    b.BASE = stock
    changed = native.integrate(stage)
    changes = {name: changed / name for name in native.CHANGED}
    changes.update(b.build_profiles(stage, stock, changes, helper, b.JAVA, b.SDK))
    changes["classes31.dex"] = helper
    with zipfile.ZipFile(stock) as original:
        patched_manifest = stage / "original-id.xml.bin"
        transform = clone_manifest if coexist else add_rules_query
        patched_manifest.write_bytes(transform(original.read("AndroidManifest.xml")))
        changes["AndroidManifest.xml"] = patched_manifest
    payload = stage / "payload"
    for name, path in changes.items():
        relative = payload / name
        relative.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, relative)
    tool = b.SDK / "cmdline-tools/latest/lib/zipflinger/zipflinger.jar"
    classes = stage / "builder"
    b.run(b.JAVAC, "--release", "17", "-cp", tool, "-d", classes, native.HERE / "UpdateFeedArchive.java")
    unsigned = stage / "updated.apk"
    shutil.copyfile(stock, unsigned)
    b.run(b.JAVA, "-cp", b.cp(tool, classes), "UpdateFeedArchive", stock, unsigned, payload, *changes.keys())
    result = stage / (COEXIST_NAME if coexist else HOST_NAME)
    b.run(b.JAVA, "-jar", b.BUILD_TOOLS / "lib/apksigner.jar", "sign", "--ks", b.PROJECT / "work/sdk-build/debug.keystore",
          "--ks-key-alias", "androiddebugkey", "--ks-pass", "pass:android", "--key-pass", "pass:android",
          "--v1-signing-enabled", "false", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
          "--v4-signing-enabled", "false", "--alignment-preserved", "true", "--out", result, unsigned)
    add_channel(stock, result, stage)
    check_result(stock, result, changes, companion, stage, coexist)
    native.CLIENT = result.name
    verify_native.verify(stage)
    print(f"Verified {result.name}: {b.sha(result)}", flush=True)
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stock", type=Path)
    parser.add_argument("stage", type=Path)
    parser.add_argument("--coexist", action="store_true")
    arguments = parser.parse_args()
    build(arguments.stock.resolve(), arguments.stage.resolve(), arguments.coexist)

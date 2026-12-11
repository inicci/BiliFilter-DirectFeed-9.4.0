"""Build two controlled comparisons for the verified BiliFilter Android 9.4.0 release."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
COEXIST = HERE.parents[1] / "coexist"
sys.path.insert(0, str(COEXIST))
from validate_pair import BUILD_TOOLS, CERT, JDK, sha
from prepare_client import VERIFIED_SHA256

R2_HASH = "6f6daa803f2f159acd95c3708edd60ef6a19ba88bcc62a20fbc1755e9072cc8e"
STOCK_CERT = "93ba270f5521139ecafe4bb638ac5b1198bc548f62d9fd8f8580a079faf5910e"
CONTROL = "05-Original-ID-Matched-Channel-Test-Cert.apk"
CANDIDATE = "06-Client-DirectFeed-R2-Channel-Test.apk"
JAVA = JDK / "bin/java.exe"
SIGNER = BUILD_TOOLS / "lib/apksigner.jar"


def signing(apk, expected_cert):
    verify = [JAVA, "-jar", SIGNER, "verify", "--verbose", "--print-certs"]
    output = subprocess.check_output(
        [*verify, apk],
        encoding="utf-8", errors="replace"
    )
    signer_pattern = r"Signer #\d+ certificate SHA-256 digest: ([a-f\d]+)"
    signers = re.findall(signer_pattern, output)
    schemes = dict(re.findall(r"Verified using (v[\d.]+) scheme .*?: (true|false)", output))
    if signers != [expected_cert] or not all(schemes.get(v) == "true" for v in ("v2", "v3")):
        raise ValueError(f"Unexpected signature on {apk.name}")
    # At minSdk 24, the default verification path skips JAR signatures.
    with zipfile.ZipFile(apk) as archive:
        has_jar_signature = any(re.fullmatch(r"META-INF/[^/]+\.SF", name, re.I) for name in archive.namelist())
    if has_jar_signature:
        jar = subprocess.check_output(
            [*verify, "--min-sdk-version", "23", "--max-sdk-version", "23", apk],
            encoding="utf-8", errors="replace"
        )
        if "Verified using v1 scheme (JAR signing): true" not in jar or re.findall(signer_pattern, jar) != [expected_cert]:
            raise ValueError(f"Unverified JAR signature on {apk.name}")
        schemes["v1"] = "true"
    return {name for name, value in schemes.items() if value == "true"}


def check_members(reference, test):
    with zipfile.ZipFile(reference) as old, zipfile.ZipFile(test) as new:
        names = old.namelist()
        if names != new.namelist() or len(names) != len(set(names)):
            raise ValueError("Archive entries or their order changed")
        for a, b in zip(old.infolist(), new.infolist()):
            fields = ("date_time", "CRC", "file_size", "compress_type", "compress_size", "header_offset")
            if any(getattr(a, key) != getattr(b, key) for key in fields):
                raise ValueError(f"Entry layout changed: {a.filename}")
            with old.open(a) as af, new.open(b) as bf:
                if hashlib.file_digest(af, "sha256").digest() != hashlib.file_digest(bf, "sha256").digest():
                    raise ValueError(f"Entry bytes changed: {a.filename}")
        print(f"{test.name}: verified all {len(names)} entries including DEX, resources and native libraries", flush=True)


def build(stock, r2, walle_classes, json_jar, destination):
    if sha(stock) != VERIFIED_SHA256 or sha(r2) != R2_HASH:
        raise ValueError("Inputs must be the pinned official 9.4.0 APK and the released R2")
    stock_schemes = signing(stock, STOCK_CERT)
    r2_schemes = signing(r2, CERT)
    if stock_schemes != {"v2", "v3"} or r2_schemes != {"v1", "v2", "v3"}:
        raise ValueError("Unexpected original signature schemes")
    destination.mkdir(exist_ok=True, parents=True)
    if any((destination / name).exists() for name in (CONTROL, CANDIDATE)):
        raise FileExistsError("A comparison already exists in the destination")
    keys = COEXIST / "filter-project/work/sdk-build/debug.keystore"
    with tempfile.TemporaryDirectory(prefix="channel-trial-", dir=destination) as temp:
        work = Path(temp)
        control, candidate = work / CONTROL, work / CANDIDATE
        subprocess.run([
            JAVA, "-jar", SIGNER, "sign", "--ks", keys, "--ks-key-alias", "androiddebugkey",
            "--ks-pass", "pass:android", "--key-pass", "pass:android", "--v1-signing-enabled", "false",
            "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", "--v4-signing-enabled", "false",
            "--alignment-preserved", "true", "--out", control, stock
        ], check=True)
        shutil.copyfile(r2, candidate)
        classpath = os.pathsep.join(map(str, [walle_classes, json_jar]))
        subprocess.run([JDK / "bin/javac.exe", "--release", "11", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", work, HERE / "MatchDownloadChannel.java"], check=True)
        for test, reference, expected in [(control, stock, stock_schemes), (candidate, r2, r2_schemes)]:
            if signing(test, CERT) != expected:
                raise ValueError(f"Unexpected signing schemes before adding the channel to {test.name}")
            subprocess.run([JAVA, "-cp", str(work) + os.pathsep + classpath, "MatchDownloadChannel", stock, test],
                           check=True)
            if signing(test, CERT) != expected:
                raise ValueError(f"Signature verification failed for the completed {test.name}")
            subprocess.run([BUILD_TOOLS / "zipalign.exe", "-c", "-P", "16", "4", test], check=True)
            check_members(reference, test)
            print(f"SHA-256 {test.name} {sha(test)}", flush=True)
        for test in (control, candidate):
            test.rename(destination / test.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("stock", "r2", "walle-classes", "json-jar", "destination"):
        parser.add_argument("--" + arg, type=Path, required=True)
    opts = parser.parse_args()
    build(opts.stock, opts.r2, opts.walle_classes, opts.json_jar, opts.destination)

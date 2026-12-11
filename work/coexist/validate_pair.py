from dataclasses import dataclass, field
import hashlib
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

from prepare_client import CLIENT, OFFICIAL, SETTINGS, VERIFIED_SHA256, own_name


HERE = Path(__file__).resolve().parent
BUILD_TOOLS = Path(r"C:\Users\28372\AppData\Local\Android\Sdk\build-tools\36.0.0")
JDK = Path(r"C:\Program Files\Android\openjdk\jdk-21.0.8")
CERT = "44a7692840846fc910c0561ccc0c45bb9b18a7d105c888bfd306b1737dcf0570"
AUTH = SETTINGS + ".rules"
CLIENT_NAME = "02-BiliFilter-Client-9.4.0-Coexist.apk"
RULES_NAME = "01-BiliFilter-Rules-0.2.2-Coexist.apk"


@dataclass
class Element:
    tag: str
    parent: object = None
    attrs: dict = field(default_factory=dict)


def manifest(path):
    out = subprocess.check_output([BUILD_TOOLS / "aapt.exe", "dump", "xmltree", path, "AndroidManifest.xml"])
    elements = []
    stack = []
    for line in out.decode("utf-8", errors="replace").splitlines():
        start = re.match(r"^( *)E: (\S+)", line)
        if start:
            depth = len(start[1])
            while stack and stack[-1][0] >= depth:
                stack.pop()
            e = Element(start[2], stack[-1][1] if stack else None)
            stack.append((depth, e))
            elements.append(e)
        else:
            attr = re.match(r"^ *A: (?:android:)?([^=(]+)(?:\([^)]*\))?=(.*)$", line)
            if attr and stack:
                value = attr[2]
                if value.startswith('"'):
                    value = value.split('"', 2)[1]
                stack[-1][1].attrs[attr[1]] = value
    assert elements[0].tag == "manifest"
    return elements


def declared_ids(elements):
    providers = set()
    permissions = set()
    for el in elements:
        if el.tag == "provider" and el.parent.tag == "application":
            providers.update(el.attrs["authorities"].split(";"))
        if el.tag in {"permission", "permission-tree", "permission-group"}:
            permissions.add(el.attrs["name"])
    return providers, permissions


def cert(path):
    out = subprocess.check_output([
        JDK / "bin/java.exe", "-jar", BUILD_TOOLS / "lib/apksigner.jar",
        "verify", "--verbose", "--print-certs", path,
    ]).decode("utf-8", errors="replace")
    assert re.search(r"Verified using v[23] scheme.*: true", out), path
    return re.search(r"Signer #1 certificate SHA-256 digest: ([a-f0-9]+)", out)[1]


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def check(original, client, rules, output, *, client_name=CLIENT_NAME):
    a, b, c = map(manifest, [original, client, rules])
    assert [m[0].attrs["package"] for m in [a, b, c]] == [OFFICIAL, CLIENT, SETTINGS]
    assert all("sharedUserId" not in tree[0].attrs for tree in (b, c))
    assert all(e.tag != "original-package" for e in b)
    original_ids, client_ids, settings_ids = map(declared_ids, (a,b,c))
    for original_set, client_set, settings_set in zip(original_ids, client_ids, settings_ids):
        assert not (original_set & client_set or original_set & settings_set or client_set & settings_set)
        assert {own_name(s) for s in original_set} <= client_set
    assert settings_ids[0] == {AUTH}
    assert any(e.tag == "package" and e.parent.tag == "queries" and e.attrs.get("name") == SETTINGS for e in b)
    assert any(e.tag == "package" and e.parent.tag == "queries" and e.attrs.get("name") == CLIENT for e in c)
    assert not any(e.tag == "category" and e.attrs.get("name") == "android.intent.category.BROWSABLE" for e in b)
    for pkg, tree, label in [(CLIENT,b,"B站过滤测试"),(SETTINGS,c,"B站过滤规则（共存）")]:
        app, = [e for e in tree if e.tag == "application"]
        assert app.attrs["label"] == label, (pkg, app.attrs["label"])
        launcher, = [e.parent.parent for e in tree if e.tag == "category" and e.attrs.get("name") == "android.intent.category.LAUNCHER"]
        assert launcher.attrs.get("name") in {"tv.danmaku.bili.MainActivityV2","dev.tongyu.bilifilter.config.SettingsActivity"}
    assert sha(original) == VERIFIED_SHA256
    assert cert(original) != CERT
    assert cert(client) == cert(rules) == CERT
    for path in (client, rules):
        subprocess.run([BUILD_TOOLS / "zipalign.exe", "-c", "-P", "16", "4", path], check=True)
    print("Independent package IDs, launcher labels, signatures, visibility and provider/permission ownership verified.")
    base_digest = sha(HERE / "client-base.apk")
    with zipfile.ZipFile(rules) as module:
        dex = module.read("classes.dex")
        assert CLIENT.encode() in dex and AUTH.encode() in dex and base_digest.encode() in dex
        assert module.read("assets/xposed_init").strip() == b"dev.tongyu.bilifilter.hook.HookEntry"
    with zipfile.ZipFile(client) as app:
        cfg = json.loads(app.read("assets/lspatch/config.json"))
        assert cfg.get("useManager") is False and cfg.get("sigBypassLevel") == 0
        if (cfg.get("appComponentFactory") == "com.bilibili.lib.tribe.core.internal.TribeAppComponentFactory"
                and not cfg.get("injectDex") and "classes2.dex" not in app.namelist()
                and hashlib.sha256(app.read("assets/lspatch/loader.dex")).hexdigest() ==
                "16f544f449bb75e3147886314a5c3f66b0ef7da53e1e07715efbcbd77bbb70ac"):
            raise ValueError("This release looks for the client factory in the wrapper. Run build_startup_fix.py.")
        assert app.read(f"assets/lspatch/modules/{SETTINGS}.apk") == rules.read_bytes()
        entry = app.getinfo("assets/lspatch/origin.apk")
        assert entry.file_size == (HERE / "client-base.apk").stat().st_size
        # The SDK-built archive shares ZIP local records with its embedded, stored base APK.
        import struct
        with client.open("rb") as raw:
            raw.seek(entry.header_offset)
            header = raw.read(30)
            assert header[:4] == b"PK\x03\x04" and entry.compress_type == zipfile.ZIP_STORED
            name_len, extra_len = struct.unpack_from("<HH", header, 26)
            assert raw.read(name_len).decode() == entry.filename
            raw.seek(extra_len, 1)
            digest = hashlib.sha256()
            remaining = entry.file_size
            while remaining:
                piece = raw.read(min(1 << 20, remaining))
                if not piece:
                    raise EOFError("Truncated embedded base APK")
                digest.update(piece)
                remaining -= len(piece)
            assert digest.hexdigest() == base_digest
    print("Embedded filter/settings bytes and fixed base fingerprint verified.")
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=2) as bundle:
        bundle.write(rules, RULES_NAME)
        bundle.write(client, client_name)
    with zipfile.ZipFile(output) as bundle:
        assert bundle.namelist() == [RULES_NAME, client_name]
        for path, name in [(client, client_name), (rules, RULES_NAME)]:
            with bundle.open(name) as member:
                assert hashlib.file_digest(member, "sha256").hexdigest() == sha(path)
    print("Validated delivery ZIP:", output.name, output.stat().st_size, sha(output))


if __name__ == "__main__":
    check(*map(Path, sys.argv[1:]))

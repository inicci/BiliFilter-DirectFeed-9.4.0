"""Give the local 9.4.0 filter test build a distinct Android identity."""

import hashlib
import io
import re
import struct
import sys
import zipfile
from pathlib import Path


OFFICIAL = "tv.danmaku.bili"
CLIENT = "dev.tongyu.bilifilter.client"
SETTINGS = "dev.tongyu.bilifilter.coexist.settings"
VERIFIED_SHA256 = "77164d8869e613d5838e93e1f246ad3e9e668cb7d1196aaa6cf67fdd780ee6d1"


def chunks(data, begin):
    pos = begin
    while pos < len(data):
        kind, header, size = struct.unpack_from("<HHI", data, pos)
        if not 8 <= header <= size <= len(data) - pos:
            raise ValueError(f"Invalid Android resource chunk at {pos}")
        yield kind, bytearray(data[pos:pos + size])
        pos += size


class ManifestStrings:
    def __init__(self, chunk):
        count, styles, flags, base, style_data = struct.unpack_from("<5I", chunk, 8)
        if (styles, flags, style_data) != (0, 0, 0):
            raise ValueError("Unexpected string pool in the pinned manifest")
        self.items = []
        for off in struct.unpack_from(f"<{count}I", chunk, 28):
            pos = base + off
            units, = struct.unpack_from("<H", chunk, pos)
            if units >= 0x8000:
                raise ValueError("Unexpected long string in this manifest")
            self.items.append(chunk[pos+2:pos+2+2*units].decode("utf-16-le"))
        self.indices = {s: i for i, s in enumerate(self.items)}

    def index(self, value):
        if value not in self.indices:
            self.indices[value] = len(self.items)
            self.items.append(value)
        return self.indices[value]

    def encode(self):
        body = bytearray()
        offsets = []
        for value in self.items:
            encoded = value.encode("utf-16-le")
            offsets.append(len(body))
            body.extend(struct.pack("<H", len(encoded)//2) + encoded + b"\0\0")
        body.extend(b"\0" * (-len(body) % 4))
        base = 28 + 4*len(offsets)
        return (struct.pack("<HH6I", 1, 28, base + len(body), len(offsets), 0, 0, base, 0)
                + struct.pack(f"<{len(offsets)}I", *offsets) + body)


def attributes(chunk, pool):
    first, stride, count = struct.unpack_from("<3H", chunk, 24)
    for i in range(count):
        pos = 16 + first + stride*i
        name_index, = struct.unpack_from("<I", chunk, pos+4)
        kind = chunk[pos+15]
        value, = struct.unpack_from("<I", chunk, pos+16)
        yield pool.items[name_index], pool.items[value] if kind == 3 else None, pos


def own_name(value):
    if value == OFFICIAL or value.startswith((OFFICIAL + ".", OFFICIAL + ":")):
        return CLIENT + value[len(OFFICIAL):]
    return CLIENT + "." + value


def clone_manifest(data):
    parts = list(chunks(data, 8))
    assert parts[0][0] == 1
    pool = ManifestStrings(parts[0][1])
    stack = []
    permissions = set()
    providers = set()
    public_filters = []
    launcher = set()
    views = {}
    for ix, (kind, chunk) in enumerate(parts):
        if kind == 0x102:
            tag = pool.items[struct.unpack_from("<I", chunk, 20)[0]]
            attrs = {n: v for n, v, _ in attributes(chunk, pool)}
            if tag in {"permission", "permission-tree", "permission-group"}:
                permissions.add(attrs["name"])
            if tag == "provider" and stack[-1][0] == "application":
                providers.update(attrs["authorities"].split(";"))
            if tag == "intent-filter":
                views[ix] = set()
            if tag in ("category", "action") and stack[-1][0] == "intent-filter":
                views[stack[-1][1]].add(attrs["name"])
            stack.append((tag, ix))
        elif kind == 0x103:
            tag, start = stack.pop()
            if tag == "intent-filter":
                values = views[start]
                if "android.intent.category.BROWSABLE" in values:
                    public_filters.append((start, ix))
                if {"android.intent.action.MAIN", "android.intent.category.LAUNCHER"} <= values:
                    launcher.add(stack[-1][1])
    assert not stack and permissions and providers and len(launcher) == 1
    omit = {i for start, end in public_filters for i in range(start, end+1)}
    class_tags = {"application","activity","activity-alias","provider","service","receiver","instrumentation"}
    class_attrs = {"targetActivity","backupAgent","appComponentFactory","manageSpaceActivity","parentActivityName"}
    for ix, (kind, chunk) in enumerate(parts):
        if ix in omit:
            continue
        if kind == 0x103:
            stack.pop()
        if kind != 0x102:
            continue
        tag = pool.items[struct.unpack_from("<I", chunk, 20)[0]]
        parent = stack[-1] if stack else ""
        stack.append(tag)
        for attr, value, pos in attributes(chunk, pool):
            renamed = None
            if attr == "label" and (tag == "application" or ix in launcher):
                renamed = "B站过滤测试"
            elif value is None:
                continue
            elif (tag, attr) == ("manifest", "package"):
                assert value == OFFICIAL
                renamed = CLIENT
            elif tag == "provider" and parent == "application" and attr == "authorities":
                renamed = ";".join(own_name(a) for a in value.split(";"))
            elif value in permissions and (attr in {"permission","readPermission","writePermission","permissionGroup"} or
                    (attr == "name" and (tag.startswith("uses-permission") or tag.startswith("permission")))):
                renamed = own_name(value)
            elif attr in {"process","taskAffinity","targetPackage"} and value.startswith(OFFICIAL):
                renamed = own_name(value)
            elif (attr in class_attrs or (attr == "name" and tag in class_tags)) and value and (value[0] == "." or "." not in value):
                renamed = OFFICIAL + ("" if value.startswith(".") else ".") + value
            elif tag == "package" and parent == "queries" and attr == "name" and value == OFFICIAL:
                renamed = SETTINGS
            if renamed is not None:
                index = pool.index(renamed)
                struct.pack_into("<I", chunk, pos+8, index)
                chunk[pos+15] = 3
                struct.pack_into("<I", chunk, pos+16, index)
    assert not stack
    result = bytearray(data[:8])
    result.extend(pool.encode())
    for ix, (_, chunk) in enumerate(parts[1:], 1):
        if ix not in omit:
            result.extend(chunk)
    struct.pack_into("<I", result, 4, len(result))
    print("Isolated identities:", len(providers), "providers,", len(permissions), "permissions.")
    print("Removed", len(public_filters), "external browsable intent filters.")
    return result


def rename_resources(data):
    header, = struct.unpack_from("<H", data, 2)
    result = bytearray(data[:header])
    changed = 0
    for kind, chunk in chunks(data, header):
        if kind == 0x200:
            package = chunk[12:268].decode("utf-16-le").rstrip("\0")
            if package == OFFICIAL:
                chunk[12:268] = CLIENT.encode("utf-16-le").ljust(256, b"\0")
                changed += 1
        result.extend(chunk)
    if changed != 1:
        raise ValueError(f"Unexpected resource package count: {changed}")
    return result


def build(source, dest):
    with source.open("rb") as incoming:
        if hashlib.file_digest(incoming, "sha256").hexdigest() != VERIFIED_SHA256:
            raise ValueError("Expected the project's verified original 9.4.0 APK")
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(dest, "w") as out:
        for entry in original.infolist():
            if re.fullmatch(r"META-INF/[^/]+\.(?:SF|RSA|DSA|EC|MF)", entry.filename, re.I):
                continue
            blob = original.read(entry)
            if entry.filename == "AndroidManifest.xml":
                blob = clone_manifest(blob)
            elif entry.filename == "resources.arsc":
                blob = rename_resources(blob)
            out.writestr(entry.filename, blob, compress_type=entry.compress_type, compresslevel=3)
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(dest) as out:
        for name in original.namelist():
            if re.fullmatch(r"classes\d*\.dex|lib/[^/]+/[^/]+\.so", name):
                assert original.read(name) == out.read(name), name
        assert out.testzip() is None
    print("Verified original DEX and native libraries in the clone.")


if __name__ == "__main__":
    build(Path(sys.argv[1]), Path(sys.argv[2]))

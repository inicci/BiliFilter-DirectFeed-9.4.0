"""Build the DirectFeed R1 resource-namespace comparison from the pinned release."""

import hashlib
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / 'channel-tool'))
from build_channel_trial import BUILD_TOOLS, CERT, COEXIST, JAVA, JDK, SIGNER, STOCK_CERT, VERIFIED_SHA256, sha, signing
from prepare_client import rename_resources

R1 = '8fba7e132dbff8594a328db91b151970c17ce74d6709aca278bb90be3f2a4057'
QA = HERE.parent / 'R2-Emulator-QA/DirectFeed-R1'
RULE_CERTIFICATE = COEXIST / 'filter-project/work/sdk-build/debug.keystore'


def run(*args):
    subprocess.run([str(x) for x in args], check=True)


def sign(source, destination):
    run(JAVA, '-jar', SIGNER, 'sign', '--ks', RULE_CERTIFICATE, '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--v1-signing-enabled', 'true',
        '--v2-signing-enabled', 'true', '--v3-signing-enabled', 'true', '--v4-signing-enabled', 'false',
        '--alignment-preserved', 'true', '--out', destination, source)


def add_channel(stock, apk, work):
    channel = HERE / 'channel-tool'
    cp = os.pathsep.join(map(str, [work, channel / 'classes', HERE.parent / 'direct-r2/org-json.jar']))
    run(JDK / 'bin/javac.exe', '--release', '11', '-cp', cp, '-d', work, channel / 'MatchDownloadChannel.java')
    run(JAVA, '-cp', cp, 'MatchDownloadChannel', stock, apk)


def change_resource_table(archive, replacement):
    name = 'resources.arsc'
    with zipfile.ZipFile(archive) as z:
        entry = z.getinfo(name)
        if entry.compress_type != zipfile.ZIP_STORED or entry.flag_bits & 8 or len(replacement) != entry.file_size:
            raise ValueError('Expected a fixed-size stored resource table')
        start = z.start_dir
        count = len(z.infolist())
    checksum = struct.pack('<I', zlib.crc32(replacement))
    with archive.open('r+b') as data:
        data.seek(entry.header_offset)
        header = data.read(30)
        if header[:4] != b'PK\x03\x04':
            raise ValueError('Invalid local ZIP entry')
        namesize, extra = struct.unpack_from('<HH', header, 26)
        if data.read(namesize) != name.encode():
            raise ValueError('Unexpected local ZIP entry')
        data.seek(extra, 1)
        data.write(replacement)
        data.seek(entry.header_offset + 14)
        data.write(checksum)
        data.seek(start)
        for _ in range(count):
            pos = data.tell()
            header = data.read(46)
            if header[:4] != b'PK\x01\x02':
                raise ValueError('Invalid ZIP directory')
            namesize, extra, comment = struct.unpack_from('<HHH', header, 28)
            if data.read(namesize) == name.encode():
                data.seek(pos + 16)
                data.write(checksum)
                return
            data.seek(extra + comment, 1)
        raise ValueError('Missing resource entry in ZIP directory')


def verify_payloads(original, candidate, expected, same_offsets=False):
    with zipfile.ZipFile(original) as before, zipfile.ZipFile(candidate) as after:
        signatures = {'META-INF/ANDROIDD.SF', 'META-INF/ANDROIDD.RSA', 'META-INF/MANIFEST.MF'}
        old = [n for n in before.namelist() if n not in signatures]
        new = [n for n in after.namelist() if n not in signatures]
        if len(new) != len(set(new)) or set(new) != set(old) | set(expected):
            raise ValueError('Unexpected ZIP entry set')
        for name in new:
            info = after.getinfo(name)
            if same_offsets and (info.header_offset, info.compress_type) != (
                    before.getinfo(name).header_offset, before.getinfo(name).compress_type):
                raise ValueError(f'Changed payload offset or compression mode: {name}')
            if name in expected:
                if after.read(name) != expected[name]:
                    raise ValueError(f'Unexpected replacement: {name}')
            else:
                with before.open(name) as a, after.open(name) as b:
                    if hashlib.file_digest(a, 'sha256').digest() != hashlib.file_digest(b, 'sha256').digest():
                        raise ValueError(f'Unexpected payload change: {name}')
        return len(new)


def verify_signed(apk):
    if signing(apk, CERT) != {'v1', 'v2', 'v3'}:
        raise ValueError('Unexpected signing schemes')
    run(BUILD_TOOLS / 'zipalign.exe', '-c', '-P', '16', '4', apk)


def resource_trial(stock):
    original = QA / '02-BiliFilter-Client-9.4.0-DirectFeed.apk'
    target = QA / '04-DirectFeed-R1-Stock-Resource-Table.apk'
    if sha(original) != R1 or sha(stock) != VERIFIED_SHA256 or target.exists():
        raise ValueError('Input digest mismatch or output already exists')
    signing(stock, STOCK_CERT)
    with zipfile.ZipFile(stock) as source, zipfile.ZipFile(original) as clone:
        table = source.read('resources.arsc')
        if rename_resources(table) != clone.read('resources.arsc'):
            raise ValueError('The archived tables differ beyond the package name')
    with tempfile.TemporaryDirectory(prefix='r1-res-', dir=HERE) as temp:
        work = Path(temp)
        unsigned, signed = work / 'resources.apk', work / target.name
        shutil.copyfile(original, unsigned)
        change_resource_table(unsigned, table)
        sign(unsigned, signed)
        add_channel(stock, signed, work)
        verify_signed(signed)
        count = verify_payloads(original, signed, {'resources.arsc': table}, same_offsets=True)
        print(f'Verified {count} payloads and offsets. Only the resource table changed. SHA-256: {sha(signed)}', flush=True)
        signed.rename(target)


if __name__ == '__main__':
    resource_trial(Path(sys.argv[1]))

"""Build DirectFeed R1 and its authenticated rules companion for a separate test of the original app ID."""

import copy
import importlib.util
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

from build_r1_resource_trial import (BUILD_TOOLS, COEXIST, HERE, JAVA, QA, R1, VERIFIED_SHA256,
                                     add_channel, run, sha, sign, verify_payloads, verify_signed)
from prepare_client import CLIENT, OFFICIAL, SETTINGS, ManifestStrings, attributes, chunks
from validate_pair import manifest

RULES_SHA = '5c8c454cf9d31174e03aa7f0fd1c0c90fda13c9688ecabcf390674558802f852'
BASE_SHA = '987ddcdddd0c3a43e8e0378aae72cc925c5478cc70eadd389ada877ab3adbf0b'
STAGE = COEXIST / 'filter-project/work/sdk-build/offline-release'
RULE_NAME = '05-Rules-0.2.2-Original-ID-Trial.apk'
CLIENT_NAME = '06-DirectFeed-R1-Original-ID-Trial.apk'


def add_rules_query(blob):
    parts = list(chunks(blob, 8))
    pool = ManifestStrings(parts[0][1])
    stack, additions = [], []
    for index, (kind, chunk) in enumerate(parts):
        if kind == 0x102:
            tag = pool.items[struct.unpack_from('<I', chunk, 20)[0]]
            if stack[-1:] == ['queries'] and tag == 'package':
                for name, value, pos in attributes(chunk, pool):
                    if name == 'name' and value == OFFICIAL:
                        if parts[index + 1][0] != 0x103:
                            raise ValueError('Unexpected package query structure')
                        start = bytearray(chunk)
                        replacement = pool.index(SETTINGS)
                        for offset in (8, 16):
                            struct.pack_into('<I', start, pos + offset, replacement)
                        additions.append((index, start))
            stack.append(tag)
        elif kind == 0x103:
            stack.pop()
    if len(additions) != 1 or stack:
        raise ValueError('Expected exactly one reference package query in the official manifest')
    index, start = additions[0]
    parts[index + 2:index + 2] = [(0x102, start), parts[index + 1]]
    raw = bytearray(blob[:8] + pool.encode() + b''.join(chunk for _, chunk in parts[1:]))
    struct.pack_into('<I', raw, 4, len(raw))
    return bytes(raw)


def assemble(reference, overrides, workspace, filename):
    unsigned, aligned, result = (workspace / (filename + suffix) for suffix in ('.unsigned', '.aligned', ''))
    with zipfile.ZipFile(reference) as src, zipfile.ZipFile(unsigned, 'w') as dest:
        for entry in src.infolist():
            # The project signer generates all three v1 signature records afresh.
            if entry.filename in ('META-INF/ANDROIDD.SF', 'META-INF/ANDROIDD.RSA', 'META-INF/MANIFEST.MF'):
                continue
            with dest.open(copy.copy(entry), 'w') as out:
                if entry.filename in overrides:
                    out.write(overrides[entry.filename])
                else:
                    with src.open(entry) as inp:
                        shutil.copyfileobj(inp, out, 1 << 20)
    run(BUILD_TOOLS / 'zipalign.exe', '-f', '-P', '16', '4', unsigned, aligned)
    sign(aligned, result)
    return result


def identity_sources(workspace, stock):
    project = workspace / 'rules-project'
    archive = COEXIST.parents[1] / 'outputs/BiliFilter-9.4.0-Coexist-DirectFeed.zip'
    with zipfile.ZipFile(STAGE / 'BiliFilter-source.zip') as rules:
        for item in rules.namelist():
            if item.startswith(('BiliFilter/app/src/main/', 'BiliFilter/engine/src/main/')) and not item.endswith('/'):
                name = Path(item.removeprefix('BiliFilter/'))
                out = project / name
                out.parent.mkdir(parents=True, exist_ok=True)
                out.write_bytes(rules.read(item))
    with zipfile.ZipFile(archive) as direct:
        for item in direct.namelist():
            if item.startswith('build/') and not item.endswith('/'):
                path = workspace / item
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(direct.read(item))
    client = workspace / 'build/filter-project'
    src = Path('app/src/main/java/dev/tongyu/bilifilter')
    paths = [workspace / 'build/direct-feed/Feed940.kt', project / 'app/src/main/AndroidManifest.xml',
             project / 'app/src/main/res/values/arrays.xml', project / src / 'hook/HookEntry.kt']
    for root in (client, project):
        paths.extend(root / src / name for name in ('config/RuleStore.kt', 'hook/KnownBili940.kt'))
    for path in paths:
        source = path.read_text('utf-8-sig')
        if source.count(CLIENT) != 1:
            raise ValueError(f'Unexpected host references in {path.name}')
        source = source.replace(CLIENT, OFFICIAL)
        if path.name == 'KnownBili940.kt':
            if source.count('213977802L') != 1 or source.count(BASE_SHA) != 1:
                raise ValueError('Unexpected legacy scanner baseline')
            source = source.replace('213977802L', f'{stock.stat().st_size}L').replace(BASE_SHA, VERIFIED_SHA256)
        path.write_text(source, 'utf-8')
    project_provider = project / 'app/src/main/java/dev/tongyu/bilifilter/config/RuleProvider.kt'
    if 'SIGNATURE_MATCH' not in project_provider.read_text('utf-8'):
        raise ValueError('Expected the signed-companion UID check')
    spec = importlib.util.spec_from_file_location('release_r1', workspace / 'build/direct-feed/build.py')
    release = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(release)
    return project, release


def compile_rules(project, release, work):
    libs = COEXIST / 'filter-project/work'
    xapi = libs / 'xposed-api-82.jar'
    keep = libs / 'sdk-build/keep-annotation.jar'
    dependencies = [libs / 'verified-libs/dexkit-2.0.6.jar', libs / 'verified-libs/flatbuffers-java-23.5.26.jar']
    generated = STAGE / 'android-generated.jar'
    main = project / 'app/src/main'
    manifest_xml = ET.parse(main / 'AndroidManifest.xml')
    ET.register_namespace('android', 'http://schemas.android.com/apk/res/android')
    manifest_xml.getroot().set('package', SETTINGS)
    manifest_xml.write(work / 'AndroidManifest.xml', encoding='utf-8', xml_declaration=True)
    aapt = BUILD_TOOLS / 'aapt2.exe'
    run(aapt, 'compile', '--dir', main / 'res', '-o', work / 'resources.zip')
    run(aapt, 'link', '-I', release.ANDROID, '--min-sdk-version', '26', '--target-sdk-version', '35',
        '--version-code', '4', '--version-name', '0.2.2', '--manifest', work / 'AndroidManifest.xml',
        '--custom-package', 'dev.tongyu.bilifilter', '-A', main / 'assets', '-o', work / 'resources.apk', work / 'resources.zip')
    kt = release.KOTLIN
    run(JAVA, '-Xmx1300m', '-cp', kt / 'lib/*', 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-kotlin-home', kt,
        '-language-version', '2.1', '-api-version', '2.1', '-jvm-target', '17', '-cp',
        release.cp(release.ANDROID, xapi, keep, generated, *dependencies), main / 'java', project / 'engine/src/main/kotlin',
        '-d', work / 'rules.jar')
    r8 = libs / 'sdk-build/r8.pro'
    (work / 'rules.pro').write_text('\n'.join(l for l in r8.read_text('utf-8-sig').splitlines() if not l.startswith('-printusage')), 'utf-8')
    run(JAVA, '-Xmx1600m', '-cp', BUILD_TOOLS / 'lib/d8.jar', 'com.android.tools.r8.R8', '--release',
        '--min-api', '26', '--lib', release.ANDROID, '--lib', xapi, '--pg-conf', work / 'rules.pro',
        '--output', work / 'dex.zip', work / 'rules.jar', generated, *dependencies, kt / 'lib/kotlin-stdlib.jar',
        kt / 'lib/annotations-13.0.jar', keep)
    with zipfile.ZipFile(work / 'dex.zip') as dex, zipfile.ZipFile(work / 'resources.apk') as res:
        return {'classes.dex': dex.read('classes.dex'), **{n: res.read(n) for n in ('AndroidManifest.xml', 'resources.arsc')}}


def build(stock):
    original = QA / '02-BiliFilter-Client-9.4.0-DirectFeed.apk'
    rules = QA / '01-BiliFilter-Rules-0.2.2-Coexist.apk'
    if (sha(original), sha(rules), sha(stock)) != (R1, RULES_SHA, VERIFIED_SHA256):
        raise ValueError('Unexpected R1 or stock inputs')
    if any((QA / n).exists() for n in [RULE_NAME, CLIENT_NAME]):
        raise FileExistsError('A trial with that name already exists')
    with tempfile.TemporaryDirectory(prefix='r1-id-', dir=HERE) as directory:
        work = Path(directory)
        project, release = identity_sources(work, stock)
        helper = release.compile_sources(work)
        regressions = work / 'test-classes'
        regressions.mkdir()
        dependencies = release.cp(regressions, work / 'feed.jar', release.KOTLIN / 'lib/kotlin-stdlib.jar', release.ANDROID)
        run(release.JAVAC, '--release', '17', '-encoding', 'UTF-8', '-cp', dependencies, '-d', regressions,
            HERE.parent / 'direct-audit/qa/Log.java', release.SOURCE / 'FeedRegression.java')
        run(JAVA, '-cp', dependencies, 'FeedRegression')
        rule_changes = compile_rules(project, release, work)
        with zipfile.ZipFile(stock) as z:
            changes = {'AndroidManifest.xml': add_rules_query(z.read('AndroidManifest.xml')),
                       'resources.arsc': z.read('resources.arsc'), 'classes31.dex': helper.read_bytes()}
        test_rules = assemble(rules, rule_changes, work, RULE_NAME)
        test_client = assemble(original, changes, work, CLIENT_NAME)
        add_channel(stock, test_client, work)
        for reference, apk, overrides in [(rules, test_rules, rule_changes), (original, test_client, changes)]:
            verify_signed(apk)
            entries = verify_payloads(reference, apk, overrides)
            print(f'{apk.name}: verified {entries} payloads; SHA-256 {sha(apk)}', flush=True)
        def description(apk):
            return [(e.tag, e.parent.tag if e.parent else '', e.attrs) for e in manifest(apk)]
        decl = description(test_client)
        expected_query = ('package', 'queries', {'name': SETTINGS})
        if decl.count(expected_query) != 1:
            raise ValueError('Rules application is missing in client visibility queries')
        decl.remove(expected_query)
        # Some Windows aapt builds cannot open an APK through a Unicode file path.
        stock_manifest = work / 'stock-manifest.apk'
        with zipfile.ZipFile(stock) as source, zipfile.ZipFile(stock_manifest, 'w') as probe:
            probe.writestr('AndroidManifest.xml', source.read('AndroidManifest.xml'))
        if decl != description(stock_manifest):
            raise ValueError('Vendor manifest changed beyond the settings query')
        if ('package', 'queries', {'name': OFFICIAL}) not in description(test_rules):
            raise ValueError('Companion cannot see the intended client')
        for src in [test_rules, test_client]:
            src.rename(QA / src.name)


if __name__ == '__main__':
    build(Path(sys.argv[1]))

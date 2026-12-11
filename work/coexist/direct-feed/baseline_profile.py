"""Regenerate the startup profile against the DEX files actually shipped by DirectFeed."""

from pathlib import Path
import re
import shutil
import subprocess
import zipfile


PROFILE = 'assets/dexopt/baseline.prof'
METADATA = 'assets/dexopt/baseline.profm'
PROFILE_ASSETS = (PROFILE, METADATA)


def build_profiles(work, baseline, changed, helper, java, sdk):
    folder = work / 'startup-profile'
    folder.mkdir(exist_ok=True)
    original_profile = folder / 'original.prof'
    dex_archive = folder / 'base.apk'
    with zipfile.ZipFile(baseline) as source, zipfile.ZipFile(dex_archive, 'w') as dex:
        original_profile.write_bytes(source.read(PROFILE))
        for name in source.namelist():
            if re.fullmatch(r'classes\d*\.dex', name):
                with dex.open(name, 'w') as dest:
                    reader = changed[name].open('rb') if name in changed else source.open(name)
                    with reader:
                        shutil.copyfileobj(reader, dest, 1 << 20)
        dex.write(helper, 'classes31.dex')

    profgen = [java, '-Xmx2g', '-cp', sdk / 'cmdline-tools/latest/lib/profgen-classpath.jar',
               'com.android.tools.profgen.cli.MainKt']
    text_profile = folder / 'original-rules.txt'
    result = {asset: folder / Path(asset).name for asset in PROFILE_ASSETS}
    subprocess.run([*profgen, 'dumpProfile', '-p', original_profile, '-a', baseline, '-o', text_profile], check=True)
    subprocess.run([*profgen, 'bin', text_profile, '-a', dex_archive, '-o', result[PROFILE],
                    '-om', result[METADATA]], check=True)
    # DEX rewriting can move method and type indices. Compare symbols and flags after re-encoding.
    checked = folder / 'rebuilt-rules.txt'
    subprocess.run([*profgen, 'dumpProfile', '-p', result[PROFILE], '-a', dex_archive, '-o', checked], check=True)
    expected = set(text_profile.read_text('utf-8').splitlines())
    if not expected or set(checked.read_text('utf-8').splitlines()) != expected:
        raise ValueError('Rebuilt startup profile does not preserve the source method/class rules')
    print(f'Preserved {len(expected)} distinct startup profile rules.', flush=True)
    return result

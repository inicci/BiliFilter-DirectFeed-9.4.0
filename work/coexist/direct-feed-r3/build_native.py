"""Build the native 9.4.0 DirectFeed host and the settings-only companion."""
import argparse
import hashlib
from pathlib import Path
import re
import shutil
import sys
import zipfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent / "direct-feed"))
import build as base
from validate_pair import manifest

CLIENT = "02-BiliFilter-Client-9.4.0-DirectFeed-R3-QA.apk"
RULES = "01-BiliFilter-Rules-0.2.6-Native.apk"
CHANGED = ["classes11.dex","classes15.dex"]
HELPER = [HERE/"RawHomePaging.kt", HERE/"Feed940.kt", HERE/"FeedMethods.kt", base.SOURCE/"ProviderOnly.kt",
          *[base.APP/"hook"/n for n in ("HomeBatch.kt","HostCardSignals.kt","StoryItems.kt","StoryHook.kt","KnownBili940.kt","FeedPoints.kt")],
          *[base.APP/"config"/n for n in ("ConfigClient.kt","RuleStore.kt","RuntimeStatus.kt","NativeExit.kt")],
          *[base.ENGINE/n for n in ("CardCategory.kt","CircuitBreaker.kt","FilterEngine.kt")]]
COMPANION = [base.APP/"config"/n for n in ("SettingsActivity.kt","RuleProvider.kt","RuleStore.kt","RuntimeStatus.kt")]
COMPANION += [base.ENGINE/n for n in ("CardCategory.kt","FilterEngine.kt")]

def build_settings(work, manifest_file=None, sources=None):
    folder = work/"settings"
    folder.mkdir(exist_ok=True)
    raw = folder/"resources.apk"
    base.run(base.BUILD_TOOLS/"aapt2.exe","link","-I",base.ANDROID,"--min-sdk-version","26","--target-sdk-version","35",
             "--version-code","8","--version-name","0.2.6","--manifest",manifest_file or HERE/"AndroidManifest.xml","-o",raw)
    jar = folder/"settings.jar"
    base.run(base.JAVA,"-cp",base.KOTLIN/"lib/*","org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
             "-kotlin-home",base.KOTLIN,"-language-version","2.1","-api-version","2.1","-jvm-target","1.8",
             "-cp",base.ANDROID,"-d",jar,*(sources or COMPANION))
    keep = folder/"settings.pro"
    keep.write_text("-keep class dev.tongyu.bilifilter.config.SettingsActivity { *; }\n-keep class dev.tongyu.bilifilter.config.RuleProvider { *; }\n",encoding="ascii")
    dex = folder/"dex.zip"
    base.run(base.JAVA,"-Xmx1g","-cp",base.BUILD_TOOLS/"lib/d8.jar","com.android.tools.r8.R8","--release",
             "--min-api","26","--lib",base.ANDROID,"--pg-conf",keep,"--output",dex,jar,
             base.KOTLIN/"lib/kotlin-stdlib.jar",base.KOTLIN/"lib/annotations-13.0.jar")
    unsigned = folder/"unsigned.apk"
    shutil.copyfile(raw,unsigned)
    with zipfile.ZipFile(unsigned,"a",zipfile.ZIP_DEFLATED) as apk, zipfile.ZipFile(dex) as classes:
        apk.writestr("classes.dex",classes.read("classes.dex"))
    aligned = folder/"aligned.apk"
    base.run(base.BUILD_TOOLS/"zipalign.exe","-f","-P","16","4",unsigned,aligned)
    signed = work/RULES
    base.run(base.JAVA,"-jar",base.BUILD_TOOLS/"lib/apksigner.jar","sign","--ks",base.PROJECT/"work/sdk-build/debug.keystore",
             "--ks-key-alias","androiddebugkey","--ks-pass","pass:android","--key-pass","pass:android","--v4-signing-enabled","false","--out",signed,aligned)
    assert base.cert(signed)==base.CERT
    entries=manifest(signed)
    assert [e.attrs['name'] for e in entries if e.tag=='activity']==['dev.tongyu.bilifilter.config.SettingsActivity']
    assert not any(e.tag=='uses-permission' for e in entries)
    return signed

def integrate(work):
    old,new=work/"base",work/"new"
    old.mkdir(exist_ok=True)
    new.mkdir(exist_ok=True)
    with zipfile.ZipFile(base.BASE) as apk:
        for name in CHANGED: (old/name).write_bytes(apk.read(name))
    classes=work/"builder"
    classes.mkdir(exist_ok=True)
    cp=base.tools_cp()
    base.run(base.JAVAC,"--release","17","-encoding","UTF-8","-cp",cp,"-d",classes,base.SOURCE/"BuildFeed940.java",HERE/"NativeSites.java")
    base.run(base.JAVA,"-Xmx1400m","-cp",base.cp(classes,cp),"NativeSites",old,new)
    return new

def host(work):
    assert base.sha(base.BASE)==base.BASE_SHA and base.cert(base.BASE)==base.CERT
    base.CHANGED,base.CLIENT,base.KOTLIN_FILES=CHANGED,CLIENT,HELPER
    helper=base.compile_sources(work)
    changed=integrate(work)
    signed=base.assemble(work,helper,changed)
    base.verify_archive(signed,helper,changed,work/RULES)
    return signed

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage",type=Path)
    parser.add_argument("part",choices=("settings","host","all"),default="all",nargs="?")
    args=parser.parse_args()
    stage=args.stage.resolve()
    stage.mkdir(parents=True,exist_ok=True)
    if args.part in ("settings","all"): print(build_settings(stage),flush=True)
    if args.part in ("host","all"): print(host(stage),flush=True)

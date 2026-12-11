"""Check native adapters against fixtures and the actual signed APK."""
import sys
from pathlib import Path
import build_native as native
import verify as legacy

b=native.base
def verify(work, structural=True):
    tests=work/"checks"
    tests.mkdir(exist_ok=True)
    log=tests/"Log.java"
    log.write_text("package android.util; public class Log { public static int d(String t,String m){return 0;}"
                   "public static int d(String t,String m,Throwable e){return 0;} public static int i(String t,String m){return 0;}"
                   "public static int w(String t,String m,Throwable e){return 0;} }","ascii")
    cp=b.cp(tests, work/"feed.jar", b.KOTLIN/"lib/kotlin-stdlib.jar", b.ANDROID)
    b.run(b.JAVAC, "--release","17","-encoding","UTF-8","-cp",cp,"-d",tests,log,native.HERE/"NativeRegression.java")
    b.run(b.JAVA,"-Dfile.encoding=UTF-8","-cp",cp,"NativeRegression")
    if structural:
        b.run(b.JAVAC,"--release","17","-encoding","UTF-8","-cp",b.tools_cp(),"-d",tests,b.SOURCE/"VerifyFeed940.java")
        b.run(b.JAVA,"-Xmx1500m","-cp",b.cp(tests,b.tools_cp()),"VerifyFeed940",work,"native")
        b.CHANGED,b.CLIENT=native.CHANGED,native.CLIENT
        legacy.dex_checks(work)

if __name__=="__main__": verify(Path(sys.argv[1]).resolve(), "--fixtures" not in sys.argv[2:])

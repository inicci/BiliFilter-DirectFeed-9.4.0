import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.builder.MethodImplementationBuilder;
import com.android.tools.smali.dexlib2.builder.instruction.*;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.immutable.*;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import java.io.BufferedInputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Only the native Pegasus and Story pages in the pinned 9.4.0 APK. */
public class NativeSites {
    static final String PARAM = "Lcom/bilibili/pegasus/request/i;->addCommonParam(Ljava/util/Map;)V";
    static List<Method> home(Method method, String hook) {
        boolean response = hook.equals("homeResult");
        int count = BuildFeed940.words(method.getParameterTypes()) + (response ? 0 : 1);
        var original = new ImmutableMethod(method.getDefiningClass(), "bilifilter940$" + method.getName(),
            method.getParameters(), method.getReturnType(), 2 | (response ? 8 : 0), Set.of(), Set.of(), method.getImplementation());
        var code = new MethodImplementationBuilder(1 + count);
        if (response) {
            // Filter a copied model before the native column layout runs; it also handles an empty list.
            BuildFeed940.call(code, BuildFeed940.ref("homeResult",BuildFeed940.OBJ,BuildFeed940.OBJ),1);
            code.addInstruction(new BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT,1));
            code.addInstruction(new BuilderInstruction21c(Opcode.CHECK_CAST,1,new ImmutableTypeReference(method.getReturnType())));
        }
        code.addInstruction(new BuilderInstruction3rc(response ? Opcode.INVOKE_STATIC_RANGE : Opcode.INVOKE_DIRECT_RANGE,1,count,original));
        if (response) {
            code.addInstruction(new BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT,0));
            code.addInstruction(new BuilderInstruction11x(Opcode.RETURN_OBJECT,0));
        } else {
            if (hook.equals("homeParams"))
                BuildFeed940.call(code, BuildFeed940.ref("homeParams","V","Ljava/util/Map;"),2);
            code.addInstruction(new BuilderInstruction10x(Opcode.RETURN_VOID));
        }
        var wrapped = new ImmutableMethod(method.getDefiningClass(),method.getName(),method.getParameters(),
            method.getReturnType(),method.getAccessFlags(),method.getAnnotations(),method.getHiddenApiRestrictions(),code.getMethodImplementation());
        return List.of(wrapped,original);
    }

    public static void main(String[] args) throws Exception {
        Set<String> seen = new HashSet<>();
        for (String dex : List.of("classes11.dex","classes15.dex")) {
            Path in = Path.of(args[0], dex);
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(in)));
            BuildFeed940.check(digest.equals(BuildFeed940.INPUT.get(dex)),"Unexpected source DEX " + dex);
            DexBackedDexFile unit;
            try (var stream = new BufferedInputStream(Files.newInputStream(in))) { unit = DexBackedDexFile.fromInputStream(null,stream); }
            var pool = new DexPool(unit.getOpcodes());
            for (var cls : unit.getClasses()) {
                var methods = new ArrayList<Method>();
                boolean touched = false;
                for (var m : cls.getMethods()) {
                    String key = m.toString();
                    var site = BuildFeed940.SITES.get(key);
                    List<Method> replacements = null;
                    if (key.equals(PARAM)) replacements = home(m,"homeParams");
                    else if (site != null) {
                        switch (site) {
                            case HOME_BATCH -> replacements = home(m,"homeResult");
                            case HOME_VIEW, APPEND, REFRESH -> replacements = BuildFeed940.pageMethods(m,site);
                            case STORY_VIEW,DESTROY,PRELOADED,REQUEST,STORY_BATCH,SCROLL -> replacements = BuildFeed940.pageMethods(m,site);
                            default -> { }
                        }
                    }
                    if (replacements == null) { methods.add(m); continue; }
                    BuildFeed940.check(seen.add(key),"Duplicate feed hook " + key);
                    touched = true;
                    methods.addAll(replacements);
                }
                if (touched) pool.internClass(new ImmutableClassDef(cls.getType(),cls.getAccessFlags(),cls.getSuperclass(),
                    cls.getInterfaces(),cls.getSourceFile(),cls.getAnnotations(),cls.getFields(),methods));
                else pool.internClass(cls);
            }
            var file = new FileDataStore(Path.of(args[1],dex).toFile());
            try { pool.writeTo(file); } finally { file.close(); }
        }
        BuildFeed940.check(seen.size()==11,"Expected 5 Pegasus and 6 Story call sites: "+seen);
        seen.stream().sorted().forEach(System.out::println);
    }
}

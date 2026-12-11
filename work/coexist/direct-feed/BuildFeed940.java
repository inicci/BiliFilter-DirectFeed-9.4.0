import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.builder.MethodImplementationBuilder;
import com.android.tools.smali.dexlib2.builder.instruction.*;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.immutable.*;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.*;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import java.io.BufferedInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/** Regular Java calls at fixed page boundaries of the audited 9.4.0 client. */
public final class BuildFeed940 {
    static final String FEED = "Ldev/tongyu/bilifilter/hook/Feed940;";
    static final String OBJ = "Ljava/lang/Object;", LIST = "Ljava/util/List;", VIEW = "Landroid/view/View;";
    static final String REC = "Landroidx/recyclerview/widget/RecyclerView;";
    static final String LISTENER = "Landroidx/recyclerview/widget/RecyclerView$OnScrollListener;";
    static final String HOME_FRAGMENT = "Lcom/bilibili/pegasus/PegasusFragment;";
    static final String HOME_LIST = "Lcom/bilibili/pegasus/widget/PegasusTintRecyclerView;";
    static final String REGISTER = REC + "->addOnScrollListener(Landroidx/recyclerview/widget/RecyclerView$OnScrollListener;)V";
    static final String HOME_WRAP = "Lcom/bilibili/pegasus/data/request/PegasusResponseWrapper;";
    static final String CREATE = "onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V";
    static final String ACTION = "a(Lcom/bilibili/pegasus/Store;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;";
    static final String STORY = "Lcom/bilibili/video/story/StoryVideoFragment;";
    enum Site { START, HOME_BATCH, APPEND, REFRESH, HOME_VIEW, DOWN, STORY_VIEW, DESTROY, PRELOADED, REQUEST, STORY_BATCH, SCROLL }
    static final Map<String,Site> SITES = Map.ofEntries(
        Map.entry("Ltv/danmaku/bili/MainActivityV2;->onCreate(Landroid/os/Bundle;)V", Site.START),
        Map.entry("Lcom/bilibili/pegasus/vm/ActionsKt;->avoidEmptyWindow(" + HOME_WRAP + ")" + HOME_WRAP, Site.HOME_BATCH),
        Map.entry("Lcom/bilibili/pegasus/vm/LoadMoreAction;->" + ACTION, Site.APPEND),
        Map.entry("Lcom/bilibili/pegasus/vm/RefreshAction;->" + ACTION, Site.REFRESH),
        Map.entry("Lcom/bilibili/pegasus/PegasusFragment;->" + CREATE, Site.HOME_VIEW),
        Map.entry("Lcom/bilibili/pegasus/h;->onRefresh()V", Site.DOWN),
        Map.entry(STORY + "->" + CREATE, Site.STORY_VIEW),
        Map.entry(STORY + "->onDestroyView()V", Site.DESTROY),
        Map.entry("Lcom/bilibili/video/story/api/StoryFeedResponse;->getItems()Ljava/util/List;", Site.PRELOADED),
        Map.entry(STORY + "->tf(" + STORY + "ZZIJJLjava/lang/String;Ljava/util/Map;JLjava/lang/String;Ljava/util/Map;I)V", Site.REQUEST),
        Map.entry("Lcom/bilibili/video/story/o0;->b(Ljava/util/List;Lcom/bilibili/video/story/api/StoryFeedResponse$Config;)V", Site.STORY_BATCH),
        Map.entry("Lcom/bilibili/video/story/StoryVideoFragment$f;->onScrollStateChanged(I)V", Site.SCROLL)
    );
    static final Map<String,String> INPUT = Map.of(
        "classes11.dex", "736d382b2a786c7779a3cdeeddf36ba0af62a2e13ceb6c810629f8f7f2581dfd",
        "classes15.dex", "02d3d9329ac2d29144c8c9ad198c995526b337092557fbfa5cae629e779dde39",
        "classes21.dex", "d03201b7174fc7b5b4127fd3cb95222fa12f99914857ba40c63ab54826954c5e");

    static void check(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }
    static int words(Iterable<? extends CharSequence> args) {
        int count = 0;
        for (var type : args) count += "J".contentEquals(type) || "D".contentEquals(type) ? 2 : 1;
        return count;
    }
    static ImmutableMethodReference ref(String name, String result, String... params) {
        return new ImmutableMethodReference(FEED, name, List.of(params), result);
    }
    static void call(MethodImplementationBuilder body, MethodReference method, int... regs) {
        check(regs.length <= 5 && words(method.getParameterTypes()) == regs.length, "Operand mismatch: " + method);
        int[] r = Arrays.copyOf(regs, 5);
        body.addInstruction(new BuilderInstruction35c(Opcode.INVOKE_STATIC, regs.length, r[0], r[1], r[2], r[3], r[4], method));
    }
    static MethodImplementation observeListener(Method method) {
        var code = method.getImplementation();
        List<Instruction> instructions = new ArrayList<>();
        int hit = 0;
        for (var insn : code.getInstructions()) {
            if (insn.getOpcode() == Opcode.INVOKE_VIRTUAL && insn instanceof Instruction35c r &&
                    ((ReferenceInstruction)insn).getReference().toString().equals(REGISTER)) {
                check(r.getRegisterCount() == 2, "Unexpected listener call");
                insn = new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 2, r.getRegisterC(), r.getRegisterD(),
                    0, 0, 0, new ImmutableMethodReference(HOME_FRAGMENT, "bilifilterListener940", List.of(REC,LISTENER), "V"));
                hit++;
            }
            instructions.add(insn);
        }
        check(hit == 1, "Expected one listener installation in PegasusFragment");
        // The invoke remains three code units wide. Keep every branch, handler and debug location.
        return new ImmutableMethodImplementation(code.getRegisterCount(), instructions, code.getTryBlocks(), code.getDebugItems());
    }
    static Method homeListener() {
        var code = new MethodImplementationBuilder(2);
        code.addInstruction(new BuilderInstruction35c(Opcode.INVOKE_VIRTUAL,2,0,1,0,0,0,
            new ImmutableMethodReference(REC,"addOnScrollListener",List.of(LISTENER),"V")));
        call(code,ref("homeListener","V",OBJ,OBJ),0,1);
        code.addInstruction(new BuilderInstruction10x(Opcode.RETURN_VOID));
        return new ImmutableMethod(HOME_FRAGMENT,"bilifilterListener940",List.of(new ImmutableMethodParameter(REC,Set.of(),null),
            new ImmutableMethodParameter(LISTENER,Set.of(),null)),"V",10,Set.of(),Set.of(),code.getMethodImplementation());
    }
    static Method scrollOverride(ClassDef owner) {
        check(REC.equals(owner.getSuperclass()), "Unexpected home recycler base");
        var code = new MethodImplementationBuilder(2);
        call(code, ref("homeDrag", "V", OBJ, "I"), 0, 1);
        code.addInstruction(new BuilderInstruction35c(Opcode.INVOKE_SUPER, 2, 0, 1, 0, 0, 0,
                new ImmutableMethodReference(REC, "onScrollStateChanged", List.of("I"), "V")));
        code.addInstruction(new BuilderInstruction10x(Opcode.RETURN_VOID));
        return new ImmutableMethod(owner.getType(), "onScrollStateChanged",
            List.of(new ImmutableMethodParameter("I", Set.of(), null)), "V", 1, Set.of(), Set.of(), code.getMethodImplementation());
    }
    static void leave(MethodImplementationBuilder code, Site site, boolean failed) {
        if (site == Site.HOME_VIEW) {
            call(code, ref("homeLeave", "V"));
        } else {
            // v0 holds the original exception on the error path. v1 is the boolean.
            code.addInstruction(new BuilderInstruction11n(Opcode.CONST_4, 1, failed ? 1 : 0));
            if (site == Site.STORY_VIEW) call(code, ref("storyLeave", "V", OBJ, "Z"), 2, 1);
            else call(code, ref("storyBatchDone", "V", OBJ, LIST, "Z"), 2, 3, 1);
        }
    }
    static List<Method> pageMethods(Method method, Site site) {
        boolean isStatic = (method.getAccessFlags() & 8) != 0;
        check(isStatic == (site == Site.HOME_BATCH || site == Site.REQUEST), "Changed dispatch: " + method);
        check(method.getImplementation() != null && (method.getAccessFlags() & (0x20 | 0x100 | 0x400)) == 0,
              "Unexpected method flags: " + method);
        var original = new ImmutableMethod(method.getDefiningClass(), "bilifilter940$" + method.getName(), method.getParameters(),
            method.getReturnType(), 2 | (isStatic ? 8 : 0), Set.of(), Set.of(),
            site == Site.HOME_VIEW ? observeListener(method) : method.getImplementation());
        int count = words(method.getParameterTypes()) + (isStatic ? 0 : 1);
        // Keep two locals. Every original parameter remains contiguous starting at v2.
        var code = new MethodImplementationBuilder(2 + count);
        switch (site) {
            case START -> call(code, ref("start","V","Landroid/content/Context;"), 2);
            case APPEND -> call(code, ref("homeAppend","V",OBJ,OBJ), 2, 3);
            case REFRESH -> call(code, ref("homeRefresh","V",OBJ,OBJ), 2, 3);
            case DOWN -> call(code, ref("homePullDown","V",OBJ), 2);
            case HOME_VIEW -> call(code, ref("homeEnter","V",OBJ,VIEW), 2, 3);
            case STORY_VIEW -> call(code, ref("storyEnter","V",OBJ,VIEW), 2, 3);
            case DESTROY -> call(code, ref("storyDestroy","V",OBJ), 2);
            case SCROLL -> call(code, ref("storyScroll","V",OBJ,"I"), 2, 3);
            case REQUEST -> {
                var types = new ArrayList<CharSequence>(method.getParameterTypes());
                types.set(0, OBJ);
                code.addInstruction(new BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, 2, count,
                    new ImmutableMethodReference(FEED,"storyRequest",types,"V")));
            }
            case STORY_BATCH -> {
                call(code, ref("storyBatch", LIST, OBJ, LIST), 2, 3);
                code.addInstruction(new BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 3));
            }
            case PRELOADED, HOME_BATCH -> { }
        }
        boolean withCleanup = site == Site.HOME_VIEW || site == Site.STORY_VIEW || site == Site.STORY_BATCH;
        var start = code.addLabel("hostStart");
        code.addInstruction(new BuilderInstruction3rc(isStatic ? Opcode.INVOKE_STATIC_RANGE : Opcode.INVOKE_DIRECT_RANGE,
                2, count, original));
        var stop = code.addLabel("hostEnd");
        if (method.getReturnType().equals("V")) {
            if (withCleanup) leave(code, site, false);
            code.addInstruction(new BuilderInstruction10x(Opcode.RETURN_VOID));
        } else {
            code.addInstruction(new BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0));
            if (site == Site.HOME_BATCH || site == Site.PRELOADED) {
                if (site == Site.HOME_BATCH) call(code, ref("homeResult", OBJ, OBJ), 0);
                else call(code, ref("storyPreloaded", LIST, LIST), 0);
                code.addInstruction(new BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0));
                if (site == Site.HOME_BATCH) code.addInstruction(new BuilderInstruction21c(Opcode.CHECK_CAST, 0,
                        new ImmutableTypeReference(method.getReturnType())));
            }
            code.addInstruction(new BuilderInstruction11x(Opcode.RETURN_OBJECT, 0));
        }
        if (withCleanup) {
            var handler = code.addLabel("onHostError");
            code.addInstruction(new BuilderInstruction11x(Opcode.MOVE_EXCEPTION, 0));
            leave(code, site, true);
            code.addInstruction(new BuilderInstruction11x(Opcode.THROW, 0));
            code.addCatch(start, stop, handler);
        }
        var entry = new ImmutableMethod(method.getDefiningClass(), method.getName(), method.getParameters(),
            method.getReturnType(), method.getAccessFlags(), method.getAnnotations(), method.getHiddenApiRestrictions(),
            code.getMethodImplementation());
        return site == Site.HOME_VIEW ? List.of(entry, original, homeListener()) : List.of(entry, original);
    }
    static void write(Path input, Path output, EnumSet<Site> seen, Set<String> changed) throws Exception {
        String name = input.getFileName().toString();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(input)));
        check(hash.equals(INPUT.get(name)), "Unexpected signed client's DEX: " + name);
        DexBackedDexFile old;
        try (var stream = new BufferedInputStream(Files.newInputStream(input))) { old = DexBackedDexFile.fromInputStream(null, stream); }
        var pool = new DexPool(old.getOpcodes());
        var owners = new HashSet<String>();
        SITES.keySet().forEach(s -> owners.add(s.substring(0, s.indexOf("->"))));
        owners.add(HOME_LIST);
        for (var type : old.getClasses()) {
            if (!owners.contains(type.getType())) { pool.internClass(type); continue; }
            check(changed.add(type.getType()), "Duplicate owner: " + type.getType());
            var methods = new ArrayList<Method>();
            for (var m : type.getMethods()) {
                check(!m.getName().startsWith("bilifilter940$"), "Already integrated");
                Site site = SITES.get(m.toString());
                if (site == null) methods.add(m);
                else {
                    check(seen.add(site), "Duplicate site: " + site);
                    methods.addAll(pageMethods(m, site));
                }
            }
            if (HOME_LIST.equals(type.getType())) {
                check(methods.stream().noneMatch(m -> m.getName().equals("onScrollStateChanged")), "Unexpected override");
                methods.add(scrollOverride(type));
            }
            pool.internClass(new ImmutableClassDef(type.getType(), type.getAccessFlags(), type.getSuperclass(),
                type.getInterfaces(), type.getSourceFile(), type.getAnnotations(), type.getFields(), methods));
        }
        var store = new FileDataStore(output.toFile());
        try { pool.writeTo(store); } finally { store.close(); }
        System.out.println("Written " + name);
    }
    public static void main(String[] args) throws Exception {
        var seen = EnumSet.noneOf(Site.class);
        var changed = new HashSet<String>();
        for (String name : List.of("classes11.dex", "classes15.dex", "classes21.dex")) {
            write(Path.of(args[0],name), Path.of(args[1],name), seen, changed);
        }
        check(seen.equals(EnumSet.allOf(Site.class)) && changed.contains(HOME_LIST), "Incomplete feed integration: " + seen);
        System.out.println("Verified 12 entry points and Pegasus-specific scroll and listener events.");
    }
}

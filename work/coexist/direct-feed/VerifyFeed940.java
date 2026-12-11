import com.android.tools.smali.baksmali.Adaptors.ClassDefinition;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.*;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.value.*;
import com.android.tools.smali.dexlib2.immutable.*;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import com.android.tools.smali.dexlib2.util.EncodedValueUtils;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Recover the baseline instructions from each integrated class and compare the actual DEX files. */
public class VerifyFeed940 {
    static final String FEED = "Ldev/tongyu/bilifilter/hook/Feed940;";
    static final String PREFIX = "bilifilter940$";
    static boolean nativePages;
    static Map<String, List<String>> CALLBACKS = Map.ofEntries(
        Map.entry("MainActivityV2;->onCreate", List.of("start")),
        Map.entry("ActionsKt;->avoidEmptyWindow", List.of("homeResult")),
        Map.entry("LoadMoreAction;->a", List.of("homeAppend")),
        Map.entry("RefreshAction;->a", List.of("homeRefresh")),
        Map.entry("PegasusFragment;->onViewCreated", List.of("homeEnter","homeLeave","homeLeave")),
        Map.entry("h;->onRefresh", List.of("homePullDown")),
        Map.entry("StoryVideoFragment;->onViewCreated", List.of("storyEnter","storyLeave","storyLeave")),
        Map.entry("StoryVideoFragment;->onDestroyView", List.of("storyDestroy")),
        Map.entry("StoryFeedResponse;->getItems", List.of("storyPreloaded")),
        Map.entry("StoryVideoFragment;->tf", List.of("storyRequest")),
        Map.entry("o0;->b", List.of("storyBatch","storyBatchDone","storyBatchDone")),
        Map.entry("StoryVideoFragment$f;->onScrollStateChanged", List.of("storyScroll")));
    static final Set<String> seen = new HashSet<>();
    static final Set<String> linked = new HashSet<>();
    static boolean scroll, listener, registered;
    static void require(boolean b, String what) { if (!b) throw new AssertionError(what); }
    static DexBackedDexFile read(Path path) throws IOException {
        try (var stream = new BufferedInputStream(Files.newInputStream(path))) {
            return DexBackedDexFile.fromInputStream(null, stream);
        }
    }
    static String render(ClassDef c) throws IOException {
        var options = new BaksmaliOptions();
        options.sequentialLabels = true;
        options.debugInfo = true;
        var text = new StringWriter();
        var writer = new BaksmaliWriter(text);
        new ClassDefinition(options, c).writeTo(writer);
        writer.flush();
        // A DEX writer can omit trailing constant fields initialized to the VM default.
        var defaults = new HashSet<String>();
        for (var f : c.getStaticFields()) {
            var v = f.getInitialValue();
            if (v == null || !EncodedValueUtils.isDefaultValue(v)) continue;
            if (v instanceof FloatEncodedValue a && Float.floatToRawIntBits(a.getValue()) != 0) continue;
            if (v instanceof DoubleEncodedValue a && Double.doubleToRawLongBits(a.getValue()) != 0) continue;
            defaults.add(f.getName() + ":" + f.getType());
        }
        var result = new StringBuilder();
        for (var line : text.toString().lines().toList()) {
            if (line.isBlank()) continue;
            int index = line.indexOf(" = ");
            if (index >= 0 && line.startsWith(".field ")) {
                String decl = line.substring(0, index);
                if (defaults.contains(decl.substring(decl.lastIndexOf(' ') + 1))) line = decl;
            }
            result.append(line).append('\n');
        }
        return result.toString();
    }
    static List<MethodReference> calls(Method m) {
        List<MethodReference> calls = new ArrayList<>();
        for (var op : m.getImplementation().getInstructions())
            if (op instanceof ReferenceInstruction r && r.getReference() instanceof MethodReference ref) calls.add(ref);
        return calls;
    }
    static ClassDef recover(ClassDef c) {
        var all = new HashMap<String,Method>();
        for (var m : c.getMethods()) all.put(m.toString(),m);
        var restored = new ArrayList<Method>();
        boolean changed = false;
        for (var m : all.values()) {
            if (m.getName().startsWith(PREFIX)) continue;
            if (c.getType().equals("Lcom/bilibili/pegasus/PegasusFragment;") && m.getName().equals("bilifilterListener940")) {
                require(!registered && calls(m).stream().map(Object::toString).toList().equals(List.of(
                    "Landroidx/recyclerview/widget/RecyclerView;->addOnScrollListener(Landroidx/recyclerview/widget/RecyclerView$OnScrollListener;)V",
                    FEED+"->homeListener(Ljava/lang/Object;Ljava/lang/Object;)V")), "Host listener registration and filter order");
                for (var op:m.getImplementation().getInstructions()) if (op instanceof Instruction35c r)
                    require(r.getRegisterCount()==2 && r.getRegisterC()==0 && r.getRegisterD()==1, "Listener register mismatch");
                linked.add(calls(m).get(1).toString()); registered=true; changed=true; continue;
            }
            if (c.getType().equals("Lcom/bilibili/pegasus/widget/PegasusTintRecyclerView;") &&
                m.getName().equals("onScrollStateChanged")) {
                require(!scroll && calls(m).stream().map(Object::toString).toList().equals(List.of(
                    FEED + "->homeDrag(Ljava/lang/Object;I)V", "Landroidx/recyclerview/widget/RecyclerView;->onScrollStateChanged(I)V")),
                    "Home recycler state must reach the existing superclass");
                linked.add(calls(m).get(0).toString());
                scroll = true; changed = true; continue;
            }
            String alias = m.toString().replace("->" + m.getName() + "(", "->" + PREFIX + m.getName() + "(");
            Method original = all.get(alias);
            if (original == null) { restored.add(m); continue; }
            changed = true;
            String key = c.getType().substring(c.getType().lastIndexOf('/')+1) + "->" + m.getName();
            require(seen.add(key) && CALLBACKS.containsKey(key), "Unexpected wrapper: " + key);
            require((original.getAccessFlags() & 2) != 0, "Host implementation must be private");
            List<String> events = new ArrayList<>();
            int forwarding = 0;
            for (var i : m.getImplementation().getInstructions()) {
                if (!(i instanceof ReferenceInstruction r) || !(r.getReference() instanceof MethodReference ref)) continue;
                if (ref.toString().equals(alias)) {
                    require(i instanceof Instruction3rc, "Host parameters must stay contiguous");
                    int words = (m.getAccessFlags() & 8) == 0 ? 1 : 0;
                    for (var p : m.getParameterTypes()) words += "J".contentEquals(p) || "D".contentEquals(p) ? 2 : 1;
                    var operands=(Instruction3rc)i;
                    int first = nativePages && (key.equals("ActionsKt;->avoidEmptyWindow") || key.equals("i;->addCommonParam")) ? 1 : 2;
                    require(operands.getStartRegister()==first && operands.getRegisterCount()==words, "Host operand mismatch");
                    forwarding++;
                } else {
                    require(ref.getDefiningClass().equals(FEED), "Unexpected page dependency");
                    events.add(ref.getName()); linked.add(ref.toString());
                }
            }
            require(forwarding==1 && events.equals(CALLBACKS.get(key)), "Callback order: "+key);
            int tries = m.getImplementation().getTryBlocks().size();
            require(tries==(events.size()==3 ? 1 : 0), "Cleanup handler missing: "+key);
            MethodImplementation body = original.getImplementation();
            if (key.equals("PegasusFragment;->onViewCreated")) {
                List<Instruction> ops=new ArrayList<>();
                for (var op:body.getInstructions()) {
                    if (op instanceof Instruction35c r && r.getReference() instanceof MethodReference ref &&
                        ref.getDefiningClass().equals(c.getType()) && ref.getName().equals("bilifilterListener940")) {
                        require(!listener && r.getRegisterCount()==2 && op.getOpcode()==Opcode.INVOKE_STATIC,"Only one home listener");
                        op=new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL,2,r.getRegisterC(),r.getRegisterD(),0,0,0,
                            new ImmutableMethodReference("Landroidx/recyclerview/widget/RecyclerView;","addOnScrollListener",
                                List.of("Landroidx/recyclerview/widget/RecyclerView$OnScrollListener;"),"V"));
                        listener=true;
                    }
                    ops.add(op);
                }
                body=new ImmutableMethodImplementation(body.getRegisterCount(),ops,body.getTryBlocks(),body.getDebugItems());
            }
            restored.add(new ImmutableMethod(c.getType(),m.getName(),m.getParameters(),m.getReturnType(),
                m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),body));
        }
        if (!changed) return c;
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),
                c.getAnnotations(),c.getFields(),restored);
    }
    public static void main(String[] args) throws Exception {
        var root=Path.of(args[0]); int total=0;
        nativePages = args.length > 1 && args[1].equals("native");
        if (nativePages) {
            var callbacks = new HashMap<>(CALLBACKS);
            callbacks.remove("MainActivityV2;->onCreate");
            callbacks.remove("h;->onRefresh");
            callbacks.put("i;->addCommonParam", List.of("homeParams"));
            CALLBACKS = Map.copyOf(callbacks);
        }
        var dexNames = nativePages ? List.of("classes11.dex","classes15.dex")
                                   : List.of("classes11.dex","classes15.dex","classes21.dex");
        for (String name : dexNames) {
            var old=new HashMap<String,ClassDef>();
            for (var c:read(root.resolve("base").resolve(name)).getClasses()) old.put(c.getType(),c);
            for (var c:read(root.resolve("new").resolve(name)).getClasses()) {
                var base=old.remove(c.getType());
                require(base!=null, "Missing baseline class "+c.getType());
                String before=render(base), after=render(recover(c));
                if (!before.equals(after)) {
                    int i=0, n=Math.min(before.length(),after.length());
                    while (i<n && before.charAt(i)==after.charAt(i)) i++;
                    String a=before.substring(Math.max(0,i-60),Math.min(i+130,before.length()));
                    String b=after.substring(Math.max(0,i-60),Math.min(i+130,after.length()));
                    throw new AssertionError("Host difference in "+c.getType()+" old ["+a+"] new ["+b+"]");
                }
                total++;
            }
            require(old.isEmpty(),"Missing baseline classes");
            System.out.println("Verified canonical host code in "+name);
        }
        require(seen.equals(CALLBACKS.keySet()) && listener && registered && scroll == !nativePages, "Missing page event");
        Set<String> exposed=new HashSet<>();
        for (var c:read(root.resolve("helper/classes.dex")).getClasses()) {
            require(c.getType().startsWith("Ldev/tongyu/bilifilter/"),"Unexpected client code namespace");
            for (var m:c.getMethods()) {
                require((m.getAccessFlags() & 0x100)==0,"Native method in filter");
                boolean pageEntry=m.getName().equals("start") || m.getName().startsWith("home") || m.getName().startsWith("story");
                if (c.getType().equals(FEED) && pageEntry && (m.getAccessFlags() & 9)==9) exposed.add(m.toString());
            }
        }
        require((nativePages || linked.size()==17) && exposed.equals(linked), "Compiled page and helper interfaces disagree: "+exposed+" / "+linked);
        System.out.println("Matched "+total+" existing class definitions and all "+linked.size()+" direct method descriptors.");
    }
}

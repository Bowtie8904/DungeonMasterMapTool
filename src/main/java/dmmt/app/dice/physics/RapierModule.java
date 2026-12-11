package dmmt.app.dice.physics;

import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The dice tray's physics engine: Rapier 0.21 (deterministic build) compiled to WebAssembly and executed in the JVM
 * by Chicory. {@code /dice/rapier_wasm3d_bg.wasm} is our own build of the browsers' {@code
 * @dimforge/rapier3d-deterministic-compat} 0.21.0 with the solver's stage blocks split into separate functions, so
 * Chicory can compile every function (see {@code tools/rapier-jvm-spike/rapier-build/}). Splitting changes code layout
 * only; {@code TraySimParityTest} checks that it computes exactly what the browsers' npm build computes.
 *
 * <p>This class stands in for the wasm-bindgen JS glue ({@code rapier_wasm3d.js}): it emulates the JS object heap the
 * module keeps handles into (closures, typed arrays, the {@code performance} object) and answers the module's imports.
 * Only what the tray uses is supported; other imports throw.
 *
 * <p>Not thread-safe: one module instance per sim, used from one thread.
 */
final class RapierModule {
    static final String RESOURCE = "/dice/rapier_wasm3d_bg.wasm";

    private static final Object UNDEFINED = new Object() {
        @Override public String toString() { return "undefined"; }
    };
    private static final Object NULL = new Object() {
        @Override public String toString() { return "null"; }
    };
    private static final Object GLOBAL = new Object();
    private static final Object PERFORMANCE = new Object();

    /** A JS function the module calls back ({@code f.call(this, a, b, c)}). */
    @FunctionalInterface
    interface JsFunction {
        Object call(Object... args);
    }

    /** A wasm-bindgen class instance created by an import (only its pointer matters here). */
    record Wrapped(String type, int ptr) { }

    private static volatile WasmModule parsed;
    private static volatile Function<Instance, com.dylibso.chicory.runtime.Machine> compiled;

    private final Instance instance;
    private final Memory memory;
    private final Map<String, ExportFunction> exports = new HashMap<>();
    private final Map<String, FunctionType> exportTypes = new HashMap<>();
    /** The JS heap of the glue: 1024 stack slots for borrowed objects, then undefined, null, true, false, then objects. */
    private Object[] heap = new Object[2048];
    private int heapLength;
    private int heapNext;
    private int stackPointer = 1024;

    RapierModule() {
        for (int i = 0; i < 1024; i++) heap[i] = UNDEFINED;
        heap[1024] = UNDEFINED;
        heap[1025] = NULL;
        heap[1026] = Boolean.TRUE;
        heap[1027] = Boolean.FALSE;
        heapLength = 1028;
        heapNext = heapLength;
        WasmModule module = module();
        // ByteArrayMemory is 10-20 % faster than the default ByteBuffer memory for Rapier's many small float loads.
        instance = Instance.builder(module).withImportValues(imports(module)).withMachineFactory(compiler(module))
            .withMemoryFactory(com.dylibso.chicory.runtime.ByteArrayMemory::new).build();
        memory = instance.memory();
    }

    /** Parses the module once per JVM (the parse and the bytecode compile are the slow part of starting). */
    static WasmModule module() {
        WasmModule m = parsed;
        if (m == null) {
            synchronized (RapierModule.class) {
                String override = System.getProperty("dmmt.dice.wasm"); // spike: try another Rapier build
                if (parsed == null && override != null) {
                    parsed = Parser.parse(java.nio.file.Path.of(override));
                }
                if (parsed == null) {
                    try (InputStream in = RapierModule.class.getResourceAsStream(RESOURCE)) {
                        if (in == null) throw new IllegalStateException("Missing " + RESOURCE + " (built from web/node_modules).");
                        parsed = Parser.parse(in);
                    } catch (IOException e) {
                        throw new IllegalStateException("Cannot read " + RESOURCE, e);
                    }
                }
                m = parsed;
            }
        }
        return m;
    }

    /** Where compiled module classes are cached between app starts (null: compile every start). */
    private static volatile java.nio.file.Path cacheDir = Optional.ofNullable(System.getProperty("dmmt.dice.cacheDir"))
        .map(java.nio.file.Path::of).orElse(null);

    /**
     * Caches the compiled physics classes under {@code dir} (cuts the first tray's start from seconds to about one).
     * Entries are keyed by the module's digest; the folder is per Chicory version, so an upgrade never loads classes
     * another compiler made. Without a known Chicory version nothing is cached.
     */
    static void cacheIn(java.nio.file.Path dir) {
        String version = chicoryVersion();
        cacheDir = dir == null || version == null ? null : dir.resolve("chicory-" + version);
    }

    /** The Chicory compiler's version from its jar name ({@code compiler-1.7.5.jar}), or null. */
    private static String chicoryVersion() {
        try {
            var source = MachineFactoryCompiler.class.getProtectionDomain().getCodeSource();
            String name = source == null ? "" : java.nio.file.Path.of(source.getLocation().toURI()).getFileName().toString();
            var m = java.util.regex.Pattern.compile("compiler-([0-9][0-9A-Za-z.\\-]*)\\.jar").matcher(name);
            return m.matches() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Function<Instance, com.dylibso.chicory.runtime.Machine> compiler(WasmModule module) {
        Function<Instance, com.dylibso.chicory.runtime.Machine> c = compiled;
        if (c == null) {
            synchronized (RapierModule.class) {
                if (compiled == null) {
                    var builder = MachineFactoryCompiler.builder(module)
                        .withInterpreterFallback(com.dylibso.chicory.compiler.InterpreterFallback.SILENT);
                    if (cacheDir != null) builder.withCache(new DirCache(cacheDir));
                    compiled = builder.compile();
                }
                c = compiled;
            }
        }
        return c;
    }

    /** Chicory's compile cache as files in one directory (keys hashed to file names). */
    private record DirCache(java.nio.file.Path dir) implements com.dylibso.chicory.compiler.Cache {
        @Override
        public byte[] get(String key) throws IOException {
            java.nio.file.Path file = file(key);
            return java.nio.file.Files.exists(file) ? java.nio.file.Files.readAllBytes(file) : null;
        }

        @Override
        public void putIfAbsent(String key, byte[] data) throws IOException {
            java.nio.file.Path file = file(key);
            if (java.nio.file.Files.exists(file)) return;
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path tmp = java.nio.file.Files.createTempFile(dir, "part", ".tmp");
            java.nio.file.Files.write(tmp, data);
            java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        private java.nio.file.Path file(String key) {
            try {
                byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return dir.resolve(java.util.HexFormat.of().formatHex(h) + ".bin");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ---- calls into the module ----

    /** Calls an export, converting each argument to the export's parameter type as the JS-to-wasm boundary does. */
    long[] call(String name, Object... args) {
        ExportFunction fn = exports.computeIfAbsent(name, instance::export);
        FunctionType type = exportTypes.computeIfAbsent(name, instance::exportType);
        List<ValType> params = type.params();
        long[] raw = new long[params.size()];
        for (int i = 0; i < raw.length; i++) raw[i] = toWasm(params.get(i), i < args.length ? args[i] : null);
        return fn.apply(raw);
    }

    int callI32(String name, Object... args) {
        return (int) call(name, args)[0];
    }

    float callF32(String name, Object... args) {
        return Float.intBitsToFloat((int) call(name, args)[0]);
    }

    double callF64(String name, Object... args) {
        return Double.longBitsToDouble(call(name, args)[0]);
    }

    /** A Rapier handle (an f64 whose bits pack index and generation) as returned to JS. */
    static Handle handle(double value) {
        return new Handle(value);
    }

    /** A wasm value from a Java value: numbers as JS numbers, booleans as 1/0, handles as their f64, null as undefined. */
    private static long toWasm(ValType type, Object v) {
        double d;
        if (v instanceof Handle h) d = h.value();
        else if (v instanceof Boolean b) d = b ? 1 : 0;
        else if (v instanceof Number n) d = n.doubleValue();
        else d = Double.NaN;
        if (type.equals(ValType.I32)) return toInt32(d);
        if (type.equals(ValType.F32)) return Float.floatToRawIntBits((float) d) & 0xffffffffL;
        if (type.equals(ValType.F64)) return Double.doubleToRawLongBits(d);
        if (type.equals(ValType.I64)) return (long) d;
        throw new IllegalStateException("Unsupported wasm type " + type);
    }

    private static int toInt32(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return 0;
        return (int) (long) d;
    }

    // ---- the JS heap ----

    int addHeapObject(Object obj) {
        if (heapNext == heapLength) {
            if (heapLength == heap.length) heap = java.util.Arrays.copyOf(heap, heap.length * 2);
            heap[heapLength] = heapLength + 1;
            heapLength++;
        }
        int idx = heapNext;
        heapNext = (Integer) heap[idx];
        heap[idx] = obj;
        return idx;
    }

    /** Lends an object for the duration of one call; {@link #releaseBorrowed} must follow in a finally. */
    int addBorrowedObject(Object obj) {
        if (stackPointer == 1) throw new IllegalStateException("out of js stack");
        heap[--stackPointer] = obj;
        return stackPointer;
    }

    void releaseBorrowed() {
        heap[stackPointer++] = UNDEFINED;
    }

    Object getObject(int idx) {
        return heap[idx];
    }

    Object takeObject(int idx) {
        Object ret = heap[idx];
        if (idx >= 1028) {
            heap[idx] = heapNext;
            heapNext = idx;
        }
        return ret;
    }

    static Object undefined() {
        return UNDEFINED;
    }

    static Object nullValue() {
        return NULL;
    }

    Memory memory() {
        return memory;
    }

    // ---- imports ----

    private ImportValues imports(WasmModule module) {
        List<ImportFunction> fns = new ArrayList<>();
        var section = module.importSection();
        for (int i = 0; i < section.importCount(); i++) {
            if (!(section.getImport(i) instanceof FunctionImport fi)) continue;
            FunctionType type = module.typeSection().getType(fi.typeIndex());
            String name = fi.name();
            fns.add(new HostFunction(fi.module(), name, type, (inst, args) -> {
                Object ret = onImport(name, numbers(type, args));
                if (type.returns().isEmpty()) return null;
                return new long[] {toWasm(type.returns().get(0), ret)};
            }));
        }
        return ImportValues.builder().withFunctions(fns).build();
    }

    /** Import arguments as the JS numbers the glue receives (i32 signed, f32 widened, f64 as is). */
    private static double[] numbers(FunctionType type, long[] args) {
        double[] out = new double[args.length];
        for (int i = 0; i < args.length; i++) {
            ValType t = type.params().get(i);
            if (t.equals(ValType.I32)) out[i] = (int) args[i];
            else if (t.equals(ValType.F32)) out[i] = Float.intBitsToFloat((int) args[i]);
            else if (t.equals(ValType.F64)) out[i] = Double.longBitsToDouble(args[i]);
            else out[i] = args[i];
        }
        return out;
    }

    /** One import of the glue ({@code __wbg_get_imports} in rapier_wasm3d.js), by its name without the hash suffix. */
    private Object onImport(String fullName, double[] a) {
        String name = fullName.replaceFirst("_[0-9a-f]{16}$", "");
        switch (name) {
            case "__wbg___wbindgen_boolean_get" -> {
                Object v = getObject((int) a[0]);
                return v instanceof Boolean b ? (b ? 1 : 0) : 0xFFFFFF;
            }
            case "__wbg___wbindgen_is_function" -> {
                return getObject((int) a[0]) instanceof JsFunction;
            }
            case "__wbg___wbindgen_is_undefined" -> {
                return getObject((int) a[0]) == UNDEFINED;
            }
            case "__wbg___wbindgen_number_get" -> {
                Object obj = getObject((int) a[1]);
                int ptr = (int) a[0];
                boolean some = obj instanceof Double;
                memory.writeF64(ptr + 8, some ? (Double) obj : 0);
                memory.writeI32(ptr, some ? 1 : 0);
                return null;
            }
            case "__wbg___wbindgen_throw" -> throw new IllegalStateException("Rapier: " + memory.readString((int) a[0], (int) a[1]));
            case "__wbg_call" -> {
                return callJs(a);
            }
            case "__wbg_length" -> {
                Object o = getObject((int) a[0]);
                if (o instanceof byte[] b) return b.length;
                if (o instanceof float[] f) return f.length;
                throw new IllegalStateException("length of " + o);
            }
            case "__wbg_new_from_slice" -> {
                return addHeapObject(memory.readBytes((int) a[0], (int) a[1]));
            }
            case "__wbg_new_with_length" -> {
                return addHeapObject(new float[(int) a[0]]);
            }
            case "__wbg_now" -> {
                return 0.0; // performance.now(): only Rapier's profiling timers read it
            }
            case "__wbg_performance" -> {
                return addHeapObject(PERFORMANCE);
            }
            case "__wbg_prototypesetcall" -> {
                memory.write((int) a[0], (byte[]) getObject((int) a[2]), 0, (int) a[1]);
                return null;
            }
            case "__wbg_rawcontactforceevent_new" -> {
                return addHeapObject(new Wrapped("RawContactForceEvent", (int) a[0]));
            }
            case "__wbg_rawraycolliderintersection_new" -> {
                return addHeapObject(new Wrapped("RawRayColliderIntersection", (int) a[0]));
            }
            case "__wbg_rawsoftbodytearevent_new" -> {
                return addHeapObject(new Wrapped("RawSoftBodyTearEvent", (int) a[0]));
            }
            case "__wbg_set" -> {
                float[] target = (float[]) getObject((int) a[0]);
                int ptr = (int) a[1];
                for (int i = 0; i < (int) a[2]; i++) target[i] = memory.readFloat(ptr + 4 * i);
                return null;
            }
            case "__wbg_set_index" -> {
                ((float[]) getObject((int) a[0]))[(int) a[1]] = (float) a[2];
                return null;
            }
            case "__wbg_static_accessor_GLOBAL", "__wbg_static_accessor_GLOBAL_THIS" -> {
                return addHeapObject(GLOBAL);
            }
            case "__wbg_static_accessor_SELF", "__wbg_static_accessor_WINDOW" -> {
                return 0;
            }
            case "__wbindgen_generic_0000000000000001" -> {
                return addHeapObject(a[0]); // a double handed to JS as an object reference
            }
            case "__wbindgen_object_clone_ref" -> {
                return addHeapObject(getObject((int) a[0]));
            }
            case "__wbindgen_object_drop_ref" -> {
                takeObject((int) a[0]);
                return null;
            }
            default -> throw new IllegalStateException("Rapier import not supported in the JVM: " + fullName);
        }
    }

    /** {@code f.call(thisArg, ...args)}; the result goes back on the heap, as the glue's {@code handleError} wrapper does. */
    private Object callJs(double[] a) {
        Object f = getObject((int) a[0]);
        if (!(f instanceof JsFunction fn)) throw new IllegalStateException("Rapier called a non-function: " + f);
        Object[] args = new Object[a.length - 2];
        for (int i = 0; i < args.length; i++) args[i] = getObject((int) a[i + 2]);
        Object ret = fn.call(args);
        return addHeapObject(ret == null ? UNDEFINED : ret);
    }

    /** A Rapier handle as the glue hands it to JS: an f64 (its bits pack arena index and generation). */
    record Handle(double value) {
        long bits() {
            return Double.doubleToRawLongBits(value);
        }
    }
}

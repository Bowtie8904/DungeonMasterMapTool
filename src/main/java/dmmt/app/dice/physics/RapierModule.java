package dmmt.app.dice.physics;

import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.Export;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

/**
 * The dice tray's physics engine: Rapier 0.21 (deterministic build) compiled to WebAssembly, run as native code by
 * Wasmtime where it is available ({@link WasmtimeEngine}: the Windows build bundles it) and in pure Java by Chicory
 * everywhere else ({@link ChicoryEngine}); {@code -Ddmmt.dice.engine=chicory|wasmtime} forces one. {@code /dice/rapier_wasm3d_bg.wasm} is our own build of the browsers' {@code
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

    private static final Logger LOG = Logger.getLogger(RapierModule.class.getName());
    private static volatile WasmModule parsed;
    private static volatile byte[] bytes;
    private static volatile String lastEngine;

    private final WasmEngine engine;
    private final Map<String, FunctionType> exportTypes = new HashMap<>();
    /** The JS heap of the glue: 1024 stack slots for borrowed objects, then undefined, null, true, false, then objects. */
    private Object[] heap = new Object[2048];
    private int heapLength;
    private int heapNext;
    private int stackPointer = 1024;

    RapierModule() {
        this(System.getProperty("dmmt.dice.engine", "auto"));
    }

    /** {@code choice}: {@code auto} (Wasmtime where available, else Chicory), {@code chicory} or {@code wasmtime}. */
    RapierModule(String choice) {
        for (int i = 0; i < 1024; i++) heap[i] = UNDEFINED;
        heap[1024] = UNDEFINED;
        heap[1025] = NULL;
        heap[1026] = Boolean.TRUE;
        heap[1027] = Boolean.FALSE;
        heapLength = 1028;
        heapNext = heapLength;
        WasmModule module = module();
        WasmEngine.Imports imports = this::onImportRaw;
        boolean wasmtime = !choice.equals("chicory") && (choice.equals("wasmtime") || WasmtimeEngine.available(module, bytes));
        engine = wasmtime ? new WasmtimeEngine(module, bytes, imports) : new ChicoryEngine(module, imports);
        if (!engine.name().equals(lastEngine)) {
            lastEngine = engine.name();
            LOG.info(() -> "Dice physics engine: " + engine.name());
        }
    }

    /** True when the native engine can run here (loads it on first call). */
    static boolean wasmtimeAvailable() {
        WasmModule m = module();
        return WasmtimeEngine.available(m, bytes);
    }

    /** The engine running this module ({@code chicory} or {@code wasmtime}). */
    String engineName() {
        return engine.name();
    }

    /** Frees the module instance (native memory with Wasmtime). */
    void close() {
        engine.close();
    }

    /** Parses the module once per JVM; {@code -Ddmmt.dice.wasm} loads another Rapier build (for experiments). */
    static WasmModule module() {
        WasmModule m = parsed;
        if (m == null) {
            synchronized (RapierModule.class) {
                if (parsed == null) {
                    String override = System.getProperty("dmmt.dice.wasm");
                    try (InputStream in = override != null ? java.nio.file.Files.newInputStream(java.nio.file.Path.of(override))
                            : RapierModule.class.getResourceAsStream(RESOURCE)) {
                        if (in == null) throw new IllegalStateException("Missing " + RESOURCE);
                        bytes = in.readAllBytes();
                        parsed = Parser.parse(bytes);
                    } catch (IOException e) {
                        throw new IllegalStateException("Cannot read " + RESOURCE, e);
                    }
                }
                m = parsed;
            }
        }
        return m;
    }

    /** The type of the exported function {@code name}. */
    static FunctionType exportType(WasmModule module, String name) {
        var exports = module.exportSection();
        for (int i = 0; i < exports.exportCount(); i++) {
            Export e = exports.getExport(i);
            if (!e.name().equals(name) || e.exportType() != ExternalType.FUNCTION) continue;
            int imported = module.importSection().count(ExternalType.FUNCTION);
            int index = e.index();
            if (index < imported) throw new IllegalStateException(name + " re-exports an import");
            return module.functionSection().getFunctionType(index - imported, module.typeSection());
        }
        throw new IllegalStateException("Rapier has no export " + name);
    }

    // ---- calls into the module ----

    /** Calls an export, converting each argument to the export's parameter type as the JS-to-wasm boundary does. */
    long[] call(String name, Object... args) {
        FunctionType type = exportTypes.computeIfAbsent(name, n -> exportType(module(), n));
        var params = type.params();
        long[] raw = new long[params.size()];
        for (int i = 0; i < raw.length; i++) raw[i] = toWasm(params.get(i), i < args.length ? args[i] : null);
        return engine.call(name, raw);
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

    WasmEngine.WasmMemory memory() {
        return engine.memory();
    }

    // ---- imports ----

    /** An import call from the engine: raw wasm values in, raw results out. */
    private long[] onImportRaw(String name, FunctionType type, long[] args) {
        Object ret = onImport(name, numbers(type, args));
        if (type.returns().isEmpty()) return null;
        return new long[] {toWasm(type.returns().get(0), ret)};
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
                memory().writeF64(ptr + 8, some ? (Double) obj : 0);
                memory().writeI32(ptr, some ? 1 : 0);
                return null;
            }
            case "__wbg___wbindgen_throw" -> throw new IllegalStateException("Rapier: " + memory().readString((int) a[0], (int) a[1]));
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
                return addHeapObject(memory().readBytes((int) a[0], (int) a[1]));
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
                memory().write((int) a[0], (byte[]) getObject((int) a[2]), 0, (int) a[1]);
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
                for (int i = 0; i < (int) a[2]; i++) target[i] = memory().readFloat(ptr + 4 * i);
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

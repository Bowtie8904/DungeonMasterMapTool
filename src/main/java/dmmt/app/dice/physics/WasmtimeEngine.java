package dmmt.app.dice.physics;

import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Runs the module as native code with Wasmtime (Cranelift), through its C API and Java's foreign function API: about as
 * fast as the browsers' engines. Windows x64 only: {@code wasmtime.dll} (Wasmtime {@value #VERSION}, the official
 * release) is bundled by the Windows build at {@value #RESOURCE} and extracted to the temp folder once;
 * {@code -Ddmmt.dice.wasmtime=<path>} points at another copy. Where it is missing or fails to load, {@link #available()}
 * is false and the tray uses {@link ChicoryEngine}. {@code TraySimParityTest} checks it computes what the browsers do.
 *
 * <p>Calls use the "unchecked" C API (raw 16-byte values, no per-value type objects). Host functions get the caller's
 * context, and calls made back into the module from inside one use it (the store is busy then). An exception in a host
 * function never unwinds through native code: it becomes a trap, and the outer call rethrows it.
 */
final class WasmtimeEngine implements WasmEngine {
    private static final Logger LOG = Logger.getLogger(WasmtimeEngine.class.getName());
    static final String VERSION = "51.0.0";
    static final String RESOURCE = "/dice/native/windows-x64/wasmtime.dll";
    private static final int VAL = 16;
    private static final int MAX_SLOTS = 64;
    private static final byte WASM_I32 = 0, WASM_I64 = 1, WASM_F32 = 2, WASM_F64 = 3;
    private static final int EXTERN_FUNC = 0, EXTERN_MEMORY = 3;
    /** {@code wasmtime_extern_t}: a kind byte, then an 8-byte aligned union (func and memory are 16 bytes). */
    private static final long EXTERN_SIZE = 64, EXTERN_OF = 8;

    private static volatile Native shared;
    private static volatile Throwable loadFailure;

    private final Native n;
    private final WasmModule module;
    private final Imports imports;
    private final Arena arena = Arena.ofShared();
    private MemorySegment store;
    private MemorySegment linker;
    private MemorySegment instance;
    private MemorySegment memoryExtern;
    private final List<FunctionImport> importList = new ArrayList<>();
    private final List<FunctionType> importTypes = new ArrayList<>();
    private final Map<String, Export> exports = new HashMap<>();
    private final List<MemorySegment> buffers = new ArrayList<>();
    private final List<MemorySegment> trapSlots = new ArrayList<>();
    private int depth;
    /** The context calls use: the store's, or inside a host function the caller's. */
    private MemorySegment ctx;
    /** The linear memory as last seen; null after anything that may have grown it. */
    private MemorySegment mem;
    private Throwable pending;
    private final WasmMemory memoryView = new NativeMemory();

    private record Export(MemorySegment func, FunctionType type) { }

    /** True when the native library and the compiled module are ready (loads them on first call). */
    static boolean available(WasmModule module, byte[] bytes) {
        return nativeFor(module, bytes) != null;
    }

    /** Why the native engine is unavailable, for the log (null when it is available or was not tried). */
    static Throwable loadFailure() {
        return loadFailure;
    }

    WasmtimeEngine(WasmModule module, byte[] bytes, Imports imports) {
        this.n = nativeFor(module, bytes);
        if (n == null) throw new IllegalStateException("Wasmtime is not available", loadFailure);
        this.module = module;
        this.imports = imports;
        try {
            store = (MemorySegment) n.storeNew.invokeExact(n.engine, MemorySegment.NULL, MemorySegment.NULL);
            ctx = (MemorySegment) n.storeContext.invokeExact(store);
            linker = (MemorySegment) n.linkerNew.invokeExact(n.engine);
            defineImports();
            instance = arena.allocate(16, 8);
            MemorySegment trap = arena.allocate(ADDRESS);
            check((MemorySegment) n.linkerInstantiate.invokeExact(linker, ctx, n.module, instance, trap), trap);
            memoryExtern = exportExtern("memory", EXTERN_MEMORY).asSlice(EXTERN_OF, 16);
        } catch (Throwable t) {
            close();
            throw t instanceof RuntimeException r ? r : new IllegalStateException(t);
        }
    }

    // ---- loading ----

    /** The loaded library, engine and compiled module, made once per JVM; null when unavailable. */
    private static Native nativeFor(WasmModule module, byte[] bytes) {
        Native loaded = shared;
        if (loaded != null || loadFailure != null) return loaded;
        synchronized (WasmtimeEngine.class) {
            if (shared != null || loadFailure != null) return shared;
            try {
                Path dll = libraryPath();
                if (dll == null) throw new IllegalStateException("no Wasmtime library for " + platform());
                long t0 = System.nanoTime();
                shared = new Native(dll, bytes);
                LOG.info(() -> "Dice physics: Wasmtime " + VERSION + " loaded and compiled the module in "
                        + (System.nanoTime() - t0) / 1_000_000 + " ms");
            } catch (Throwable t) {
                loadFailure = t;
                LOG.log(Level.INFO, "Dice physics: Wasmtime not available, using Chicory (" + t.getMessage() + ")");
            }
            return shared;
        }
    }

    private static String platform() {
        return System.getProperty("os.name") + " " + System.getProperty("os.arch");
    }

    /** {@code -Ddmmt.dice.wasmtime}, else the bundled DLL extracted to the temp folder (Windows x64 only), else null. */
    private static Path libraryPath() throws IOException {
        String override = System.getProperty("dmmt.dice.wasmtime");
        if (override != null && !override.isBlank()) return Path.of(override);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!os.startsWith("windows") || !(arch.equals("amd64") || arch.equals("x86_64"))) return null;
        try (InputStream in = WasmtimeEngine.class.getResourceAsStream(RESOURCE)) {
            if (in == null) return null;
            byte[] dll = in.readAllBytes();
            Path dir = Path.of(System.getProperty("java.io.tmpdir"), "dmmt-dice-physics", "wasmtime-" + VERSION);
            Path file = dir.resolve("wasmtime.dll");
            if (!Files.isRegularFile(file) || Files.size(file) != dll.length) {
                Files.createDirectories(dir);
                Path tmp = Files.createTempFile(dir, "wasmtime", ".tmp");
                Files.write(tmp, dll);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException inUse) {
                    // Another app instance has it loaded (Windows locks it); that copy is the same file.
                    Files.deleteIfExists(tmp);
                    if (!Files.isRegularFile(file)) throw inUse;
                }
            }
            return file;
        }
    }

    /** The C functions used, the engine and the compiled module: shared by every instance. */
    private static final class Native {
        final MethodHandle storeNew, storeContext, storeDelete, linkerNew, linkerDefine, linkerInstantiate, linkerDelete,
                exportGet, callUnchecked, memoryData, memoryDataSize, callerContext, errorMessage, errorDelete,
                trapMessage, trapDelete, trapNew, valtypeNew, valtypeVecNew, valtypeVecNewEmpty, functypeNew,
                functypeDelete, byteVecDelete;
        final MemorySegment engine;
        final MemorySegment module;

        Native(Path dll, byte[] bytes) throws Throwable {
            Linker linker = Linker.nativeLinker();
            SymbolLookup lib = SymbolLookup.libraryLookup(dll, Arena.global());
            MethodHandle configNew = handle(linker, lib, "wasm_config_new", FunctionDescriptor.of(ADDRESS));
            MethodHandle engineNew = handle(linker, lib, "wasm_engine_new_with_config", FunctionDescriptor.of(ADDRESS, ADDRESS));
            MethodHandle moduleNew = handle(linker, lib, "wasmtime_module_new",
                    FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));
            storeNew = handle(linker, lib, "wasmtime_store_new", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS));
            storeContext = handle(linker, lib, "wasmtime_store_context", FunctionDescriptor.of(ADDRESS, ADDRESS));
            storeDelete = handle(linker, lib, "wasmtime_store_delete", FunctionDescriptor.ofVoid(ADDRESS));
            linkerNew = handle(linker, lib, "wasmtime_linker_new", FunctionDescriptor.of(ADDRESS, ADDRESS));
            linkerDefine = handle(linker, lib, "wasmtime_linker_define_func_unchecked", FunctionDescriptor.of(ADDRESS,
                    ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
            linkerInstantiate = handle(linker, lib, "wasmtime_linker_instantiate",
                    FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
            linkerDelete = handle(linker, lib, "wasmtime_linker_delete", FunctionDescriptor.ofVoid(ADDRESS));
            exportGet = handle(linker, lib, "wasmtime_instance_export_get",
                    FunctionDescriptor.of(JAVA_BOOLEAN, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));
            callUnchecked = handle(linker, lib, "wasmtime_func_call_unchecked",
                    FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));
            memoryData = handle(linker, lib, "wasmtime_memory_data", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
            memoryDataSize = handle(linker, lib, "wasmtime_memory_data_size", FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS));
            callerContext = handle(linker, lib, "wasmtime_caller_context", FunctionDescriptor.of(ADDRESS, ADDRESS));
            errorMessage = handle(linker, lib, "wasmtime_error_message", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
            errorDelete = handle(linker, lib, "wasmtime_error_delete", FunctionDescriptor.ofVoid(ADDRESS));
            trapMessage = handle(linker, lib, "wasm_trap_message", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
            trapDelete = handle(linker, lib, "wasm_trap_delete", FunctionDescriptor.ofVoid(ADDRESS));
            trapNew = handle(linker, lib, "wasmtime_trap_new", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG));
            valtypeNew = handle(linker, lib, "wasm_valtype_new", FunctionDescriptor.of(ADDRESS, JAVA_BYTE));
            valtypeVecNew = handle(linker, lib, "wasm_valtype_vec_new", FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, ADDRESS));
            valtypeVecNewEmpty = handle(linker, lib, "wasm_valtype_vec_new_empty", FunctionDescriptor.ofVoid(ADDRESS));
            functypeNew = handle(linker, lib, "wasm_functype_new", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
            functypeDelete = handle(linker, lib, "wasm_functype_delete", FunctionDescriptor.ofVoid(ADDRESS));
            byteVecDelete = handle(linker, lib, "wasm_byte_vec_delete", FunctionDescriptor.ofVoid(ADDRESS));

            engine = (MemorySegment) engineNew.invokeExact((MemorySegment) configNew.invokeExact());
            if (engine.equals(MemorySegment.NULL)) throw new IllegalStateException("wasm_engine_new failed");
            try (Arena a = Arena.ofConfined()) {
                MemorySegment wasm = a.allocate(bytes.length);
                wasm.copyFrom(MemorySegment.ofArray(bytes));
                MemorySegment out = a.allocate(ADDRESS);
                MemorySegment err = (MemorySegment) moduleNew.invokeExact(engine, wasm, (long) bytes.length, out);
                if (!err.equals(MemorySegment.NULL)) throw new IllegalStateException("Wasmtime cannot compile Rapier: " + message(err, true));
                module = out.get(ADDRESS, 0);
            }
        }

        private static MethodHandle handle(Linker linker, SymbolLookup lib, String name, FunctionDescriptor fd) {
            return linker.downcallHandle(lib.find(name).orElseThrow(() -> new IllegalStateException("missing " + name)), fd);
        }

        /** The text of an error (or trap) and deletes it. */
        String message(MemorySegment errOrTrap, boolean error) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment vec = a.allocate(16, 8);
                if (error) errorMessage.invokeExact(errOrTrap, vec);
                else trapMessage.invokeExact(errOrTrap, vec);
                long size = vec.get(JAVA_LONG, 0);
                MemorySegment data = vec.get(ADDRESS, 8);
                String text = size <= 0 || data.equals(MemorySegment.NULL) ? ""
                        : new String(data.reinterpret(size).toArray(JAVA_BYTE), StandardCharsets.UTF_8);
                byteVecDelete.invokeExact(vec);
                if (error) errorDelete.invokeExact(errOrTrap);
                else trapDelete.invokeExact(errOrTrap);
                return text.replace("\0", "");
            }
        }
    }

    // ---- imports ----

    private void defineImports() throws Throwable {
        MethodHandle target = MethodHandles.lookup().findVirtual(WasmtimeEngine.class, "onImport",
                MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class, MemorySegment.class, long.class))
                .bindTo(this);
        MemorySegment stub = Linker.nativeLinker().upcallStub(target,
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG), arena);
        var section = module.importSection();
        for (int i = 0; i < section.importCount(); i++) {
            if (!(section.getImport(i) instanceof FunctionImport fi)) continue;
            FunctionType type = module.typeSection().getType(fi.typeIndex());
            int index = importList.size();
            importList.add(fi);
            importTypes.add(type);
            MemorySegment functype = functype(type);
            byte[] mod = fi.module().getBytes(StandardCharsets.UTF_8), name = fi.name().getBytes(StandardCharsets.UTF_8);
            MemorySegment err = (MemorySegment) n.linkerDefine.invokeExact(linker, arena.allocateFrom(fi.module()), (long) mod.length,
                    arena.allocateFrom(fi.name()), (long) name.length, functype, stub, MemorySegment.ofAddress(index + 1L),
                    MemorySegment.NULL);
            n.functypeDelete.invokeExact(functype);
            check(err, null);
        }
    }

    private MemorySegment functype(FunctionType type) throws Throwable {
        MemorySegment params = valtypes(type.params()), results = valtypes(type.returns());
        return (MemorySegment) n.functypeNew.invokeExact(params, results);
    }

    private MemorySegment valtypes(List<ValType> types) throws Throwable {
        MemorySegment vec = arena.allocate(16, 8);
        if (types.isEmpty()) {
            n.valtypeVecNewEmpty.invokeExact(vec);
            return vec;
        }
        MemorySegment array = arena.allocate(MemoryLayout.sequenceLayout(types.size(), ADDRESS));
        for (int i = 0; i < types.size(); i++) {
            array.setAtIndex(ADDRESS, i, (MemorySegment) n.valtypeNew.invokeExact(kind(types.get(i))));
        }
        n.valtypeVecNew.invokeExact(vec, (long) types.size(), array);
        return vec;
    }

    private static byte kind(ValType t) {
        if (t.equals(ValType.I32)) return WASM_I32;
        if (t.equals(ValType.I64)) return WASM_I64;
        if (t.equals(ValType.F32)) return WASM_F32;
        if (t.equals(ValType.F64)) return WASM_F64;
        throw new IllegalStateException("Unsupported wasm type " + t);
    }

    /** The upcall for every import ({@code env} is its index + 1). Never lets an exception reach native code. */
    @SuppressWarnings("unused")
    private MemorySegment onImport(MemorySegment env, MemorySegment caller, MemorySegment argsAndResults, long count) {
        MemorySegment outer = ctx;
        try {
            int index = (int) env.address() - 1;
            FunctionType type = importTypes.get(index);
            ctx = (MemorySegment) n.callerContext.invokeExact(caller);
            mem = null;
            MemorySegment slots = argsAndResults.reinterpret(count * VAL);
            long[] args = new long[type.params().size()];
            for (int i = 0; i < args.length; i++) args[i] = read(slots, i, type.params().get(i));
            long[] results = imports.call(importList.get(index).name(), type, args);
            for (int i = 0; i < type.returns().size(); i++) write(slots, i, type.returns().get(i), results[i]);
            return MemorySegment.NULL;
        } catch (Throwable t) {
            if (pending == null) pending = t;
            try {
                byte[] msg = String.valueOf(t).getBytes(StandardCharsets.UTF_8);
                MemorySegment text = arena.allocate(msg.length + 1L);
                text.copyFrom(MemorySegment.ofArray(msg));
                return (MemorySegment) n.trapNew.invokeExact(text, (long) msg.length);
            } catch (Throwable fatal) {
                return MemorySegment.NULL; // cannot happen short of out-of-memory; the pending exception still surfaces
            }
        } finally {
            ctx = outer;
            mem = null;
        }
    }

    // ---- calls ----

    @Override
    public long[] call(String name, long[] args) {
        Export e = exports.computeIfAbsent(name, this::export);
        List<ValType> params = e.type().params(), returns = e.type().returns();
        int slots = Math.max(params.size(), returns.size());
        if (slots > MAX_SLOTS) throw new IllegalStateException(name + " takes too many values");
        while (buffers.size() <= depth) {
            buffers.add(arena.allocate((long) MAX_SLOTS * VAL, 16));
            trapSlots.add(arena.allocate(ADDRESS));
        }
        MemorySegment buf = buffers.get(depth), trap = trapSlots.get(depth);
        for (int i = 0; i < params.size(); i++) write(buf, i, params.get(i), args[i]);
        trap.set(ADDRESS, 0, MemorySegment.NULL);
        depth++;
        MemorySegment err;
        try {
            err = (MemorySegment) n.callUnchecked.invokeExact(ctx, e.func(), buf, (long) slots, trap);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        } finally {
            depth--;
            mem = null;
        }
        check(err, trap);
        long[] out = new long[returns.size()];
        for (int i = 0; i < out.length; i++) out[i] = read(buf, i, returns.get(i));
        return out;
    }

    private Export export(String name) {
        return new Export(exportExtern(name, EXTERN_FUNC).asSlice(EXTERN_OF, 16), RapierModule.exportType(module, name));
    }

    private MemorySegment exportExtern(String name, int kind) {
        try {
            MemorySegment item = arena.allocate(EXTERN_SIZE, 8);
            byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
            boolean found = (boolean) n.exportGet.invokeExact(ctx, instance, arena.allocateFrom(name), (long) bytes.length, item);
            if (!found || item.get(JAVA_BYTE, 0) != kind) throw new IllegalStateException("Rapier has no export " + name);
            return item;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static long read(MemorySegment slots, int i, ValType t) {
        long off = (long) i * VAL;
        if (t.equals(ValType.I32) || t.equals(ValType.F32)) {
            int v = slots.get(ValueLayout.JAVA_INT, off);
            return t.equals(ValType.F32) ? v & 0xffffffffL : v;
        }
        return slots.get(JAVA_LONG, off);
    }

    private static void write(MemorySegment slots, int i, ValType t, long v) {
        long off = (long) i * VAL;
        slots.set(JAVA_LONG, off + 8, 0);
        if (t.equals(ValType.I32) || t.equals(ValType.F32)) {
            slots.set(JAVA_LONG, off, 0);
            slots.set(ValueLayout.JAVA_INT, off, (int) v);
        } else {
            slots.set(JAVA_LONG, off, v);
        }
    }

    /** Throws for an error or a trap (rethrowing an exception a host function raised). */
    private void check(MemorySegment err, MemorySegment trapSlot) {
        try {
            if (err != null && !err.equals(MemorySegment.NULL)) {
                String msg = n.message(err, true);
                throw failure("Wasmtime: " + msg);
            }
            MemorySegment trap = trapSlot == null ? MemorySegment.NULL : trapSlot.get(ADDRESS, 0);
            if (!trap.equals(MemorySegment.NULL)) {
                String msg = n.message(trap, false);
                throw failure("Rapier trapped: " + msg);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private RuntimeException failure(String message) {
        Throwable cause = pending;
        pending = null;
        if (cause instanceof RuntimeException r) return r;
        return new IllegalStateException(message, cause);
    }

    // ---- memory ----

    @Override
    public WasmMemory memory() {
        return memoryView;
    }

    private MemorySegment mem() {
        MemorySegment m = mem;
        if (m == null) {
            try {
                MemorySegment data = (MemorySegment) n.memoryData.invokeExact(ctx, memoryExtern);
                long size = (long) n.memoryDataSize.invokeExact(ctx, memoryExtern);
                m = data.reinterpret(size);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
            mem = m;
        }
        return m;
    }

    private final class NativeMemory implements WasmMemory {
        @Override public int readInt(int addr) { return mem().get(ValueLayout.JAVA_INT_UNALIGNED, Integer.toUnsignedLong(addr)); }
        @Override public long readLong(int addr) { return mem().get(ValueLayout.JAVA_LONG_UNALIGNED, Integer.toUnsignedLong(addr)); }
        @Override public float readFloat(int addr) { return mem().get(ValueLayout.JAVA_FLOAT_UNALIGNED, Integer.toUnsignedLong(addr)); }

        @Override
        public byte[] readBytes(int addr, int len) {
            return mem().asSlice(Integer.toUnsignedLong(addr), len).toArray(JAVA_BYTE);
        }

        @Override public void writeI32(int addr, int value) { mem().set(ValueLayout.JAVA_INT_UNALIGNED, Integer.toUnsignedLong(addr), value); }
        @Override public void writeF32(int addr, float value) { mem().set(ValueLayout.JAVA_FLOAT_UNALIGNED, Integer.toUnsignedLong(addr), value); }
        @Override public void writeF64(int addr, double value) { mem().set(ValueLayout.JAVA_DOUBLE_UNALIGNED, Integer.toUnsignedLong(addr), value); }

        @Override
        public void write(int addr, byte[] data, int offset, int len) {
            MemorySegment.copy(MemorySegment.ofArray(data), offset, mem(), Integer.toUnsignedLong(addr), len);
        }
    }

    @Override
    public String name() {
        return "wasmtime";
    }

    @Override
    public void close() {
        try {
            if (linker != null) n.linkerDelete.invokeExact(linker);
            if (store != null) n.storeDelete.invokeExact(store);
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Could not free a Wasmtime store", t);
        }
        arena.close();
    }
}

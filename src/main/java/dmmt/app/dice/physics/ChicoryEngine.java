package dmmt.app.dice.physics;

import com.dylibso.chicory.compiler.InterpreterFallback;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.ByteArrayMemory;
import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Machine;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.FunctionType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs the module in pure Java with Chicory: the wasm is compiled to JVM bytecode once per JVM (seconds; cached on disk
 * with {@link #cacheIn}). Works on every platform; about 15x slower than native code, see
 * {@code tools/rapier-jvm-spike/README.md}.
 */
final class ChicoryEngine implements WasmEngine {
    private static volatile Function<Instance, Machine> compiled;
    /** Where compiled module classes are cached between app starts (null: compile every start). */
    private static volatile Path cacheDir = System.getProperty("dmmt.dice.cacheDir") == null ? null
            : Path.of(System.getProperty("dmmt.dice.cacheDir"));

    private final Instance instance;
    private final Map<String, ExportFunction> exports = new HashMap<>();
    private final WasmMemory memory;

    ChicoryEngine(WasmModule module, Imports imports) {
        // ByteArrayMemory is 10-20 % faster than the default ByteBuffer memory for Rapier's many small float loads.
        instance = Instance.builder(module).withImportValues(importValues(module, imports))
                .withMachineFactory(compiler(module)).withMemoryFactory(ByteArrayMemory::new).build();
        memory = new ChicoryMemory(instance.memory());
    }

    @Override
    public long[] call(String name, long[] args) {
        return exports.computeIfAbsent(name, instance::export).apply(args);
    }

    @Override
    public WasmMemory memory() {
        return memory;
    }

    @Override
    public String name() {
        return "chicory";
    }

    @Override
    public void close() {
        // Garbage-collected.
    }

    /**
     * Caches the compiled physics classes under {@code dir} (cuts the first tray's start from seconds to about one).
     * Entries are keyed by the module's digest; the folder is per Chicory version, so an upgrade never loads classes
     * another compiler made. Without a known Chicory version nothing is cached.
     */
    static void cacheIn(Path dir) {
        String version = chicoryVersion();
        cacheDir = dir == null || version == null ? null : dir.resolve("chicory-" + version);
    }

    /** The Chicory compiler's version from its jar name ({@code compiler-1.7.5.jar}), or null. */
    private static String chicoryVersion() {
        try {
            var source = MachineFactoryCompiler.class.getProtectionDomain().getCodeSource();
            String name = source == null ? "" : Path.of(source.getLocation().toURI()).getFileName().toString();
            Matcher m = Pattern.compile("compiler-([0-9][0-9A-Za-z.\\-]*)\\.jar").matcher(name);
            return m.matches() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Function<Instance, Machine> compiler(WasmModule module) {
        Function<Instance, Machine> c = compiled;
        if (c == null) {
            synchronized (ChicoryEngine.class) {
                if (compiled == null) {
                    var builder = MachineFactoryCompiler.builder(module).withInterpreterFallback(InterpreterFallback.SILENT);
                    if (cacheDir != null) builder.withCache(new DirCache(cacheDir));
                    compiled = builder.compile();
                }
                c = compiled;
            }
        }
        return c;
    }

    private static ImportValues importValues(WasmModule module, Imports imports) {
        List<ImportFunction> fns = new ArrayList<>();
        var section = module.importSection();
        for (int i = 0; i < section.importCount(); i++) {
            if (!(section.getImport(i) instanceof FunctionImport fi)) continue;
            FunctionType type = module.typeSection().getType(fi.typeIndex());
            String name = fi.name();
            fns.add(new HostFunction(fi.module(), name, type, (inst, args) -> imports.call(name, type, args)));
        }
        return ImportValues.builder().withFunctions(fns).build();
    }

    /** Chicory's compile cache as files in one directory (keys hashed to file names). */
    private record DirCache(Path dir) implements com.dylibso.chicory.compiler.Cache {
        @Override
        public byte[] get(String key) throws IOException {
            Path file = file(key);
            return Files.exists(file) ? Files.readAllBytes(file) : null;
        }

        @Override
        public void putIfAbsent(String key, byte[] data) throws IOException {
            Path file = file(key);
            if (Files.exists(file)) return;
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "part", ".tmp");
            Files.write(tmp, data);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }

        private Path file(String key) {
            try {
                byte[] h = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
                return dir.resolve(HexFormat.of().formatHex(h) + ".bin");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private record ChicoryMemory(Memory m) implements WasmMemory {
        @Override public int readInt(int addr) { return m.readInt(addr); }
        @Override public long readLong(int addr) { return m.readLong(addr); }
        @Override public float readFloat(int addr) { return m.readFloat(addr); }
        @Override public byte[] readBytes(int addr, int len) { return m.readBytes(addr, len); }
        @Override public void writeI32(int addr, int value) { m.writeI32(addr, value); }
        @Override public void writeF32(int addr, float value) { m.writeF32(addr, value); }
        @Override public void writeF64(int addr, double value) { m.writeF64(addr, value); }
        @Override public void write(int addr, byte[] data, int offset, int len) { m.write(addr, data, offset, len); }
        @Override public String readString(int addr, int len) { return m.readString(addr, len); }
    }
}

package dmmt.spike;

import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Spike: replays a call trace recorded in Node (record/record.ts) against the same Rapier .wasm inside the JVM (Chicory)
 * and checks that every export result, every value wasm hands to JS and the whole wasm memory are bit-identical.
 *
 * Usage: RapierReplay <rapier_wasm3d_bg.wasm> <trace.json.gz> [interp|compiled] [runs]
 */
public final class RapierReplay {

    private final JsonArray trace;
    private final WasmModule module;
    private final boolean compiled;
    private Instance instance;
    private final Deque<Iterator<JsonElement>> cursors = new ArrayDeque<>();
    private int mismatches;
    private int checkedValues;
    private int hashesOk;
    private int hashesBad;
    private long stepNanos;
    private int steps;

    private RapierReplay(WasmModule module, JsonArray trace, boolean compiled) {
        this.module = module;
        this.trace = trace;
        this.compiled = compiled;
    }

    public static void main(String[] args) throws Exception {
        Path wasm = Path.of(args[0]);
        Path tracePath = Path.of(args[1]);
        boolean compiled = args.length > 2 && args[2].equals("compiled");
        int runs = args.length > 3 ? Integer.parseInt(args[3]) : 1;

        long t0 = System.nanoTime();
        WasmModule module = Parser.parse(wasm);
        System.out.printf("parsed %s in %d ms%n", wasm.getFileName(), (System.nanoTime() - t0) / 1_000_000);
        JsonArray trace;
        try (var in = new InputStreamReader(new GZIPInputStream(Files.newInputStream(tracePath)), StandardCharsets.UTF_8)) {
            trace = JsonParser.parseReader(in).getAsJsonArray();
        }
        for (int run = 1; run <= runs; run++) {
            RapierReplay replay = new RapierReplay(module, trace, compiled);
            replay.run(run);
        }
    }

    private void run(int run) throws Exception {
        long t0 = System.nanoTime();
        var builder = Instance.builder(module).withImportValues(imports());
        if (compiled) builder.withMachineFactory(MachineFactoryCompiler.compile(module));
        cursors.push(trace.iterator());
        instance = builder.build();
        long tInst = System.nanoTime();
        Iterator<JsonElement> top = cursors.peek();
        while (top.hasNext()) runEvent(top.next().getAsJsonArray());
        long tEnd = System.nanoTime();
        System.out.printf("run %d (%s): instantiate %d ms, replay %d ms, %d physics steps avg %.3f ms, "
                + "%d values checked, %d mismatches, memory hashes %d ok / %d differ%n",
            run, compiled ? "compiled" : "interpreter", (tInst - t0) / 1_000_000, (tEnd - tInst) / 1_000_000,
            steps, steps == 0 ? 0 : stepNanos / 1e6 / steps, checkedValues, mismatches, hashesOk, hashesBad);
    }

    private void runEvent(JsonArray ev) throws Exception {
        switch (ev.get(0).getAsString()) {
            case "w" -> instance.memory().write(ev.get(1).getAsInt(), Base64.getDecoder().decode(ev.get(2).getAsString()));
            case "c" -> callExport(ev);
            case "h" -> checkHash(ev);
            case "r" -> { }
            case "i" -> fail("import " + ev.get(1).getAsString() + " outside any export call");
            default -> fail("unknown event " + ev);
        }
    }

    private void callExport(JsonArray ev) throws Exception {
        String name = ev.get(1).getAsString();
        FunctionType type = instance.exportType(name);
        JsonArray jsArgs = ev.get(2).getAsJsonArray();
        long[] args = new long[type.params().size()];
        for (int i = 0; i < args.length; i++) {
            args[i] = i < jsArgs.size() ? toWasm(type.params().get(i), jsArgs.get(i)) : toWasm(type.params().get(i), null);
        }
        cursors.push(ev.get(4).getAsJsonArray().iterator());
        boolean step = name.startsWith("rawphysicspipeline_step");
        long t0 = step ? System.nanoTime() : 0;
        long[] ret = instance.export(name).apply(args);
        if (step) { stepNanos += System.nanoTime() - t0; steps++; }
        Iterator<JsonElement> rest = cursors.pop();
        if (rest.hasNext()) fail(name + ": wasm called fewer imports than recorded, next " + rest.next());
        if (!type.returns().isEmpty()) compare(name + " result", type.returns().get(0), ret[0], ev.get(3));
    }

    private ImportValues imports() {
        List<ImportFunction> fns = new ArrayList<>();
        var section = module.importSection();
        for (int i = 0; i < section.importCount(); i++) {
            if (!(section.getImport(i) instanceof FunctionImport fi)) continue;
            FunctionType type = module.typeSection().getType(fi.typeIndex());
            String name = fi.name();
            fns.add(new HostFunction(fi.module(), name, type, (inst, args) -> onImport(name, type, args)));
        }
        return ImportValues.builder().withFunctions(fns).build();
    }

    private long[] onImport(String name, FunctionType type, long[] args) {
        Iterator<JsonElement> cur = cursors.peek();
        if (cur == null || !cur.hasNext()) fail("wasm called import " + name + " but the trace has no more imports here");
        JsonArray ev = cur.next().getAsJsonArray();
        if (!ev.get(0).getAsString().equals("i") || !ev.get(1).getAsString().equals(name)) {
            fail("wasm called import " + name + ", trace expected " + ev.get(0) + " " + ev.get(1));
        }
        JsonArray jsArgs = ev.get(2).getAsJsonArray();
        for (int i = 0; i < type.params().size() && i < jsArgs.size(); i++) {
            compare(name + " arg " + i, type.params().get(i), args[i], jsArgs.get(i));
        }
        cursors.push(ev.get(4).getAsJsonArray().iterator());
        try {
            Iterator<JsonElement> children = cursors.peek();
            while (children.hasNext()) runEvent(children.next().getAsJsonArray());
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            cursors.pop();
        }
        if (type.returns().isEmpty()) return null;
        return new long[] {toWasm(type.returns().get(0), ev.get(3))};
    }

    private void checkHash(JsonArray ev) throws Exception {
        int length = ev.get(3).getAsInt();
        int size = instance.memory().pages() * 65536;
        String hash = size == length
            ? HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(instance.memory().readBytes(0, size)))
            : "size " + size;
        if (hash.equals(ev.get(2).getAsString())) hashesOk++;
        else {
            hashesBad++;
            if (hashesBad <= 3) System.out.printf("  memory differs at tick %s (%d bytes vs %d)%n", ev.get(1), size, length);
        }
    }

    /** JS value (as recorded) to a wasm value, as the JS-to-wasm boundary converts it. */
    private static long toWasm(ValType type, JsonElement v) {
        String s = v == null || v.isJsonNull() ? null : v.getAsString();
        double d;
        if (s == null || s.equals("o")) d = Double.NaN; // undefined -> NaN for numbers
        else if (s.equals("b1")) d = 1;
        else if (s.equals("b0")) d = 0;
        else if (s.startsWith("n")) return new BigInteger(s.substring(1)).longValue();
        else d = Double.longBitsToDouble(Long.parseUnsignedLong(s, 16));
        if (type.equals(ValType.I32)) return toInt32(d);
        if (type.equals(ValType.F32)) return Float.floatToRawIntBits((float) d) & 0xffffffffL;
        if (type.equals(ValType.F64)) return Double.doubleToRawLongBits(d);
        if (type.equals(ValType.I64)) return (long) d;
        throw new IllegalStateException("unsupported type " + type);
    }

    private static int toInt32(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return 0;
        return (int) (long) d; // ToInt32 for the integers the glue passes
    }

    /** Compares a wasm value with the JS value it became in the recording (bit for bit). */
    private void compare(String what, ValType type, long wasm, JsonElement js) {
        checkedValues++;
        String s = js == null || js.isJsonNull() ? null : js.getAsString();
        if (s == null || s.equals("o")) return; // undefined / JS object: nothing to compare
        boolean same;
        if (s.startsWith("n")) same = new BigInteger(s.substring(1)).longValue() == wasm;
        else {
            double d = Double.longBitsToDouble(Long.parseUnsignedLong(s, 16));
            if (type.equals(ValType.I32)) same = (int) wasm == toInt32(d);
            else if (type.equals(ValType.F32)) {
                float f = Float.intBitsToFloat((int) wasm);
                same = Float.isNaN(f) ? Double.isNaN(d) : Double.doubleToRawLongBits(f) == Double.doubleToRawLongBits(d);
            } else if (type.equals(ValType.F64)) {
                double w = Double.longBitsToDouble(wasm);
                same = Double.isNaN(w) ? Double.isNaN(d) : Double.doubleToRawLongBits(w) == Double.doubleToRawLongBits(d);
            } else if (type.equals(ValType.I64)) same = wasm == (long) d;
            else same = true;
        }
        if (!same) {
            mismatches++;
            if (mismatches <= 10) System.out.printf("  MISMATCH %s: jvm %d, js %s%n", what, wasm, s);
        }
    }

    private static void fail(String msg) {
        throw new IllegalStateException(msg);
    }
}

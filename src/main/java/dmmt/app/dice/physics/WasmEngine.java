package dmmt.app.dice.physics;

import com.dylibso.chicory.wasm.types.FunctionType;

/**
 * One instance of the Rapier WebAssembly module, run by some engine ({@link ChicoryEngine} in pure Java,
 * {@link WasmtimeEngine} as native code). Values cross as raw wasm values in a {@code long}: an i32 as its signed value,
 * an i64 as is, an f32 as its float bits, an f64 as its double bits.
 *
 * <p>Not thread-safe: one instance is used from one thread.
 */
interface WasmEngine extends AutoCloseable {
    /** Answers the module's imports (called back during {@link #call}). */
    @FunctionalInterface
    interface Imports {
        /** The import {@code name} of type {@code type} with raw arguments; returns the raw results (null for none). */
        long[] call(String name, FunctionType type, long[] args);
    }

    /** Calls the export {@code name} with raw arguments; returns its raw results. */
    long[] call(String name, long[] args);

    /** The module's linear memory. */
    WasmMemory memory();

    /** A short name for logs ({@code chicory}, {@code wasmtime}). */
    String name();

    @Override
    void close();

    /** Little-endian access to the module's linear memory (what the JS glue does through typed arrays and DataView). */
    interface WasmMemory {
        int readInt(int addr);

        long readLong(int addr);

        float readFloat(int addr);

        byte[] readBytes(int addr, int len);

        void writeI32(int addr, int value);

        void writeF32(int addr, float value);

        void writeF64(int addr, double value);

        void write(int addr, byte[] data, int offset, int len);

        default String readString(int addr, int len) {
            return new String(readBytes(addr, len), java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}

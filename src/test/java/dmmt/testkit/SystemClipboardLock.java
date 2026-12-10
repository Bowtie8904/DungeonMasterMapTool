package dmmt.testkit;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Gives a test sole use of the operating system clipboard. Maven runs test classes in several JVMs at once and they all
 * share one clipboard, so a test that writes it and reads it back could see another JVM's content. A file lock in the
 * temp directory serializes these tests across JVMs; add {@code @ExtendWith(SystemClipboardLock.class)} to every test
 * class that touches the system clipboard.
 */
public final class SystemClipboardLock implements BeforeEachCallback, AfterEachCallback {
    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(SystemClipboardLock.class);
    private static final Path LOCK_FILE = Path.of(System.getProperty("java.io.tmpdir"), "dmmt-test-system-clipboard.lock");

    @Override
    public void beforeEach(ExtensionContext context) throws IOException {
        FileChannel channel = FileChannel.open(LOCK_FILE, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            context.getStore(NAMESPACE).put("lock", new Held(channel, channel.lock()));
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    @Override
    public void afterEach(ExtensionContext context) throws IOException {
        Held held = context.getStore(NAMESPACE).remove("lock", Held.class);
        if (held != null) held.close();
    }

    private record Held(FileChannel channel, FileLock lock) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                lock.release();
            } finally {
                channel.close();
            }
        }
    }
}

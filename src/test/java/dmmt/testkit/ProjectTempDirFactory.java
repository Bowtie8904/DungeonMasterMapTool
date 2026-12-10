package dmmt.testkit;

import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Creates every {@code @TempDir} below {@code target/test-temp/jvm-<pid>} (configured in junit-platform.properties).
 * On Windows a virus scanner or the search indexer may briefly open a file a test just wrote, and JUnit's own cleanup
 * fails the test when it cannot delete that file. JUnit's cleanup is therefore off: this JVM's folder is deleted when it
 * exits, retrying held files, and whatever is still held stays in {@code target} until the next {@code mvn clean}.
 */
public final class ProjectTempDirFactory implements TempDirFactory {
    private static final long[] RETRY_DELAYS_MILLIS = {100, 300, 1000};
    private static Path jvmRoot;

    @Override
    public Path createTempDirectory(AnnotatedElementContext elementContext, ExtensionContext extensionContext)
            throws IOException {
        return Files.createTempDirectory(jvmRoot(), "junit-");
    }

    private static synchronized Path jvmRoot() throws IOException {
        if (jvmRoot == null) {
            Path target = Path.of("target");
            Path base = Files.isDirectory(target) ? target.resolve("test-temp") : Path.of(System.getProperty("java.io.tmpdir"), "dmmt-test-temp");
            jvmRoot = Files.createDirectories(base.resolve("jvm-" + ProcessHandle.current().pid()).toAbsolutePath());
            Path root = jvmRoot;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteWithRetries(root), "test-temp-cleanup"));
        }
        return jvmRoot;
    }

    private static void deleteWithRetries(Path root) {
        for (int attempt = 0; ; attempt++) {
            if (deleteTree(root) || attempt >= RETRY_DELAYS_MILLIS.length) return;
            try {
                Thread.sleep(RETRY_DELAYS_MILLIS[attempt]);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Deletes what it can below and including {@code root}; true when nothing is left. */
    private static boolean deleteTree(Path root) {
        if (!Files.exists(root)) return true;
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(root)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        } catch (IOException | RuntimeException e) {
            return false;
        }
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                // Still held; retried on the next pass.
            }
        }
        return !Files.exists(root);
    }
}

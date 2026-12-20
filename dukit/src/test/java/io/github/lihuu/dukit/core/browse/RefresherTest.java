package io.github.lihuu.dukit.core.browse;

import io.github.lihuu.dukit.core.delete.DeleteException;
import io.github.lihuu.dukit.core.model.DirEntry;
import io.github.lihuu.dukit.core.model.FileEntry;
import io.github.lihuu.dukit.core.model.ScanResult;
import io.github.lihuu.dukit.core.scan.DirectoryScanner;
import io.github.lihuu.dukit.core.scan.Exclusions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class RefresherTest {
    @TempDir Path temporary;

    private Path root;
    private ScanResult scan;

    @BeforeEach
    void buildTree() throws IOException {
        root = temporary.resolve("tree");
        Files.createDirectories(root.resolve("alpha"));
        Files.createDirectories(root.resolve("beta/inner"));
        Files.writeString(root.resolve("alpha/junk.bin"), "x".repeat(300), StandardCharsets.US_ASCII);
        Files.writeString(root.resolve("alpha/keep.bin"), "x".repeat(100), StandardCharsets.US_ASCII);
        Files.writeString(root.resolve("beta/note.txt"), "x".repeat(50), StandardCharsets.US_ASCII);
        scan = new DirectoryScanner(List.of()).scan(root, (files, bytes, dir) -> { });
    }

    @Test
    void aFileDeletedBehindTheBrowsersBackLeavesEveryTotal() throws IOException, DeleteException {
        Path alpha = root.resolve("alpha");
        DirEntry betaBefore = child(scan.root(), "beta");
        Files.delete(alpha.resolve("junk.bin"));

        ScanResult refreshed = Refresher.refresh(scan, alpha, Exclusions.none(), (files, bytes, dir) -> { });

        DirEntry alphaAfter = child(refreshed.root(), "alpha");
        assertEquals(100, alphaAfter.size(), "alpha adds up to its one remaining file");
        assertEquals(1, alphaAfter.fileCount());
        assertEquals(150, refreshed.root().size(), "the root lost exactly the deleted bytes");
        assertEquals(2, refreshed.root().fileCount());
        assertSame(betaBefore, child(refreshed.root(), "beta"), "nothing outside the refreshed subtree is rebuilt");
    }

    @Test
    void refreshingTheRootIsAFullRescan() throws IOException, DeleteException {
        Files.createDirectories(root.resolve("gamma"));
        Files.writeString(root.resolve("gamma/new.bin"), "x".repeat(1000), StandardCharsets.US_ASCII);

        ScanResult refreshed = Refresher.refresh(scan, root, Exclusions.none(), (files, bytes, dir) -> { });

        Set<String> names = new HashSet<>();
        for (DirEntry child : refreshed.root().children()) {
            names.add(child.name());
        }
        assertEquals(Set.of("alpha", "beta", "gamma"), names, "a directory created since the scan shows up");
        assertEquals(1450, refreshed.root().size());
    }

    @Test
    void theRescanSkipsWhatTheScanSkipped() throws IOException, DeleteException {
        Exclusions exclusions = Exclusions.compile(List.of("skipped"));
        ScanResult excluding = new DirectoryScanner(exclusions).scan(root, (files, bytes, dir) -> { });
        Path skipped = Files.createDirectories(root.resolve("alpha/skipped"));
        Files.writeString(skipped.resolve("huge.bin"), "x".repeat(5000), StandardCharsets.US_ASCII);

        ScanResult refreshed = Refresher.refresh(excluding, root.resolve("alpha"), exclusions, (files, bytes, dir) -> { });

        assertEquals(400, child(refreshed.root(), "alpha").size(), "the excluded directory is left out again");
    }

    @Test
    void theRescannedDirectoriesKeepTheirFilePreview() throws IOException, DeleteException {
        Path alpha = root.resolve("alpha");
        Files.delete(alpha.resolve("junk.bin"));

        ScanResult refreshed = Refresher.refresh(scan, alpha, Exclusions.none(), (files, bytes, dir) -> { });

        List<String> preview = new ArrayList<>();
        for (FileEntry file : child(refreshed.root(), "alpha").topFiles()) {
            preview.add(file.name());
        }
        assertEquals(List.of("keep.bin"), preview, "the browser's fallback listing survives a refresh");
    }

    @Test
    void theRescanReportsItsProgress() throws IOException, DeleteException {
        List<Long> filesSeen = new ArrayList<>();
        Path alpha = root.resolve("alpha");
        Files.delete(alpha.resolve("junk.bin"));

        ScanResult refreshed = Refresher.refresh(scan, alpha, Exclusions.none(),
                (files, bytes, dir) -> filesSeen.add(files));

        assertFalse(filesSeen.isEmpty(), "the listener hears about the rescan");
        assertEquals(1, filesSeen.get(filesSeen.size() - 1), "the last update carries the final file count");
        assertEquals(1, child(refreshed.root(), "alpha").fileCount());
    }

    @Test
    void aDirectoryThatIsGoneCannotBeRefreshed() throws IOException {
        Path alpha = root.resolve("alpha");
        deleteRecursively(alpha);

        IOException failure = assertThrows(IOException.class,
                () -> Refresher.refresh(scan, alpha, Exclusions.none(), (files, bytes, dir) -> { }));

        assertTrue(failure.getMessage().contains(alpha.toString()), failure.getMessage());
    }

    private static void deleteRecursively(Path directory) throws IOException {
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    private static DirEntry child(DirEntry entry, String name) {
        return entry.children().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }
}

package io.github.lihuu.dukit.core.browse;

import io.github.lihuu.clicommon.style.OutputStyle;
import io.github.lihuu.dukit.core.model.ScanResult;
import io.github.lihuu.dukit.core.scan.DirectoryScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BrowserTest {
    @TempDir Path temporary;

    private Path root;
    private StringWriter output;

    @BeforeEach
    void buildTree() throws IOException {
        root = temporary.resolve("tree");
        Files.createDirectories(root.resolve("alpha"));
        Files.createDirectories(root.resolve("beta"));
        Files.writeString(root.resolve("alpha/content.bin"), "x".repeat(300), StandardCharsets.US_ASCII);
        Files.writeString(root.resolve("alpha/second.txt"), "x".repeat(10), StandardCharsets.US_ASCII);
        Files.writeString(root.resolve("beta/note.txt"), "x".repeat(100), StandardCharsets.US_ASCII);
        Files.writeString(root.resolve("top.txt"), "x".repeat(50), StandardCharsets.US_ASCII);
    }

    @Test
    void listsDirectoriesLargestFirst() throws IOException {
        int code = browser("q\n").run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.contains(root.toString()), out);
        assertTrue(out.contains("alpha"), out);
        assertTrue(out.contains("beta"), out);
        assertTrue(out.indexOf("alpha") < out.indexOf("beta"), "largest first: " + out);
        assertFalse(out.contains("top.txt"), "files are not listed as entries");
    }

    @Test
    void bareNumberDescendsWithoutTheCdPrefix() throws IOException {
        int code = browser("1\nq\n").run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.contains(root.resolve("alpha").toString()), "descended into alpha: " + out);
        assertTrue(out.contains("310 B"), "own files are summarised (300 + 10): " + out);
    }

    @Test
    void doubleDotReturnsToTheParent() throws IOException {
        int code = browser("1\n..\nq\n").run();

        assertEquals(0, code);
        String out = output.toString();
        int back = out.lastIndexOf(root.toString());
        assertTrue(back > out.indexOf("alpha/second"), "returned to the root listing: " + out);
    }

    @Test
    void cdAndUpStillWork() throws IOException {
        int code = browser("cd 2\nup\nq\n").run();

        assertEquals(0, code);
        assertTrue(output.toString().contains(root.resolve("beta").toString()));
    }

    @Test
    void sCyclesBetweenSortKeys() throws IOException {
        int code = browser("s\nq\n").run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.contains("sort: name"), "s switches to name sort: " + out);
    }

    @Test
    void topReturnsToRootFromAnyDepth() throws IOException {
        int code = browser("1\ntop\nq\n").run();

        assertEquals(0, code);
        assertTrue(output.toString().contains("alpha"), output.toString());
    }

    @Test
    void unknownCommandAndBadIndexStayInPlace() throws IOException {
        int code = browser("fly to the moon\n99\nq\n").run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.contains("unknown command"), out);
        assertTrue(out.contains("no entry 99"), out);
    }

    @Test
    void endOfInputEndsWithoutError() throws IOException {
        assertEquals(0, browser("").run());
        assertEquals(0, browser("1\n").run(), "EOF right after a command also ends cleanly");
    }

    @Test
    void helpListsTheGestures() throws IOException {
        int code = browser("?\nq\n").run();

        assertEquals(0, code);
        assertTrue(output.toString().contains("descend into entry"), output.toString());
        assertTrue(output.toString().contains("rescan"), "refresh is in the help: " + output);
    }


    @Test
    void aDirectoryWithoutSubdirectoriesListsItsFiles() throws IOException {
        int code = browser("1\nq\n").run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.contains("content.bin"), "files are listed without asking: " + out);
        assertTrue(out.contains("second.txt"), out);
        assertTrue(out.contains("files(auto)"), "the toggle reads auto, not off: " + out);
    }

    @Test
    void tRevealsEveryFileNotJustAScannedPreview() throws IOException {
        Path many = Files.createDirectories(root.resolve("many/inner"));
        for (int i = 1; i <= 12; i++) {
            Files.writeString(many.getParent().resolve("note-" + i + ".txt"), "x".repeat(i * 10), StandardCharsets.US_ASCII);
        }
        String hidden;
        try {
            browser("1\nq\n").run();
            hidden = output.toString();
        } finally {
            output = new StringWriter();
        }
        assertFalse(hidden.contains("note-12.txt"), "files stay out of a listing that has subdirectories");

        int code = browser("1\nt\nq\n").run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.contains("files(on)"), out);
        assertTrue(out.contains("note-12.txt"), "files come from the directory, not the scan preview: " + out);
        assertTrue(out.contains("note-1.txt"), out);
    }

    @Test
    void refreshRescansTheCurrentDirectoryWithoutLeavingIt() throws IOException {
        Browser browser = browser(new Script()
                .command("1")
                .change(() -> Files.delete(root.resolve("alpha/content.bin")))
                .command("r")
                .command("..")
                .command("q"));

        int code = browser.run();

        assertEquals(0, code);
        String out = output.toString();
        int refreshed = out.indexOf("refreshed: ");
        assertTrue(refreshed >= 0, "the refresh says what it did: " + out);
        String afterRefresh = out.substring(refreshed);
        assertTrue(afterRefresh.contains(root.resolve("alpha").toString()), "still inside alpha: " + afterRefresh);
        assertTrue(afterRefresh.contains("10 B in 1 files directly"), "alpha's own files were recounted: " + afterRefresh);
        // The notice itself may carry the old size: Windows reports no block count, so there
        // it reads "310 B -> 10 B". It is the listing that must have moved on.
        assertFalse(afterRefresh.contains("310 B in 2 files"), "the old own-files total is gone: " + afterRefresh);
    }

    @Test
    void refreshAtTheRootPicksUpWhatChangedAnywhere() throws IOException {
        Browser browser = browser(new Script()
                .change(() -> Files.writeString(Files.createDirectories(root.resolve("late")).resolve("big.bin"),
                        "x".repeat(5000), StandardCharsets.US_ASCII))
                .command("refresh")
                .command("q"));

        int code = browser.run();

        assertEquals(0, code);
        String out = output.toString();
        assertTrue(out.substring(out.indexOf("refreshed: ")).contains("late/"), "a new directory is listed: " + out);
    }

    private Browser browser(String input) throws IOException {
        return browser(new StringReader(input));
    }

    private Browser browser(Reader input) throws IOException {
        output = new StringWriter();
        ScanResult result = new DirectoryScanner(List.of()).scan(root, (files, bytes, dir) -> { });
        return new Browser(result, input, new PrintWriter(output, true), OutputStyle.plain(), null);
    }

    private interface DiskChange {
        void apply() throws IOException;
    }

    /**
     * A browser's input, one step at a time: a command line, or a change to the disk that
     * must land between two commands — what happens in real use, when a file goes away while
     * the browser is open.
     */
    private static final class Script extends Reader {
        private final Deque<Object> steps = new ArrayDeque<>();
        private String rest = "";

        Script command(String line) {
            steps.addLast(line);
            return this;
        }

        Script change(DiskChange change) {
            steps.addLast(change);
            return this;
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            while (rest.isEmpty()) {
                Object next = steps.pollFirst();
                if (next == null) {
                    return -1;
                }
                if (next instanceof String line) {
                    rest = line + "\n";
                } else {
                    ((DiskChange) next).apply();
                }
            }
            int count = Math.min(length, rest.length());
            rest.getChars(0, count, buffer, offset);
            rest = rest.substring(count);
            return count;
        }

        @Override
        public void close() {
        }
    }
}

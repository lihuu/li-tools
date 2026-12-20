package io.github.lihuu.dukit.core.tui;

import io.github.lihuu.dukit.core.browse.Refresher;
import io.github.lihuu.dukit.core.delete.DeleteException;
import io.github.lihuu.dukit.core.delete.DeletePlan;
import io.github.lihuu.dukit.core.delete.DeleteResult;
import io.github.lihuu.dukit.core.delete.DeleteService;
import io.github.lihuu.dukit.core.delete.TreeUpdater;
import io.github.lihuu.dukit.core.model.DirEntry;
import io.github.lihuu.dukit.core.model.TreeEntry;
import io.github.lihuu.dukit.core.model.ScanResult;
import io.github.lihuu.dukit.core.report.HumanBytes;
import io.github.lihuu.dukit.core.scan.Exclusions;
import io.github.lihuu.dukit.core.scan.ProgressListener;
import io.github.lihuu.dukit.core.trash.TrashException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jline.terminal.Attributes;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.NonBlockingReader;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * The full-screen browser: alternate screen, raw mode, one-key navigation.
 *
 * <p>Rendering is a full repaint per key press rather than a diff. A dukit frame is a few
 * dozen rows of plain text, so repainting costs nothing measurable, and it removes the class
 * of bugs where a stale cell survives because a diff forgot about it. The cursor is parked
 * with {@code ESC[H}, each row is erased with {@code ESC[K}, and the tail below the frame is
 * cleared with {@code ESC[J} so a shrunken terminal cannot leave remnants.
 *
 * <p>JLine supplies the platform work: raw mode, key reading with timeouts, terminal size,
 * and — through {@code jline-terminal-ffm} — the Windows console driver via the Foreign
 * Function &amp; Memory API, which is what lets the same code run in a native image on all
 * three platforms.
 */
public final class FullScreenBrowser {
    private static final String ENTER_ALTERNATE_SCREEN = "\033[?1049h";
    private static final String LEAVE_ALTERNATE_SCREEN = "\033[?1049l";
    private static final String HIDE_CURSOR = "\033[?25l";
    private static final String SHOW_CURSOR = "\033[?25h";
    private static final int DEFAULT_WIDTH = 80;
    private static final int DEFAULT_HEIGHT = 24;

    private FullScreenBrowser() {}

    /**
     * Runs the browser until the user quits.
     *
     * @return true when the full-screen session ran; false when no usable terminal could be
     *         opened and the caller should fall back to the line-based browser
     */
    public static boolean run(@NotNull ScanResult result, boolean color, @NotNull DeleteService deleteService,
            @NotNull Exclusions exclusions) throws IOException {
        Terminal terminal = openTerminal();
        if (terminal == null) {
            return false;
        }
        Attributes originalAttributes = null;
        PrintWriter writer = terminal.writer();
        Thread restoreHook = new Thread(() -> {
            writer.print(SHOW_CURSOR + LEAVE_ALTERNATE_SCREEN);
            writer.flush();
        });
        try {
            originalAttributes = terminal.enterRawMode();
            Runtime.getRuntime().addShutdownHook(restoreHook);
            writer.print(ENTER_ALTERNATE_SCREEN + HIDE_CURSOR);
            writer.flush();

            TuiState state = new TuiState(result, exclusions);
            ScreenRenderer renderer = new ScreenRenderer(color);
            KeyParser parser = new KeyParser(inputOf(terminal));

            ScanResult current = result;
            boolean treeTrusted = true;
            while (true) {
                int width = terminal.getWidth() > 0 ? terminal.getWidth() : DEFAULT_WIDTH;
                int height = terminal.getHeight() > 0 ? terminal.getHeight() : DEFAULT_HEIGHT;
                int listRows = Math.max(1, height - 4);
                draw(writer, renderer.render(state, width, height));

                Key key = parser.next();
                if (key == Key.DELETE) {
                    treeTrusted = planDelete(state, current, deleteService, treeTrusted);
                    continue;
                }
                if (key == Key.CONFIRM && state.pendingDelete() != null) {
                    current = executeDelete(state, current, deleteService, listRows);
                    continue;
                }
                if (key == Key.CANCEL && state.pendingDelete() != null) {
                    state.cancelDelete();
                    continue;
                }
                if (key == Key.REFRESH && state.pendingDelete() == null) {
                    current = refresh(state, current, exclusions, writer, renderer, width, listRows);
                    continue;
                }
                if (!state.handle(key, listRows)) {
                    break;
                }
            }
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(restoreHook);
            } catch (IllegalStateException alreadyShuttingDown) {
                // The hook is about to run anyway.
            }
            writer.print(SHOW_CURSOR + LEAVE_ALTERNATE_SCREEN);
            writer.flush();
            if (originalAttributes != null) {
                terminal.setAttributes(originalAttributes);
            }
            terminal.close();
        }
        return true;
    }

    /**
     * Builds the confirmation plan. Nothing is touched here: the plan only describes what
     * would move.
     */
    private static boolean planDelete(@NotNull TuiState state, @NotNull ScanResult scan,
            @NotNull DeleteService deleteService, boolean treeTrusted) {
        if (!treeTrusted) {
            state.setNotice("tree is stale after an uncertain delete; rescan to continue");
            return false;
        }
        TreeEntry selected = state.selectedEntry();
        if (selected == null) {
            state.setNotice("nothing selected");
            return true;
        }
        if (!(selected instanceof DirEntry directory)) {
            state.setNotice("only directories can be deleted; files are display-only");
            return true;
        }
        try {
            DeletePlan plan = deleteService.plan(scan, state.currentPath(), directory);
            state.requestDelete(plan);
            return true;
        } catch (DeleteException | TrashException refusal) {
            state.setNotice(refusal.getMessage());
            return true;
        }
    }

    /**
     * Moves the confirmed target and folds the result back into the tree.
     */
    private static @NotNull ScanResult executeDelete(@NotNull TuiState state, @NotNull ScanResult scan,
            @NotNull DeleteService deleteService, int listRows) {
        DeletePlan plan = state.pendingDelete();
        if (plan == null) {
            return scan;
        }
        DeleteResult result = deleteService.execute(scan, plan);
        state.cancelDelete();
        if (result.status() == DeleteResult.Status.TRASHED) {
            try {
                ScanResult updated = TreeUpdater.remove(scan, plan.path());
                state.replaceResult(updated, listRows);
                state.setNotice("moved to Trash: " + plan.name());
                return updated;
            } catch (DeleteException inconsistent) {
                state.setNotice("moved, but the view is stale: " + inconsistent.getMessage());
                return scan;
            }
        }
        state.setNotice(result.error());
        return scan;
    }

    /**
     * Rescans the directory on screen and swaps the fresh subtree in, leaving the user where
     * they were. The loop is blocked for the whole rescan, so nothing repaints: the status
     * row says what is happening and the scanner keeps it current. A failed rescan leaves
     * the tree exactly as it was.
     */
    private static @NotNull ScanResult refresh(@NotNull TuiState state, @NotNull ScanResult scan,
            @NotNull Exclusions exclusions, @NotNull PrintWriter writer, @NotNull ScreenRenderer renderer,
            int width, int listRows) {
        Path directory = Path.of(state.currentPath());
        DirEntry before = state.current();
        StatusRow status = new StatusRow(writer, renderer, width);
        status.show("refreshing " + directory + " …");
        try {
            ScanResult refreshed = Refresher.refresh(scan, directory, exclusions, status);
            state.replaceResult(refreshed, listRows);
            state.setNotice("refreshed: " + Refresher.outcome(before, state.current()));
            return refreshed;
        } catch (IOException | DeleteException failure) {
            state.setNotice("refresh failed: " + failure.getMessage());
            return scan;
        }
    }

    /**
     * Rewrites the status row in place — the one place that does not go through a full
     * repaint. While a refresh scans, the loop is blocked and only the scanner's worker
     * threads report, through here. The row is addressed absolutely, because cursor
     * save/restore is not universal, and the text is cut to the width so it cannot wrap.
     */
    private static final class StatusRow implements ProgressListener {
        private final PrintWriter writer;
        private final ScreenRenderer renderer;
        private final int width;

        StatusRow(@NotNull PrintWriter writer, @NotNull ScreenRenderer renderer, int width) {
            this.writer = writer;
            this.renderer = renderer;
            this.width = width;
        }

        void show(@NotNull String text) {
            write(renderer.status(text, width));
        }

        @Override
        public void onUpdate(long fileCount, long bytesSeen, @NotNull Path currentDirectory) {
            show(String.format(Locale.US, "%,d files · %s · %s",
                    fileCount, HumanBytes.format(bytesSeen), currentDirectory));
        }

        private synchronized void write(@NotNull String line) {
            writer.print("\033[" + ScreenRenderer.STATUS_ROW + ";1H" + line + "\033[K");
            writer.flush();
        }
    }

    private static @Nullable Terminal openTerminal() {
        try {
            return TerminalBuilder.builder()
                    .name("dukit")
                    .system(true)
                    .provider("ffm")
                    .dumb(false)
                    .jansi(false)
                    .jna(false)
                    .build();
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static @NotNull IntReader inputOf(@NotNull Terminal terminal) {
        NonBlockingReader reader = terminal.reader();
        return timeoutMillis -> {
            try {
                int value = reader.read(timeoutMillis);
                return value == NonBlockingReader.READ_EXPIRED ? IntReader.EXPIRED : value;
            } catch (IOException failure) {
                return IntReader.END_OF_INPUT;
            }
        };
    }

    private static void draw(@NotNull PrintWriter writer, @NotNull List<String> lines) {
        writer.print("\033[H");
        for (int index = 0; index < lines.size(); index++) {
            if (index > 0) {
                writer.print("\r\n");
            }
            writer.print(lines.get(index));
            writer.print("\033[K");
        }
        writer.print("\033[J");
        writer.flush();
    }
}

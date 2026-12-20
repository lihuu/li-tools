package io.github.lihuu.dukit.core.model;

import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Outcome of one completed scan: the scanned root path, the aggregated tree below it, and
 * every read failure.
 *
 * @param path   absolute path that was scanned
 * @param root   aggregate for the root directory
 * @param errors entries that could not be read
 */
public record ScanResult(@NotNull Path path, @NotNull DirEntry root, @NotNull List<ScanError> errors) {
    public ScanResult {
        errors = List.copyOf(errors);
    }

    /**
     * The directories from the root down to {@code directory}, as far as the tree knows them:
     * the walk stops at the first name that is missing, so the last element is the deepest
     * surviving ancestor. Runs root first, which is the order a browser's trail is rebuilt in.
     *
     * @param directory a path below {@link #path}
     */
    public @NotNull List<DirEntry> chainTo(@NotNull Path directory) {
        List<DirEntry> chain = new ArrayList<>();
        chain.add(root);
        DirEntry node = root;
        for (Path segment : path.relativize(directory)) {
            DirEntry next = null;
            for (DirEntry child : node.children()) {
                if (child.name().equals(segment.toString())) {
                    next = child;
                    break;
                }
            }
            if (next == null) {
                break;
            }
            chain.add(next);
            node = next;
        }
        return List.copyOf(chain);
    }
}

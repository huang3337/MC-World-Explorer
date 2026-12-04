package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.io.CancellationSignal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/**
 * Shared safe file-stem validation, controlled relative path staging, and atomic commit/rollback helper.
 */
final class ExportStaging implements AutoCloseable {
    private static final Pattern SAFE_BASE_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final Pattern SAFE_STAGE_TAG = Pattern.compile("^[A-Za-z0-9._-]{1,160}$");

    private static final int MAX_TEMP_PREFIX_TAG_LENGTH = 32;

    private record StagedFile(Path tempFile, Path targetFile) {
    }

    private final Path directory;
    private final List<StagedFile> staged = new ArrayList<>();
    private final List<Path> scratchFiles = new ArrayList<>();
    private final Set<Path> createdDirectories = new LinkedHashSet<>();

    private ExportStaging(Path directory) {
        this.directory = directory;
    }

    Path directory() {
        return directory;
    }

    static String validateBaseName(String baseName) {
        if (baseName == null || baseName.isBlank()) {
            throw new IllegalArgumentException("baseName must not be blank");
        }
        if (!baseName.equals(baseName.trim())
                || ".".equals(baseName)
                || "..".equals(baseName)
                || baseName.contains("..")
                || !SAFE_BASE_NAME.matcher(baseName).matches()) {
            throw new IllegalArgumentException(
                    "Invalid baseName '" + baseName + "': only [A-Za-z0-9._-] without '..' is allowed");
        }
        return baseName;
    }

    static ExportStaging open(Path outputDirectory) throws IOException {
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Path normalized = outputDirectory.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)) {
            throw new IOException("Refusing symbolic link export destination: " + normalized);
        }
        if (Files.exists(normalized) && !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Export destination is not a directory: " + normalized);
        }
        Files.createDirectories(normalized);
        return new ExportStaging(normalized);
    }

    Path resolveTarget(String fileName) {
        Objects.requireNonNull(fileName, "fileName");
        Path resolved = directory.resolve(fileName).normalize();
        if (!directory.equals(resolved.getParent())) {
            throw new IllegalArgumentException("Resolved export path escapes outputDirectory: " + fileName);
        }
        return resolved;
    }

    /**
     * Resolves a controlled relative path (for example {@code "textures/minecraft/block/stone.png"})
     * strictly inside {@code outputDirectory}, rejecting traversal, invalid segments, and existing symlinks.
     */
    Path resolveRelativePath(String relativePath) {
        Objects.requireNonNull(relativePath, "relativePath");
        if (relativePath.isBlank()
                || !relativePath.equals(relativePath.trim())
                || relativePath.startsWith("/")
                || relativePath.endsWith("/")
                || relativePath.contains("\\")) {
            throw new IllegalArgumentException("Invalid relative export path: " + relativePath);
        }
        String[] segments = relativePath.split("/", -1);
        Path current = directory;
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if (segment.isEmpty()
                    || ".".equals(segment)
                    || "..".equals(segment)
                    || segment.contains("..")
                    || !SAFE_BASE_NAME.matcher(segment).matches()) {
                throw new IllegalArgumentException(
                        "Invalid segment '" + segment + "' in relative export path: " + relativePath);
            }
            current = current.resolve(segment).normalize();
            if (!current.startsWith(directory) || current.equals(directory)) {
                throw new IllegalArgumentException("Resolved export path escapes outputDirectory: " + relativePath);
            }
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current)) {
                    throw new IllegalArgumentException("Refusing symbolic link in export path: " + relativePath);
                }
                if (i < segments.length - 1 && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("Parent export path is not a directory: " + relativePath);
                }
            }
        }
        return current;
    }

    Path stage(Path targetFile, String tag) throws IOException {
        Objects.requireNonNull(targetFile, "targetFile");
        String prefixTag = validateAndTruncateTag(tag);
        Path normalizedTarget = targetFile.toAbsolutePath().normalize();
        if (!normalizedTarget.startsWith(directory) || normalizedTarget.equals(directory)) {
            throw new IllegalArgumentException("Target file must reside inside staging directory: " + targetFile);
        }
        if (Files.exists(normalizedTarget, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(normalizedTarget)) {
            throw new IOException("Refusing symbolic link export target: " + normalizedTarget);
        }

        Path parent = normalizedTarget.getParent();
        if (parent == null || !parent.startsWith(directory)) {
            throw new IllegalArgumentException("Target file parent escapes staging directory: " + targetFile);
        }
        ensureParentDirectories(parent);

        Path tempFile = Files.createTempFile(parent, "." + prefixTag + "_", ".tmp");
        staged.add(new StagedFile(tempFile, normalizedTarget));
        return tempFile;
    }

    void unstage(Path targetFile) {
        if (targetFile == null) {
            return;
        }
        Path normalizedTarget = targetFile.toAbsolutePath().normalize();
        for (int i = staged.size() - 1; i >= 0; i--) {
            StagedFile entry = staged.get(i);
            if (entry != null && normalizedTarget.equals(entry.targetFile())) {
                staged.remove(i);
                deleteQuietly(entry.tempFile());
            }
        }
    }

    /**
     * Creates a temporary scratch file inside the staging root that is automatically deleted on {@link #close()}
     * and never committed to the output directory.
     */
    Path createScratchFile(String tag) throws IOException {
        String prefixTag = validateAndTruncateTag(tag);
        Path scratch = Files.createTempFile(directory, "." + prefixTag + "_", ".tmp");
        scratchFiles.add(scratch);
        return scratch;
    }

    private static String validateAndTruncateTag(String tag) {
        Objects.requireNonNull(tag, "tag");
        if (!SAFE_STAGE_TAG.matcher(tag).matches() || tag.contains("..")) {
            throw new IllegalArgumentException("Invalid staging tag: " + tag);
        }
        return tag.length() > MAX_TEMP_PREFIX_TAG_LENGTH
                ? tag.substring(0, MAX_TEMP_PREFIX_TAG_LENGTH)
                : tag;
    }

    private void ensureParentDirectories(Path targetParent) throws IOException {
        if (!directory.equals(targetParent)) {
            Path relativeParent = directory.relativize(targetParent);
            Path current = directory;
            for (Path part : relativeParent) {
                current = current.resolve(part).normalize();
                if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("Refusing symbolic link or non-directory export parent: " + current);
                    }
                } else {
                    Files.createDirectory(current);
                    createdDirectories.add(current);
                }
            }
        }
        Path realRoot = directory.toRealPath();
        Path realParent = targetParent.toRealPath();
        if (!realParent.startsWith(realRoot)) {
            throw new IOException("Resolved export parent escapes outputDirectory: " + targetParent);
        }
    }

    void commitAll(CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(cancellation, "cancellation");
        checkCancelled(cancellation);
        for (int i = 0; i < staged.size(); i++) {
            StagedFile entry = staged.get(i);
            Files.move(entry.tempFile(), entry.targetFile(), StandardCopyOption.REPLACE_EXISTING);
            staged.set(i, null);
        }
        staged.clear();
        createdDirectories.clear();
    }

    @Override
    public void close() {
        for (StagedFile entry : staged) {
            if (entry != null) {
                deleteQuietly(entry.tempFile());
            }
        }
        staged.clear();

        for (Path scratch : scratchFiles) {
            deleteQuietly(scratch);
        }
        scratchFiles.clear();

        if (!createdDirectories.isEmpty()) {
            List<Path> deepestFirst = new ArrayList<>(createdDirectories);
            deepestFirst.sort(Comparator.comparingInt(Path::getNameCount).reversed());
            for (Path dir : deepestFirst) {
                if (!Files.isSymbolicLink(dir) && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    deleteQuietly(dir);
                }
            }
            createdDirectories.clear();
        }
    }

    private static void checkCancelled(CancellationSignal cancellation) {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Export cancelled");
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
}

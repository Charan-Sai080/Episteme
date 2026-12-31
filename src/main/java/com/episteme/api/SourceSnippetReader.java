package com.episteme.api;

import com.episteme.db.GraphReadDao.SourceLocation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Reads an exact excerpt only from an operator-authorized, unchanged indexed source file. */
final class SourceSnippetReader {
    static final int DEFAULT_LIMIT = 1_200;
    static final int MAX_LIMIT = 4_000;
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;

    private final Path sourceRoot;

    SourceSnippetReader(Path sourceRoot) {
        this.sourceRoot = sourceRoot;
    }

    Snippet read(long symbolId, SourceLocation location, int offset, int limit) throws Unavailable {
        try {
            Path root = absolutePath(location.root());
            Path file = absolutePath(location.file());
            Path recorded = absolutePath(location.canonicalPath());
            if (!root.toRealPath().equals(sourceRoot) || !file.startsWith(root) || !recorded.startsWith(sourceRoot)
                    || !isJavaSource(file) || !isJavaSource(recorded)) {
                throw new Unavailable(403, "source_outside_root", "The indexed source is outside the enabled source root");
            }

            Path resolved = file.toRealPath();
            if (!recorded.equals(resolved) || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
                throw stale();
            }
            byte[] bytes;
            try (var input = Files.newInputStream(resolved, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            }
            if (bytes.length > MAX_FILE_BYTES) {
                throw new Unavailable(413, "source_too_large", "Source files over 8 MiB cannot be verified by this endpoint");
            }
            if (!sha256(bytes).equals(location.sha256())) {
                throw stale();
            }

            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (location.startOffset() < 0 || location.endOffset() <= location.startOffset()
                    || location.endOffset() > text.length() || location.startLine() < 1
                    || location.endLine() < location.startLine()
                    || splitsSurrogatePair(text, location.startOffset())
                    || splitsSurrogatePair(text, location.endOffset())) {
                throw stale();
            }

            String declaration = text.substring(location.startOffset(), location.endOffset());
            int length = declaration.codePointCount(0, declaration.length());
            if (offset > length) {
                throw new Unavailable(400, "invalid_offset", "offset exceeds the declaration's length");
            }
            int count = Math.min(length - offset, limit);
            int start = declaration.offsetByCodePoints(0, offset);
            int end = declaration.offsetByCodePoints(start, count);
            int next = offset + count;
            String relativeFile = root.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
            return new Snippet(symbolId, relativeFile, location.startLine(), location.endLine(),
                    location.sha256(), offset, next < length ? next : null, declaration.substring(start, end));
        } catch (NoSuchFileException failure) {
            throw stale();
        } catch (InvalidPathException | CharacterCodingException failure) {
            throw new Unavailable(422, "unsupported_source", "The stored file path or UTF-8 source could not be decoded");
        } catch (IOException | SecurityException failure) {
            throw new Unavailable(503, "source_unavailable", "The indexed source could not be read");
        }
    }

    private Path absolutePath(String value) throws Unavailable {
        Path path = value == null ? null : Path.of(value);
        if (path == null || !path.isAbsolute() || !path.equals(path.normalize())) {
            throw new Unavailable(403, "source_outside_root", "The indexed path is not within the enabled source root");
        }
        return path;
    }

    private boolean isJavaSource(Path path) {
        return path.getFileName() != null && path.getFileName().toString().endsWith(".java");
    }

    private boolean splitsSurrogatePair(String text, int offset) {
        return offset > 0 && offset < text.length()
                && Character.isHighSurrogate(text.charAt(offset - 1)) && Character.isLowSurrogate(text.charAt(offset));
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private Unavailable stale() {
        return new Unavailable(409, "stale_source", "The file no longer matches the indexed revision. Reindex the project");
    }

    record Snippet(long symbolId, String file, int startLine, int endLine, String sha256,
                   int offset, Integer nextOffset, String text) { }

    static final class Unavailable extends Exception {
        final int status;
        final String code;

        Unavailable(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }
}

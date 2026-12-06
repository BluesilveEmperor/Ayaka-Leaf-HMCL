// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util.io;

import kala.compress.archivers.zip.ZipArchiveEntry;
import kala.compress.archivers.zip.ZipArchiveReader;
import org.bluesilveemperor.hmcl.util.Lang;
import org.bluesilveemperor.hmcl.util.StringUtils;
import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.bluesilveemperor.hmcl.util.tree.ZipFileTree;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.spi.FileSystemProvider;
import java.util.*;
import java.util.zip.ZipException;

/// Provides ZIP archive access and filename encoding detection.
///
/// @author huangyuhui
@NotNullByDefault
public final class CompressingUtils {

    /// ZIP filesystem provider, or `null` when the runtime does not include one.
    private static final @Nullable FileSystemProvider ZIPFS_PROVIDER = FileSystemProvider.installedProviders().stream()
            .filter(it -> "jar".equalsIgnoreCase(it.getScheme()))
            .findFirst()
            .orElse(null);

    /// Whether the platform's native charset combines bytes into multi-byte
    /// sequences. Single-byte charsets map every byte independently and
    /// therefore decode almost any byte sequence, so they must not be tried
    /// before the discriminating multi-byte candidates.
    private static final boolean NATIVE_CHARSET_IS_MULTIBYTE = hasMultiByteSequences(OperatingSystem.NATIVE_CHARSET);

    /// Filename charset candidates in priority order. The native charset is
    /// tried right after UTF-8 only when it is multi-byte; single-byte native
    /// charsets keep their regular positions in the list below.
    private static final @Unmodifiable List<String> FILENAME_ENCODING_CANDIDATES = buildFilenameEncodingCandidates();

    /// Prevents instantiation of this utility class.
    private CompressingUtils() {
    }

    /// Guesses a charset for the archive's unmarked entry names, defaulting to UTF-8.
    ///
    /// Names marked as UTF-8 or supplied by a Unicode extra field are excluded.
    /// UTF-8 is preferred when it can decode every remaining name, including when
    /// there are no remaining names. Otherwise, statistical candidates are tried
    /// in descending score order, including low-scoring candidates when necessary.
    /// Candidates must strictly decode every unmarked name. If none qualifies,
    /// UTF-8 is returned even if some names cannot be decoded with it.
    /// Successful decoding does not guarantee that the original charset was identified.
    ///
    /// @param zipFile archive to inspect
    /// @return guessed filename charset, or UTF-8 when no candidate qualifies
    /// @throws IOException if the archive cannot be read or its reader cannot be closed
    static Charset findSuitableEncoding(Path zipFile) throws IOException {
        try (ZipArchiveReader zf = openZipFile(zipFile, StandardCharsets.UTF_8)) {
            return findSuitableEncoding(zf);
        }
    }

    /// Guesses a filename charset without closing the supplied reader,
    /// defaulting to UTF-8 when no candidate qualifies.
    ///
    /// Statistical sampling is bounded, but charset validation covers every
    /// unmarked entry and resets decoder state between filenames.
    /// The native charset participates only when it is multi-byte, so the
    /// result does not depend on the platform's single-byte charsets.
    static Charset findSuitableEncoding(ZipArchiveReader zipFile) {
        @Nullable List<byte[]> rawNames = null;

        for (ZipArchiveEntry entry : zipFile.getEntries()) {
            if (entry.getNameSource() == ZipArchiveEntry.NameSource.NAME_WITH_EFS_FLAG)
                continue;

            byte @Nullable [] rawName = entry.getRawName();
            if (rawName == null || StringUtils.isASCII(rawName))
                continue;

            if (rawNames == null)
                rawNames = new ArrayList<>();

            rawNames.add(rawName);
        }

        if (rawNames == null)
            return StandardCharsets.UTF_8;

        CharBuffer cb = CharBuffer.allocate(128);

        loop:
        for (String candidate : FILENAME_ENCODING_CANDIDATES) {
            Charset charset;

            try {
                charset = Charset.forName(candidate);
            } catch (Exception ignored) {
                continue;
            }

            CharsetDecoder decoder = charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);

            for (byte[] ba : rawNames) {
                decoder.reset();
                int clen = (int) (ba.length * decoder.maxCharsPerByte());
                if (clen == 0) continue;
                if (clen <= cb.capacity())
                    cb.clear();
                else
                    cb = CharBuffer.allocate(clen);

                ByteBuffer bb = ByteBuffer.wrap(ba, 0, ba.length);
                CoderResult cr = decoder.decode(bb, cb, true);
                if (!cr.isUnderflow()) continue loop;
                cr = decoder.flush(cb);
                if (!cr.isUnderflow()) continue loop;
            }
            return charset;
        }

        return StandardCharsets.UTF_8;
    }

    /// Builds the priority-ordered filename charset candidate list.
    ///
    /// UTF-8 is always first, followed by the native charset only when it is
    /// multi-byte (see [#NATIVE_CHARSET_IS_MULTIBYTE]), then by the fixed
    /// statistical candidates.
    private static @Unmodifiable List<String> buildFilenameEncodingCandidates() {
        List<String> candidates = new ArrayList<>();
        candidates.add("UTF-8");
        if (NATIVE_CHARSET_IS_MULTIBYTE)
            candidates.add(OperatingSystem.NATIVE_CHARSET.name());
        candidates.addAll(List.of(
                "GB18030",
                "Big5",
                "Shift_JIS",
                "EUC-JP",
                "ISO-2022-JP",
                "EUC-KR",
                "ISO-2022-KR",
                "KOI8-R",
                "windows-1251",
                "x-MacCyrillic",
                "IBM855",
                "IBM866",
                "windows-1252",
                "ISO-8859-1",
                "ISO-8859-5",
                "ISO-8859-7",
                "ISO-8859-8"
        ));
        return List.copyOf(candidates);
    }

    /// Returns `true` when the charset combines bytes into multi-byte
    /// sequences, detected by a byte that is malformed on its own but becomes
    /// decodable when followed by another byte. Single-byte charsets map every
    /// byte independently, so they never satisfy this test.
    private static boolean hasMultiByteSequences(Charset charset) {
        CharsetDecoder prober = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);

        for (int lead = 0x80; lead <= 0xFF; lead++) {
            if (decodesFully(prober, new byte[]{(byte) lead}))
                continue;

            for (int trail = 0x20; trail <= 0xFF; trail++) {
                if (decodesFully(prober, new byte[]{(byte) lead, (byte) trail}))
                    return true;
            }
        }

        return false;
    }

    /// Returns `true` when the decoder accepts the complete input in a single
    /// pass with malformed and unmappable input reported as errors. The
    /// decoder is reset first, so the check is stateless and reusable.
    private static boolean decodesFully(CharsetDecoder decoder, byte[] bytes) {
        decoder.reset();
        try {
            decoder.decode(ByteBuffer.wrap(bytes));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /// Opens an owning ZIP tree using detected filename encoding.
    ///
    /// @throws IOException if opening or reading the archive fails
    public static ZipFileTree openZipTree(Path zipFile) throws IOException {
        return new ZipFileTree(openZipFile(zipFile));
    }

    /// Opens a ZIP reader using detected filename encoding.
    ///
    /// The caller must close the returned reader. Readers opened during detection
    /// are closed if detection fails.
    ///
    /// @throws IOException if opening, reading, or closing an intermediate reader fails
    public static ZipArchiveReader openZipFile(Path zipFile) throws IOException {
        ZipArchiveReader zipReader = openZipFile(zipFile, StandardCharsets.UTF_8);

        Charset suitableEncoding;
        try {
            suitableEncoding = findSuitableEncoding(zipReader);
        } catch (Throwable e) {
            IOUtils.closeQuietly(zipReader, e);
            throw e;
        }
        if (suitableEncoding == StandardCharsets.UTF_8)
            return zipReader;

        zipReader.close();
        return openZipFile(zipFile, suitableEncoding);
    }

    /// Opens a reader using the supplied charset for names without Unicode metadata.
    private static ZipArchiveReader openZipFile(Path zipFile, Charset charset) throws IOException {
        return new ZipArchiveReader(zipFile, charset, true, true);
    }

    /// Configures a ZIP filesystem whose filename charset is detected when opened.
    public static final class Builder {
        /// Whether the provider should use temporary files for entry updates.
        private boolean useTempFile = false;
        /// Whether to pass the provider's archive-creation option.
        private final boolean create;
        /// Archive whose names are inspected before opening the filesystem.
        private final Path zip;

        /// Creates a builder with the supplied archive path and creation option.
        public Builder(Path zip, boolean create) {
            this.zip = zip;
            this.create = create;
        }

        /// Sets temporary-file usage for entry updates and returns this builder.
        public Builder setUseTempFile(boolean useTempFile) {
            this.useTempFile = useTempFile;
            return this;
        }

        /// Detects names in the existing archive and opens its filesystem.
        ///
        /// The caller must close the returned filesystem. Encoding detection requires
        /// an existing archive even when the creation option is enabled.
        ///
        /// @throws IOException if detection or opening the filesystem fails
        public FileSystem build() throws IOException {
            return createZipFileSystem(zip, create, useTempFile, findSuitableEncoding(zip));
        }
    }

    /// Creates a builder with archive creation disabled.
    public static Builder readonly(Path zipFile) {
        return new Builder(zipFile, false);
    }

    /// Creates a builder with archive creation and temporary-file updates enabled.
    public static Builder writable(Path zipFile) {
        return new Builder(zipFile, true).setUseTempFile(true);
    }

    /// Opens an existing ZIP filesystem using the provider's default filename charset.
    public static FileSystem createReadOnlyZipFileSystem(Path zipFile) throws IOException {
        return createReadOnlyZipFileSystem(zipFile, null);
    }

    /// Opens an existing ZIP filesystem with the supplied filename charset,
    /// or the provider's default when `charset` is `null`.
    public static FileSystem createReadOnlyZipFileSystem(Path zipFile, @Nullable Charset charset) throws IOException {
        return createZipFileSystem(zipFile, false, false, charset);
    }

    /// Opens or creates a ZIP filesystem with temporary-file updates and the
    /// provider's default filename charset.
    public static FileSystem createWritableZipFileSystem(Path zipFile) throws IOException {
        return createWritableZipFileSystem(zipFile, null);
    }

    /// Opens or creates a ZIP filesystem with temporary-file updates and the
    /// supplied filename charset, or the provider's default when `charset` is `null`.
    public static FileSystem createWritableZipFileSystem(Path zipFile, @Nullable Charset charset) throws IOException {
        return createZipFileSystem(zipFile, true, true, charset);
    }

    /// Opens a ZIP filesystem with the supplied provider options.
    ///
    /// The caller must close the returned filesystem. This method does not detect
    /// filename encoding or enforce read-only access.
    ///
    /// @param zipFile archive to open
    /// @param create whether a missing archive may be created
    /// @param useTempFile whether to use temporary files for entry updates
    /// @param encoding filename charset, or `null` for the provider's default
    /// @return newly opened filesystem
    /// @throws IOException if opening fails, including when the ZIP provider is unavailable
    public static FileSystem createZipFileSystem(Path zipFile, boolean create, boolean useTempFile, @Nullable Charset encoding) throws IOException {
        Map<String, Object> env = new HashMap<>();
        if (create)
            env.put("create", "true");
        if (encoding != null)
            env.put("encoding", encoding.name());
        if (useTempFile)
            env.put("useTempFile", true);
        try {
            if (ZIPFS_PROVIDER == null)
                throw new FileSystemNotFoundException("Module jdk.zipfs does not exist");

            return ZIPFS_PROVIDER.newFileSystem(zipFile, env);
        } catch (UnsupportedOperationException ex) {
            throw new ZipException("Not a zip file");
        } catch (FileSystemNotFoundException ex) {
            throw Lang.apply(new ZipException("Java Environment is broken"), it -> it.initCause(ex));
        }
    }

    /// Reads a ZIP entry as UTF-8 text and closes the archive reader.
    ///
    /// @param zipFile archive to read using the reader's default filename charset
    /// @param name entry path, such as `A/B/C/D.txt`
    /// @return decoded entry contents, replacing malformed UTF-8 sequences
    /// @throws IOException if the archive or entry cannot be read
    /// @throws NullPointerException if the entry does not exist
    public static String readTextZipEntry(Path zipFile, String name) throws IOException {
        try (ZipArchiveReader s = new ZipArchiveReader(zipFile)) {
            return readTextZipEntry(s, name);
        }
    }

    /// Reads a ZIP entry as UTF-8 text, closing its stream but leaving the reader open.
    ///
    /// @param zipFile archive reader
    /// @param name entry path, such as `A/B/C/D.txt`
    /// @return decoded entry contents, replacing malformed UTF-8 sequences
    /// @throws IOException if the entry cannot be read
    /// @throws NullPointerException if the entry does not exist
    public static String readTextZipEntry(ZipArchiveReader zipFile, String name) throws IOException {
        return IOUtils.readFullyAsString(zipFile.getInputStream(zipFile.getEntry(name)));
    }

}

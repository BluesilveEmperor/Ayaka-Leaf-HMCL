// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util.io;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Pumps an input stream line-by-line on the calling thread.
///
/// Each decoded line is delivered to the callback until the stream ends or the
/// pumping thread is interrupted.
///
/// @author huangyuhui
public final class StreamPump implements Runnable {

    private final InputStream inputStream;
    private final Consumer<String> callback;
    private final Charset charset;

    /// Creates a pump that discards all lines as UTF-8.
    public StreamPump(InputStream inputStream) {
        this(inputStream, s -> {});
    }

    /// Creates a UTF-8 pump delivering each line to the callback.
    public StreamPump(InputStream inputStream, Consumer<String> callback) {
        this(inputStream, callback, StandardCharsets.UTF_8);
    }

    /// Creates a pump decoding with the given charset and delivering each line to the callback.
    public StreamPump(InputStream inputStream, Consumer<String> callback, Charset charset) {
        this.inputStream = inputStream;
        this.callback = callback;
        this.charset = charset;
    }

    @Override
    public void run() {
        try (BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(inputStream, charset))) {
            String line;
            while ((line = bufferedReader.readLine()) != null) {
                if (Thread.currentThread().isInterrupted()) {
                    Thread.currentThread().interrupt();
                    break;
                }

                callback.accept(line);
            }
        } catch (IOException e) {
            LOG.error("An error occurred when reading stream", e);
        }
    }

}

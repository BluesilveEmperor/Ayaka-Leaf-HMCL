// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util.gson;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/// Tests the UUID JSON adapter.
@NotNullByDefault
public final class UUIDTypeAdapterTest {
    /// Tests that the shared Gson writes ordinary UUID values as standard UUID strings.
    @Test
    public void jsonUtilsWritesStandardUUID() {
        UUID uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

        assertEquals("\"123e4567-e89b-12d3-a456-426614174000\"", JsonUtils.GSON.toJson(uuid, UUID.class));
        assertEquals(uuid, JsonUtils.GSON.fromJson("\"123e4567e89b12d3a456426614174000\"", UUID.class));
    }
}

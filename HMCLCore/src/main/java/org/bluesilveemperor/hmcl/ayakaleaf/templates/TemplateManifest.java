// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.templates;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;

/// One built-in Chinese template manifest (US1 / FR-001), parsed from the
/// bundled `template.json` of the template resource directory
/// (`assets/ayaka/templates/<id>/`).
///
/// The fields mirror the reference implementation's template metadata:
/// the display name and description are literal Chinese strings (the
/// product is Chinese-first; the reference templates carry no i18n keys),
/// the entry file and the recommended engine drive the card's meta line,
/// and the version tracks the versioned content zip for future update
/// channels.
///
/// @param id the template identifier, e.g. `exam`; matches the resource
///           directory name
/// @param category the scenario category, e.g. `exam` / `thesis` /
///                 `contest` / `journal`
/// @param title the display name, e.g. `中学试卷`
/// @param description the scenario and usage description
/// @param version the template content version (SemVer)
/// @param entryFile the project-relative entry file, e.g. `main.tex`
/// @param engine the recommended compile engine, e.g. `xelatex`
/// @param minImageVariant the minimum image variant required to compile
@NotNullByDefault
public record TemplateManifest(
        String id,
        String category,
        String title,
        String description,
        String version,
        String entryFile,
        String engine,
        String minImageVariant) {

    /// The default compile engine when the manifest omits it.
    private static final String DEFAULT_ENGINE = "xelatex";

    /// The default category when the manifest omits it.
    private static final String DEFAULT_CATEGORY = "general";

    /// The default minimum image variant when the manifest omits it.
    private static final String DEFAULT_IMAGE_VARIANT = "full";

    /// The default content version when the manifest omits it.
    private static final String DEFAULT_VERSION = "0.0.0";

    /// Parses one manifest from its `template.json` root object.
    ///
    /// Tolerant parsing: missing optional members fall back to the
    /// defaults above; a missing `id`, `title` or `entry` rejects the
    /// manifest (the caller skips the template).
    ///
    /// @param root the parsed `template.json` object
    /// @return the manifest
    /// @throws IllegalArgumentException when a mandatory member is missing
    public static TemplateManifest fromJson(JsonObject root) {
        String id = stringMember(root, "id").trim();
        String title = stringMember(root, "title").trim();
        String entryFile = stringMember(root, "entry").trim();
        if (id.isEmpty() || title.isEmpty() || entryFile.isEmpty()) {
            throw new IllegalArgumentException("template.json 缺少 id/title/entry 必填字段");
        }
        String category = stringMember(root, "category").trim();
        String engine = stringMember(root, "engine").trim();
        String version = stringMember(root, "version").trim();
        String minImageVariant = stringMember(root, "minImageVariant").trim();
        return new TemplateManifest(
                id,
                category.isEmpty() ? DEFAULT_CATEGORY : category,
                title,
                stringMember(root, "description").trim(),
                version.isEmpty() ? DEFAULT_VERSION : version,
                entryFile,
                engine.isEmpty() ? DEFAULT_ENGINE : engine,
                minImageVariant.isEmpty() ? DEFAULT_IMAGE_VARIANT : minImageVariant);
    }

    /// Reads a string member of a JSON object, defaulting to empty.
    private static String stringMember(JsonObject object, String member) {
        JsonElement value = object.get(member);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }
}

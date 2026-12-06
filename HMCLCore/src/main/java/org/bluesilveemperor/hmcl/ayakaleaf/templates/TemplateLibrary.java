// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.templates;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The built-in Chinese template library (US1 / FR-001): a code-level
/// registry of the five bundled templates whose resources live in the
/// application resources under `assets/ayaka/templates/<id>/`
/// (`template.json` + `preview.png` + `content.zip`), ported from the
/// reference implementation.
///
/// The registry lists the five template ids explicitly (mirroring the
/// reference's code-level `Templates` array) so a resource dropped
/// without a registry entry is never shown, and a broken resource only
/// logs a warning and is skipped — the remaining templates stay usable.
///
/// All methods are blocking; the reads are small classpath resource
/// loads, safe on any scheduler.
@NotNullByDefault
public final class TemplateLibrary {

    /// The five built-in template ids in display order: 中学试卷,
    /// 高中答题卡, 本科毕设, 竞赛报告, 国内期刊投稿.
    private static final List<String> TEMPLATE_IDS =
            List.of("exam", "answersheet", "thesis", "contest", "journal");

    /// The classpath root of the template resources.
    private static final String RESOURCE_ROOT = "/assets/ayaka/templates/";

    private TemplateLibrary() {
    }

    /// Lists the manifests of all loadable built-in templates in display
    /// order; a broken template resource is skipped with a warning.
    ///
    /// @return the loadable template manifests
    public static @Unmodifiable List<TemplateManifest> list() {
        List<TemplateManifest> manifests = new ArrayList<>(TEMPLATE_IDS.size());
        for (String id : TEMPLATE_IDS) {
            try {
                manifests.add(loadManifest(id));
            } catch (TemplateException broken) {
                LOG.warning("[AyakaLeaf] template '" + id + "' skipped: " + broken.getMessage(), broken);
            }
        }
        return List.copyOf(manifests);
    }

    /// Returns the manifest of the given template id.
    ///
    /// @param templateId the template identifier, e.g. `exam`
    /// @return the manifest
    /// @throws TemplateException when the manifest is missing or broken
    public static TemplateManifest getTemplate(String templateId) throws TemplateException {
        return loadManifest(templateId);
    }

    /// Loads the preview image bytes (`preview.png`) of the template;
    /// used for the page's preview thumbnails.
    ///
    /// @param template the template manifest
    /// @return the PNG bytes
    /// @throws TemplateException when the preview resource is missing or unreadable
    public static byte[] loadPreview(TemplateManifest template) throws TemplateException {
        return readResource(resourcePath(template.id(), "preview.png"));
    }

    /// Loads the content package bytes (`content.zip`) of the template:
    /// the versioned zip holding the project content tree with relative
    /// entry paths.
    ///
    /// @param template the template manifest
    /// @return the zip bytes
    /// @throws TemplateException when the content resource is missing or unreadable
    public static byte[] loadContentZip(TemplateManifest template) throws TemplateException {
        return readResource(resourcePath(template.id(), "content.zip"));
    }

    /// Loads and parses the `template.json` of the given template id.
    private static TemplateManifest loadManifest(String templateId) throws TemplateException {
        byte[] bytes = readResource(resourcePath(templateId, "template.json"));
        String json = new String(bytes, StandardCharsets.UTF_8);
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            TemplateManifest manifest = TemplateManifest.fromJson(root);
            if (!manifest.id().equals(templateId)) {
                throw new TemplateException("template.json 的 id（" + manifest.id()
                        + "）与目录名（" + templateId + "）不一致");
            }
            return manifest;
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException broken) {
            throw new TemplateException("模板 " + templateId + " 的清单解析失败", broken);
        }
    }

    /// Builds the classpath path of one file of a template directory.
    private static String resourcePath(String templateId, String fileName) {
        return RESOURCE_ROOT + templateId + "/" + fileName;
    }

    /// Reads a classpath resource, falling back to the context class
    /// loader so resources of the application module are visible from
    /// the core library too.
    private static byte[] readResource(String resource) throws TemplateException {
        byte[] bytes = tryRead(TemplateLibrary.class.getResourceAsStream(resource));
        if (bytes == null) {
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            bytes = context == null ? null : tryRead(context.getResourceAsStream(resource.substring(1)));
        }
        if (bytes == null || bytes.length == 0) {
            throw new TemplateException("模板资源不存在或为空：" + resource);
        }
        return bytes;
    }

    /// Fully reads a possibly-`null` stream into a byte array.
    private static @Nullable byte[] tryRead(@Nullable InputStream input) {
        if (input == null) {
            return null;
        }
        try (InputStream stream = input) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            stream.transferTo(buffer);
            return buffer.toByteArray();
        } catch (IOException failure) {
            LOG.warning("[AyakaLeaf] failed to read a template resource", failure);
            return null;
        }
    }
}

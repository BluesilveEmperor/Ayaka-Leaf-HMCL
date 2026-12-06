// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.templates;

import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The one-click template creation service (US1 / FR-002, FR-003,
/// FR-004): packages the template's content tree and uploads it through
/// the server's project-import entry point, creating a **new** project
/// of the current local user's session.
///
/// Flow (mirror of the reference implementation):
///
/// 1. read the template content zip and repackage it with relative
///    entry paths (a defensive `content/` prefix strip; metadata like
///    `template.json`/`preview.png` never enters the project);
/// 2. resolve the credential of the local user (auto-provisioned
///    account) through the unified web session layer (plan decision R2);
/// 3. avoid duplicate project display names by checking the user's
///    project list first and appending ` (2)`, ` (3)`, … — the check is
///    best-effort and fails open (FR-003: only new projects, sequenced
///    names, never overwrites);
/// 4. `POST /project/new/upload` (multipart `name` + `qqfile`) returns
///    `{ success, project_id }`; session loss re-logs-in once inside the
///    web client.
///
/// The upload is a single atomic request — a failure creates no
/// half-finished project (FR-004: no residue), and the caller keeps its
/// page and shows the localized failure reason.
///
/// All methods are blocking; call them on an I/O scheduler, never on
/// the JavaFX application thread.
@NotNullByDefault
public final class TemplateUploadService {

    /// The outcome of one successful one-click creation.
    ///
    /// @param templateId the source template identifier
    /// @param templateTitle the source template display name
    /// @param projectId the created 24-hex Overleaf project id
    /// @param projectName the final (unique) project display name
    /// @param requestedName the display name before deduplication
    public record CreateResult(String templateId, String templateTitle,
                               String projectId, String projectName, String requestedName) {

        /// Returns whether the name was sequenced to avoid a duplicate.
        public boolean renamed() {
            return !projectName.equals(requestedName);
        }
    }

    /// The maximum duplicate-name sequence tried before falling back to
    /// an always-unique name.
    private static final int MAX_NAME_SEQUENCE = 100;

    private TemplateUploadService() {
    }

    /// Creates a new project from a built-in template through the
    /// current local user's server session.
    ///
    /// @param template the template manifest
    /// @param localUserName the local user name driving the credential
    /// @param projectName the desired project display name, `null` for
    ///                    the template title; sequenced on duplicates
    /// @param progress the consumer of the localized step descriptions,
    ///                 may be called from the I/O thread
    /// @return the creation result with the project id
    /// @throws TemplateException when the template resource is unusable
    /// @throws OverleafAccountException when the credential cannot be resolved
    /// @throws OverleafWebException when the session or the upload fails
    public static CreateResult createProjectFromTemplate(
            TemplateManifest template, String localUserName, @Nullable String projectName,
            Consumer<String> progress) throws TemplateException, OverleafAccountException, OverleafWebException {
        String requestedName = projectName == null || projectName.isBlank()
                ? template.title() : projectName.trim();

        progress.accept("正在读取模板内容…");
        byte[] uploadZip = buildUploadZip(template);
        int entryCount = countZipEntries(uploadZip);
        if (entryCount == 0) {
            throw new TemplateException("模板 " + template.title() + " 的内容包为空，无法创建项目。");
        }

        progress.accept("正在登录服务…");
        OverleafWebClient client = OverleafWebClient.forLocalUser(localUserName);

        String uniqueName = resolveUniqueProjectName(client, requestedName);
        progress.accept("正在上传并创建项目…");
        String projectId = client.uploadProjectZip(uniqueName, uploadZip);

        LOG.info("[AyakaLeaf] template '" + template.id() + "' created project " + projectId
                + " (" + entryCount + " entries, name '" + uniqueName + "')");
        return new CreateResult(template.id(), template.title(), projectId, uniqueName, requestedName);
    }

    /// Reads the template content zip and repackages it with relative
    /// entry paths: directory entries are dropped (the server creates
    /// folders from file paths) and a defensive `content/` prefix of
    /// packaged resources is stripped.
    private static byte[] buildUploadZip(TemplateManifest template) throws TemplateException {
        byte[] contentZip = TemplateLibrary.loadContentZip(template);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipInputStream source = new ZipInputStream(new ByteArrayInputStream(contentZip));
             ZipOutputStream target = new ZipOutputStream(buffer)) {
            ZipEntry entry;
            while ((entry = source.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (name.startsWith("content/")) {
                    name = name.substring("content/".length());
                }
                if (name.isEmpty() || name.startsWith("/") || name.contains("..")) {
                    continue;
                }
                target.putNextEntry(new ZipEntry(name));
                source.transferTo(target);
                target.closeEntry();
            }
        } catch (IOException failure) {
            throw new TemplateException("读取模板 " + template.title() + " 的内容包失败", failure);
        }
        return buffer.toByteArray();
    }

    /// Counts the file entries of a zip without decompressing the
    /// bodies.
    private static int countZipEntries(byte[] zipBytes) {
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            while (zip.getNextEntry() != null) {
                count++;
            }
        } catch (IOException ignored) {
            // The upload itself surfaces a broken zip; counting is advisory.
        }
        return count;
    }

    /// Resolves a project display name not colliding with the user's
    /// existing project names: exact collisions get ` (2)`, ` (3)`, …
    /// appended; beyond [MAX_NAME_SEQUENCE] a timestamp suffix makes the
    /// name unique. The lookup fails open — a query error keeps the
    /// requested name (the server accepts duplicate names too).
    private static String resolveUniqueProjectName(OverleafWebClient client, String requestedName) {
        Set<String> existing;
        try {
            existing = new HashSet<>();
            for (OverleafWebClient.ProjectSummary project : client.listProjects()) {
                existing.add(project.name());
            }
        } catch (OverleafWebException unavailable) {
            LOG.warning("[AyakaLeaf] project list unavailable for the name check; using the requested name",
                    unavailable);
            return requestedName;
        }
        if (!existing.contains(requestedName)) {
            return requestedName;
        }
        for (int sequence = 2; sequence <= MAX_NAME_SEQUENCE; sequence++) {
            String candidate = requestedName + " (" + sequence + ")";
            if (!existing.contains(candidate)) {
                return candidate;
            }
        }
        return requestedName + " (" + System.currentTimeMillis() + ")";
    }
}

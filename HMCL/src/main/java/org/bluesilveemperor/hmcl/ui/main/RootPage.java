// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.main;

import javafx.beans.property.ReadOnlyObjectProperty;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.SVG;
import org.bluesilveemperor.hmcl.ui.animation.AnimationUtils;
import org.bluesilveemperor.hmcl.ui.ayaka.ServicePage;
import org.bluesilveemperor.hmcl.ui.construct.AdvancedListItem;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorAnimatedPage;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// Displays the AyakaLeaf service dashboard and the launcher navigation sidebar.
public class RootPage extends DecoratorAnimatedPage implements DecoratorPage {
    /// The home content, created on first access.
    private @Nullable ServicePage servicePage;

    /// Creates the home page and its navigation entries.
    public RootPage() {
        getStyleClass().remove("gray-background");
        getLeft().getStyleClass().add("gray-background");

        // first item in left sidebar: the service dashboard (home content)
        AdvancedListItem serviceItem = new AdvancedListItem();
        serviceItem.setLeftIcon(SVG.HOME);
        serviceItem.setTitle(i18n("ayaka.service"));
        serviceItem.setOnAction(e -> Controllers.navigate(Controllers.getRootPage()));

        // the environment self-check entry (US10): opens the per-engine
        // check page with repair guidance; manual entry besides the
        // first-launch auto jump (FR-040).
        AdvancedListItem environmentItem = new AdvancedListItem();
        environmentItem.setLeftIcon(SVG.CHECK_CIRCLE);
        environmentItem.setTitle(i18n("ayaka.envcheck"));
        environmentItem.setOnAction(e -> Controllers.navigate(Controllers.getEnvironmentPage()));

        // second item in left sidebar: the local-user account center
        AdvancedListItem accountItem = new AdvancedListItem();
        accountItem.setLeftIcon(SVG.PERSON);
        accountItem.setTitle(i18n("ayaka.account"));
        accountItem.setOnAction(e -> Controllers.navigate(Controllers.getAccountCenterPage()));

        // third item in left sidebar: container image management
        AdvancedListItem imageItem = new AdvancedListItem();
        imageItem.setLeftIcon(SVG.PACKAGE);
        imageItem.setTitle(i18n("ayaka.images"));
        imageItem.setOnAction(e -> Controllers.navigate(Controllers.getImageManagementPage()));

        // forth item in left sidebar: backup and restore
        AdvancedListItem backupItem = new AdvancedListItem();
        backupItem.setLeftIcon(SVG.ARCHIVE);
        backupItem.setTitle(i18n("ayaka.backup"));
        backupItem.setOnAction(e -> Controllers.navigate(Controllers.getBackupPage()));

        // fifth item in left sidebar: the built-in Chinese template library
        AdvancedListItem templatesItem = new AdvancedListItem();
        templatesItem.setLeftIcon(SVG.STYLE);
        templatesItem.setTitle(i18n("ayaka.templates"));
        templatesItem.setOnAction(e -> Controllers.navigate(Controllers.getTemplateLibraryPage()));

        // sixth item in left sidebar: TeX package management
        AdvancedListItem packagesItem = new AdvancedListItem();
        packagesItem.setLeftIcon(SVG.EXTENSION);
        packagesItem.setTitle(i18n("ayaka.packages"));
        packagesItem.setOnAction(e -> Controllers.navigate(Controllers.getPackagePage()));

        // seventh item in left sidebar: local-folder sync bindings
        AdvancedListItem folderSyncItem = new AdvancedListItem();
        folderSyncItem.setLeftIcon(SVG.FOLDER);
        folderSyncItem.setTitle(i18n("ayaka.sync"));
        folderSyncItem.setOnAction(e -> Controllers.navigate(Controllers.getFolderSyncPage()));

        // eighth item in left sidebar: remote collaboration
        AdvancedListItem collabItem = new AdvancedListItem();
        collabItem.setLeftIcon(SVG.PUBLIC);
        collabItem.setTitle(i18n("ayaka.collab"));
        collabItem.setOnAction(e -> Controllers.navigate(Controllers.getCollabPage()));

        // ninth item in left sidebar: AyakaLeaf service settings (Pro switches, registration policy)
        AdvancedListItem ayakaSettingsItem = new AdvancedListItem();
        ayakaSettingsItem.setLeftIcon(SVG.TUNE);
        ayakaSettingsItem.setTitle(i18n("ayaka.settings"));
        ayakaSettingsItem.setOnAction(e -> Controllers.navigate(Controllers.getAyakaSettingsPage()));

        // tenth item in left sidebar: launcher settings
        AdvancedListItem launcherSettingsItem = new AdvancedListItem();
        launcherSettingsItem.setLeftIcon(SVG.SETTINGS);
        launcherSettingsItem.setTitle(i18n("settings"));
        launcherSettingsItem.setOnAction(e -> Controllers.navigate(Controllers.getSettingsPage()));

        if (AnimationUtils.isAnimationEnabled()) {
            launcherSettingsItem.setPrepareAction(Controllers::prepareSettingsPage);
        }

        // the left sidebar
        getSidebar()
                .startCategory(i18n("ayaka.service").toUpperCase(Locale.ROOT))
                .add(serviceItem)
                .add(environmentItem)
                .startCategory(i18n("ayaka.account").toUpperCase(Locale.ROOT))
                .add(accountItem)
                .startCategory(i18n("ayaka.manage").toUpperCase(Locale.ROOT))
                .add(imageItem)
                .add(backupItem)
                .add(templatesItem)
                .add(packagesItem)
                .add(folderSyncItem)
                .add(collabItem)
                .add(ayakaSettingsItem)
                .startCategory(i18n("settings").toUpperCase(Locale.ROOT))
                .add(launcherSettingsItem)
                .addNavigationDrawerItem(i18n("contact.chat"), SVG.CHAT, () -> {
                    Controllers.getSettingsPage().showFeedback();
                    Controllers.navigate(Controllers.getSettingsPage());
                });

        // the root page, with the sidebar in left, the service dashboard in center.
        setContent(getServicePage());
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return getServicePage().stateProperty();
    }

    /// Returns the home content showing the AyakaLeaf service dashboard.
    public ServicePage getServicePage() {
        if (servicePage == null) {
            servicePage = new ServicePage();
        }
        return servicePage;
    }
}

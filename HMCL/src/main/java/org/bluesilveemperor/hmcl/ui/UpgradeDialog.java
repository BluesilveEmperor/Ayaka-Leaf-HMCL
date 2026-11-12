// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXDialogLayout;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;

import org.bluesilveemperor.hmcl.ui.construct.DialogCloseEvent;
import org.bluesilveemperor.hmcl.ui.construct.JFXHyperlink;
import org.bluesilveemperor.hmcl.upgrade.RemoteVersion;
import org.bluesilveemperor.hmcl.util.StringUtils;

import static org.bluesilveemperor.hmcl.Metadata.MANUAL_UPDATE_URL;
import static org.bluesilveemperor.hmcl.ui.FXUtils.onEscPressed;
import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// Dialog that shows the release notes of a new version and offers to install it.
public final class UpgradeDialog extends JFXDialogLayout {

    public UpgradeDialog(RemoteVersion remoteVersion, Runnable updateRunnable) {
        Label heading = new Label(i18n("update.changelog"));
        heading.setPadding(new Insets(0, 0, 8, 0));
        setHeading(heading);

        TextArea changelog = new TextArea(
                StringUtils.isNotBlank(remoteVersion.changelog()) ? remoteVersion.changelog() : i18n("update.changelog.empty"));
        changelog.setEditable(false);
        changelog.setWrapText(true);
        changelog.setPrefRowCount(14);
        setBody(changelog);

        JFXHyperlink openInBrowser = new JFXHyperlink(i18n("web.view_in_browser"));
        openInBrowser.setExternalLink(MANUAL_UPDATE_URL);

        JFXButton updateButton = new JFXButton(i18n("update.accept"));
        updateButton.getStyleClass().add("dialog-accept");
        updateButton.setOnAction(e -> updateRunnable.run());

        JFXButton cancelButton = new JFXButton(i18n("button.cancel"));
        cancelButton.getStyleClass().add("dialog-cancel");
        cancelButton.setOnAction(e -> fireEvent(new DialogCloseEvent()));

        setActions(openInBrowser, updateButton, cancelButton);
        onEscPressed(this, cancelButton::fire);
    }
}

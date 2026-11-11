// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.ayaka;

import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.construct.ComponentList;
import org.jackhuang.hmcl.ui.construct.HintPane;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.construct.SpinnerPane;
import org.jetbrains.annotations.NotNullByDefault;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;

/// The local-user account center for the AyakaLeaf service.
///
/// The full page (password reset, admin-panel entry, and user management) is
/// assembled in later user stories; this skeleton provides the page frame.
@NotNullByDefault
public class AccountCenterPage extends SpinnerPane {

    /// Creates the account center skeleton.
    public AccountCenterPage() {
        VBox content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        ComponentList placeholder = new ComponentList();
        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.account.placeholder"));
        placeholder.getContent().add(hint);
        content.getChildren().add(placeholder);

        hideSpinner();
    }
}

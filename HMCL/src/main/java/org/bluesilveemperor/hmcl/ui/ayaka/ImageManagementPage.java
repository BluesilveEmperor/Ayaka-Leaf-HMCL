// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.ComponentList;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.bluesilveemperor.hmcl.ui.construct.SpinnerPane;
import org.jetbrains.annotations.NotNullByDefault;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// The container image management page for the AyakaLeaf service.
///
/// The full page (image list, offline import, deletion, and version switching) is
/// assembled in later user stories; this skeleton provides the page frame.
@NotNullByDefault
public class ImageManagementPage extends SpinnerPane {

    /// Creates the image management skeleton.
    public ImageManagementPage() {
        VBox content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        ComponentList placeholder = new ComponentList();
        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.images.placeholder"));
        placeholder.getContent().add(hint);
        content.getChildren().add(placeholder);

        hideSpinner();
    }
}

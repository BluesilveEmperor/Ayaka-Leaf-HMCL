// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.ayaka;

import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.construct.ComponentList;
import org.jackhuang.hmcl.ui.construct.HintPane;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.construct.SpinnerPane;
import org.jackhuang.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;

/// The AyakaLeaf service dashboard, shown as the launcher home content.
///
/// The full dashboard (service status card, start/stop controls, deployment guide card,
/// container list, and log viewer) is assembled in later user stories; this skeleton
/// provides the page frame and navigation title.
@NotNullByDefault
public class ServicePage extends SpinnerPane implements DecoratorPage {
    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(new State(i18n("ayaka.service"), null, false, false, false));

    /// The page content column.
    private final VBox content;

    /// Creates the service dashboard skeleton.
    public ServicePage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        ComponentList placeholder = new ComponentList();
        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.service.placeholder"));
        placeholder.getContent().add(hint);
        content.getChildren().add(placeholder);

        hideSpinner();
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}

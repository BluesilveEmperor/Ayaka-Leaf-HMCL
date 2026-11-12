// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.main;

import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import org.bluesilveemperor.hmcl.ui.SVG;
import org.bluesilveemperor.hmcl.ui.animation.TransitionPane;
import org.bluesilveemperor.hmcl.ui.construct.*;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorAnimatedPage;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;

import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// The launcher settings hub, hosting the general, appearance, help, feedback, and about tabs.
public class LauncherSettingsPage extends DecoratorAnimatedPage implements DecoratorPage, PageAware {
    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state = new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("settings")));

    /// Manages tab selection and content transitions independently of the sidebar.
    private final TabController tabController;

    /// The tab for general launcher settings.
    private final TabItem<SettingsPage> settingsTab;

    /// The tab for launcher appearance settings.
    private final TabItem<PersonalizationPage> personalizationTab;

    /// The tab displaying launcher help.
    private final TabItem<HelpPage> helpTab;

    /// The tab displaying launcher information.
    private final TabItem<AboutPage> aboutTab;

    /// The tab displaying feedback and contact information.
    private final TabItem<FeedbackPage> feedbackTab;

    /// The shared content transition pane.
    private final TransitionPane transitionPane = new TransitionPane();

    /// Creates the settings tabs and fills the shared navigation sidebar.
    public LauncherSettingsPage() {
        settingsTab = new TabItem<>(SettingsPage::new);
        personalizationTab = new TabItem<>(PersonalizationPage::new);
        helpTab = new TabItem<>(HelpPage::new);
        feedbackTab = new TabItem<>(FeedbackPage::new);
        aboutTab = new TabItem<>(AboutPage::new);
        tabController = new TabController(transitionPane,
                settingsTab,
                personalizationTab,
                helpTab,
                feedbackTab,
                aboutTab);

        tabController.selectTab(settingsTab);

        getSidebar()
                .addNavigationDrawerTab(tabController, settingsTab, i18n("settings.launcher.general"), SVG.TUNE)
                .addNavigationDrawerTab(tabController, personalizationTab, i18n("settings.launcher.appearance"), SVG.STYLE, SVG.STYLE_FILL)
                .startCategory(i18n("help").toUpperCase(Locale.ROOT))
                .addNavigationDrawerTab(tabController, helpTab, i18n("help"), SVG.HELP, SVG.HELP_FILL)
                .addNavigationDrawerTab(tabController, feedbackTab, i18n("contact"), SVG.FEEDBACK, SVG.FEEDBACK_FILL)
                .addNavigationDrawerTab(tabController, aboutTab, i18n("about"), SVG.INFO, SVG.INFO_FILL);

        setContent(transitionPane);
    }

    @Override
    public void onPageShown() {
        tabController.onPageShown();
    }

    @Override
    public void onPageHidden() {
        tabController.onPageHidden();
    }

    /// Selects the feedback tab.
    public void showFeedback() {
        tabController.selectTab(feedbackTab, false);
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}

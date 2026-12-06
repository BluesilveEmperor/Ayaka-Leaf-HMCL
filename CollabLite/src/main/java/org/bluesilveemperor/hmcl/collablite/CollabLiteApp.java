// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.collablite;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/// The CollabLite entry point (US11): a zero-dependency Swing form for
/// collaboration guests who only need to join a host's session. The user
/// pastes the host's 16-digit invite code and a display name; the join flow
/// then drives the shared [StateMachine] through the canonical guest stages
/// `WAIT_CORE → FIND_HOST → FORWARD → PROBE → PAIR → READY` on a worker
/// thread while the form reflects every transition on the event dispatch
/// thread (FR-042: install-free, zero runtime dependencies, guest-only
/// capabilities).
///
/// The concrete flow steps attach beside this skeleton: the network join
/// (embedded EasyTier core, host discovery, port forwards, language probe)
/// and the account pairing implement the same contracts as the main
/// application's `EasyTierManager`/`CollabPairingService`, line by line, so
/// an invitation issued by the main application joins cleanly (FR-043). A
/// failed pairing never rolls back established forwards and is retryable
/// through the same「加入协作」button.
@NotNullByDefault
public final class CollabLiteApp {

    /// The window title.
    private static final String TITLE = "CollabLite — AyakaLeaf 协作客户端";

    /// The status text of the idle stage.
    private static final String IDLE_STATUS = "请输入房主分享的邀请码与你的显示名，点击「加入协作」。";

    /// The timestamp format of the progress-log lines.
    private static final DateTimeFormatter LOG_TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    /// The join-flow state machine shared by every layer of the client.
    private final StateMachine machine = new StateMachine();

    /// The network joiner hosting the embedded EasyTier core.
    private final NetworkJoiner network = new NetworkJoiner(machine);

    /// The account pairing client aligned with the main application.
    private final PairingClient pairing = new PairingClient();

    /// The canonical invite code of the current pairing association; a
    /// change resets the retained account.
    private @Nullable String pairedCodeText;

    /// The main window.
    private final JFrame frame = new JFrame(TITLE);

    /// The invite-code input.
    private final JTextField inviteCodeField = new JTextField(20);

    /// The display-name input; defaults to the local user name.
    private final JTextField displayNameField = new JTextField(20);

    /// The join/retry button.
    private final JButton joinButton = new JButton("加入协作");

    /// The single-line status text.
    private final JLabel statusLabel = new JLabel();

    /// The multi-line progress log.
    private final JTextArea logArea = new JTextArea();

    /// The credential panel shown after a successful pairing.
    private final JPanel credentialPanel = new JPanel(new GridBagLayout());

    /// The collaboration email display.
    private final JTextField emailField = new JTextField(24);

    /// The collaboration password display.
    private final JTextField passwordField = new JTextField(24);

    /// The collaboration workbench URL display.
    private final JTextField urlField = new JTextField(24);

    /// The button opening the workbench in the system browser.
    private final JButton openPageButton = new JButton("打开协作页面");

    /// Entry point: shows the form on the event dispatch thread.
    ///
    /// @param args the command-line arguments; currently unused
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            setSystemLookAndFeel();
            new CollabLiteApp().show();
        });
    }

    /// Hides the constructor; the application creates exactly one instance
    /// through [main].
    private CollabLiteApp() {
    }

    /// Switches to the platform look and feel so the form blends into the
    /// desktop; a failure keeps the default look and feel, which stays
    /// fully usable.
    private static void setSystemLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException | RuntimeException unsupported) {
            // The default look and feel stays active; the form remains usable.
        }
    }

    /// Builds and shows the main window; must run on the event dispatch
    /// thread.
    private void show() {
        buildContent();
        machine.addListener((state, text) ->
                SwingUtilities.invokeLater(() -> onStateChanged(state, text)));
        joinButton.addActionListener(event -> startJoin());
        inviteCodeField.addActionListener(event -> startJoin());
        displayNameField.addActionListener(event -> startJoin());
        openPageButton.addActionListener(event -> openWorkbench());
        displayNameField.setText(System.getProperty("user.name", ""));
        machine.transitionTo(StateMachine.State.IDLE, IDLE_STATUS);
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        frame.pack();
        frame.setMinimumSize(frame.getSize());
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    /// Assembles the form panel, the progress log and the status line.
    private void buildContent() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(4, 6, 4, 6);

        constraints.gridx = 0;
        constraints.gridy = 0;
        constraints.anchor = GridBagConstraints.LINE_END;
        form.add(new JLabel("邀请码："), constraints);
        constraints.gridx = 1;
        constraints.anchor = GridBagConstraints.LINE_START;
        form.add(inviteCodeField, constraints);

        constraints.gridx = 0;
        constraints.gridy = 1;
        constraints.anchor = GridBagConstraints.LINE_END;
        form.add(new JLabel("显示名："), constraints);
        constraints.gridx = 1;
        constraints.anchor = GridBagConstraints.LINE_START;
        form.add(displayNameField, constraints);

        constraints.gridx = 1;
        constraints.gridy = 2;
        form.add(joinButton, constraints);

        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        logArea.setRows(12);
        JScrollPane logScroll = new JScrollPane(logArea);

        buildCredentialPanel();

        statusLabel.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(credentialPanel, BorderLayout.CENTER);
        bottom.add(statusLabel, BorderLayout.SOUTH);

        frame.setLayout(new BorderLayout());
        frame.add(form, BorderLayout.NORTH);
        frame.add(logScroll, BorderLayout.CENTER);
        frame.add(bottom, BorderLayout.SOUTH);
    }

    /// Builds the copyable credential panel shown after a successful
    /// pairing: the collaboration email, password and workbench URL, each
    /// with a one-click copy button, plus the button opening the workbench
    /// in the system browser (FR-042).
    private void buildCredentialPanel() {
        credentialPanel.setBorder(BorderFactory.createTitledBorder("协作凭据（请妥善保存）"));
        credentialPanel.setVisible(false);
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(2, 6, 2, 6);
        addCredentialRow(constraints, 0, "协作邮箱：", emailField);
        addCredentialRow(constraints, 1, "协作密码：", passwordField);
        addCredentialRow(constraints, 2, "协作地址：", urlField);
        constraints.gridx = 0;
        constraints.gridy = 3;
        constraints.gridwidth = 3;
        constraints.anchor = GridBagConstraints.CENTER;
        credentialPanel.add(openPageButton, constraints);
    }

    /// Adds one label + field + copy-button row to the credential panel.
    private void addCredentialRow(GridBagConstraints constraints, int row,
                                  String label, JTextField field) {
        JButton copyButton = new JButton("复制");
        copyButton.addActionListener(event -> copyToClipboard(field.getText(), copyButton));
        field.setEditable(false);
        constraints.gridx = 0;
        constraints.gridy = row;
        constraints.weightx = 0;
        constraints.anchor = GridBagConstraints.LINE_END;
        credentialPanel.add(new JLabel(label), constraints);
        constraints.gridx = 1;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.anchor = GridBagConstraints.LINE_START;
        credentialPanel.add(field, constraints);
        constraints.gridx = 2;
        constraints.weightx = 0;
        constraints.fill = GridBagConstraints.NONE;
        credentialPanel.add(copyButton, constraints);
    }

    /// Copies `text` to the system clipboard and flashes the button label
    /// as feedback.
    private static void copyToClipboard(String text, JButton button) {
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(text), null);
        button.setText("已复制");
        Timer restore = new Timer(1500, event -> button.setText("复制"));
        restore.setRepeats(false);
        restore.start();
    }

    /// Validates the form and starts the join flow on a worker thread; must
    /// run on the event dispatch thread.
    private void startJoin() {
        String codeText = inviteCodeField.getText().trim();
        if (codeText.isEmpty()) {
            JOptionPane.showMessageDialog(frame,
                    "请先输入房主分享的邀请码（形如 A/XXXX-XXXX-XXXX-XXXX）。",
                    TITLE, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // An empty display name is legal: the pairing contract sanitizes it
        // and falls back to `guest` (FR-030).
        String displayName = displayNameField.getText().trim();
        Thread worker = new Thread(() -> runJoinFlow(codeText, displayName), "CollabLite Join");
        worker.setDaemon(true);
        worker.start();
    }

    /// Reflects one state-machine transition in the form; must run on the
    /// event dispatch thread.
    private void onStateChanged(StateMachine.State state, String statusText) {
        statusLabel.setText(statusText);
        logArea.append(String.format(Locale.ROOT, "[%s] %s%n",
                LOG_TIME.format(LocalTime.now()), statusText));
        logArea.setCaretPosition(logArea.getDocument().getLength());
        boolean inputsEnabled = state == StateMachine.State.IDLE || state == StateMachine.State.ERROR;
        inviteCodeField.setEditable(inputsEnabled);
        displayNameField.setEditable(inputsEnabled);
        joinButton.setEnabled(inputsEnabled);
        joinButton.setText(state == StateMachine.State.ERROR ? "重试加入" : "加入协作");
    }

    /// Runs the join flow on the worker thread, driving the state machine
    /// through the canonical guest stages: the network join (embedded
    /// EasyTier core, host discovery, port forwards, language probe) runs
    /// through the shared [NetworkJoiner], then the account pairing runs
    /// through the [PairingClient] against the forwarded host address. A
    /// failure of either stage lands in `ERROR` with a user-ready Chinese
    /// reason; a pairing failure never rolls back the established forwards
    /// (FR-043) and the「重试加入」button re-enters the failed stage.
    private void runJoinFlow(String codeText, String displayName) {
        try {
            network.join(codeText);
        } catch (NetworkJoiner.JoinException failure) {
            machine.fail(failure.getMessage());
            return;
        }

        // A different invite code invalidates the previous account association.
        String canonical = canonicalCode(codeText);
        if (!canonical.equals(pairedCodeText)) {
            pairing.reset();
            pairedCodeText = canonical;
        }

        String baseUrl = network.baseUrl();
        if (baseUrl == null) {
            machine.fail("协作网络尚未建立，无法配对。");
            return;
        }

        machine.transitionTo(StateMachine.State.PAIR, "正在自动配对协作账号……");
        PairingClient.Credential credential;
        try {
            credential = pairing.pair(baseUrl, displayName);
        } catch (PairingClient.PairException failure) {
            machine.fail(failure.getMessage());
            return;
        }

        String url = baseUrl;
        SwingUtilities.invokeLater(() -> showCredentials(credential, url));
        machine.transitionTo(StateMachine.State.READY,
                "协作就绪！请复制下方的邮箱与密码，在协作页面登录使用。");
    }

    /// Populates and reveals the credential panel; must run on the event
    /// dispatch thread.
    private void showCredentials(PairingClient.Credential credential, String baseUrl) {
        emailField.setText(credential.email());
        passwordField.setText(credential.password());
        urlField.setText(baseUrl);
        credentialPanel.setVisible(true);
        frame.pack();
    }

    /// Opens the collaboration workbench in the system browser through the
    /// [CollabBrowserLauncher], falling back to a manual-copy hint when the
    /// desktop has no browser support; must run on the event dispatch
    /// thread.
    private void openWorkbench() {
        try {
            CollabBrowserLauncher.open(urlField.getText());
        } catch (IOException failure) {
            JOptionPane.showMessageDialog(frame,
                    "打开协作页面失败，请复制「协作地址」手动打开。\n" + failure.getMessage(),
                    TITLE, JOptionPane.WARNING_MESSAGE);
        }
    }

    /// Canonicalizes pasted invite-code text for the change comparison by
    /// keeping only its alphanumeric characters, upper-cased.
    private static String canonicalCode(String codeText) {
        StringBuilder digits = new StringBuilder();
        for (char c : codeText.toUpperCase(Locale.ROOT).toCharArray()) {
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                digits.append(c);
            }
        }
        return digits.toString();
    }
}

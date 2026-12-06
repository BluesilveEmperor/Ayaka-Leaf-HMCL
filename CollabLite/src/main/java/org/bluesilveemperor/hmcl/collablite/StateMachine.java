// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.collablite;

import org.jetbrains.annotations.NotNullByDefault;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/// The CollabLite join-flow state machine (US11): the canonical guest flow
/// `IDLE → WAIT_CORE → FIND_HOST → FORWARD → PROBE → PAIR → READY`, with
/// `ERROR` reachable from every stage and a retry that re-enters the flow at
/// the failed stage without discarding the work of the stages that already
/// succeeded (FR-043: a pairing failure never rolls back the port forwards).
///
/// The machine is deliberately lenient: every transition is accepted, because
/// the flattened CollabLite flow needs non-linear moves — a retry after a
/// pairing failure re-enters `PAIR` directly while the forwards established
/// by the earlier stages stay up, and a network-level retry restarts from
/// `WAIT_CORE`. The orchestrator owns the resume-point decision; this class
/// only records and publishes the current stage plus its status text.
///
/// Callers drive the machine from a worker thread and observe [Listener]
/// callbacks, which fire on the thread performing the transition; Swing
/// listeners marshal to the event dispatch thread themselves.
@NotNullByDefault
public final class StateMachine {

    /// The join-flow stages.
    public enum State {
        /// Waiting for the user to submit the invite code and display name.
        IDLE,
        /// Preparing and starting the embedded EasyTier core.
        WAIT_CORE,
        /// Scanning the virtual network's peer list for the host.
        FIND_HOST,
        /// Establishing the local TCP port forwards to the host.
        FORWARD,
        /// Probing the forwarded ports' interface languages.
        PROBE,
        /// Pairing the collaboration account on the host.
        PAIR,
        /// The collaboration session is fully usable.
        READY,
        /// The flow failed; see the status text for the reason. A retry
        /// re-enters the flow at the failed stage without discarding the
        /// work of the stages that already succeeded.
        ERROR;

        /// Returns whether the stage is one of the running stages of a join
        /// flow (`WAIT_CORE` … `PAIR`).
        ///
        /// @return whether a join flow is currently in progress
        public boolean isWorking() {
            return this != IDLE && this != READY && this != ERROR;
        }
    }

    /// An observer of state-machine transitions.
    public interface Listener {

        /// Receives every state transition.
        ///
        /// @param state the new stage
        /// @param statusText the new status text: the running step or the failure reason
        void onStateChanged(State state, String statusText);
    }

    /// The transition observers.
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    /// The current stage.
    private volatile State state = State.IDLE;

    /// The current status text: the running step or the failure reason.
    private volatile String statusText = "";

    /// Creates the machine in the [State#IDLE] stage.
    public StateMachine() {
    }

    /// Registers a transition observer.
    ///
    /// @param listener the observer; invoked on the thread performing the transition
    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    /// Removes a previously registered observer.
    ///
    /// @param listener the observer to remove
    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /// Returns the current stage.
    ///
    /// @return the current stage
    public State state() {
        return state;
    }

    /// Returns the current status text: the running step or the failure
    /// reason.
    ///
    /// @return the current status text
    public String statusText() {
        return statusText;
    }

    /// Returns whether a join flow is currently running.
    ///
    /// @return whether the current stage is one of the working stages
    public boolean isWorking() {
        return state.isWorking();
    }

    /// Performs a transition, publishing the new stage and status text to
    /// every observer. Transitions are lenient (see the class comment); the
    /// canonical flow is documented on [State].
    ///
    /// @param nextState the target stage
    /// @param nextStatusText the status text of the new stage
    public void transitionTo(State nextState, String nextStatusText) {
        state = nextState;
        statusText = nextStatusText;
        for (Listener listener : listeners) {
            listener.onStateChanged(nextState, nextStatusText);
        }
    }

    /// Fails the flow, publishing the reason. The work of the stages that
    /// already succeeded stays in place; the orchestrator decides where a
    /// retry resumes (FR-043).
    ///
    /// @param reason the user-readable failure reason; never carries a credential
    public void fail(String reason) {
        transitionTo(State.ERROR, reason);
    }
}

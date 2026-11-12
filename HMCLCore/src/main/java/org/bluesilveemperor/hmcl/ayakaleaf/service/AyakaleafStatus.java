// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.bluesilveemperor.hmcl.event.Event;
import org.bluesilveemperor.hmcl.event.EventManager;
import org.jetbrains.annotations.NotNullByDefault;

import java.util.Objects;

/// The six-state lifecycle of the AyakaLeaf service stack (plan decision D12).
///
/// Transitions: `NOT_DEPLOYED → (deploy) → STOPPED → (start) → STARTING →
/// (probe passes) → RUNNING → (stop) → STOPPING → STOPPED`; any failing step
/// of a start or stop run moves the stack to [ERROR]. The current state is
/// held statically next to the enum because the whole launcher manages
/// exactly one local service stack.
///
/// State changes are broadcast through [changedEvent]; listeners are invoked
/// synchronously on the thread that performed the transition, which is the
/// service worker thread during start/stop runs. UI subscribers must marshal
/// themselves back onto the JavaFX application thread.
@NotNullByDefault
public enum AyakaleafStatus {

    /// The embedded runtime has not been deployed yet.
    NOT_DEPLOYED,

    /// The service stack is deployed but not running.
    STOPPED,

    /// The service stack is starting up and has not passed the probe yet.
    STARTING,

    /// The service stack is running (probe passed).
    RUNNING,

    /// The service stack is shutting down.
    STOPPING,

    /// A start or stop attempt failed; the stack needs user attention.
    ERROR;

    /// Broadcast whenever the current status changes.
    ///
    /// @param source the status enum itself
    /// @param oldStatus the status before the transition
    /// @param newStatus the status after the transition
    public static final class ChangedEvent extends Event {

        /// The status before the transition.
        private final AyakaleafStatus oldStatus;

        /// The status after the transition.
        private final AyakaleafStatus newStatus;

        /// Creates a status-changed event.
        ///
        /// @param source the status enum class
        /// @param oldStatus the status before the transition
        /// @param newStatus the status after the transition
        public ChangedEvent(Object source, AyakaleafStatus oldStatus, AyakaleafStatus newStatus) {
            super(source);
            this.oldStatus = oldStatus;
            this.newStatus = newStatus;
        }

        /// Returns the status before the transition.
        public AyakaleafStatus getOldStatus() {
            return oldStatus;
        }

        /// Returns the status after the transition.
        public AyakaleafStatus getNewStatus() {
            return newStatus;
        }
    }

    /// The status-changed event manager; see the class documentation for the
    /// threading contract.
    private static final EventManager<ChangedEvent> CHANGED = new EventManager<>();

    /// The current status of the single local service stack.
    private static volatile AyakaleafStatus current = NOT_DEPLOYED;

    /// Returns the current status of the service stack.
    public static AyakaleafStatus current() {
        return current;
    }

    /// Returns the event manager broadcasting status transitions.
    ///
    /// UI pages subscribe here to refresh status cards in real time.
    public static EventManager<ChangedEvent> changedEvent() {
        return CHANGED;
    }

    /// Moves the stack to the given status and broadcasts the transition.
    /// A redundant transition to the current status is ignored.
    ///
    /// Only [AyakaleafService] drives transitions; the method is
    /// package-private on purpose.
    static void transitionTo(AyakaleafStatus next) {
        AyakaleafStatus old = current;
        if (old == next) {
            return;
        }
        current = next;
        CHANGED.fireEvent(new ChangedEvent(AyakaleafStatus.class, old, next));
    }

    /// Resets the current status without broadcasting an event.
    ///
    /// Used once during service initialization, before any UI subscribes, to
    /// restore the persisted deployed/stopped view of the stack.
    ///
    /// @param status the initial status derived from the persisted deployed flag
    static void resetTo(AyakaleafStatus status) {
        current = Objects.requireNonNull(status);
    }

    /// Returns whether this status is a transient run state ([STARTING] or
    /// [STOPPING]) during which no start/stop button should be actionable.
    public boolean isTransient() {
        return this == STARTING || this == STOPPING;
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.utils;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import org.opensearch.core.action.ActionListener;

/**
 * Runs an action that reports to a listener, and reports an exception that the action throws to that listener once.
 */
public final class NotifyOnce {

    private NotifyOnce() {}

    /**
     * Runs an action with a listener that is notified at most once. An exception thrown before the listener was notified
     * goes to the listener as the failure that {@code failure} builds. An exception thrown after the listener was
     * notified, such as one the listener throws, is rethrown, because the listener already has the result.
     *
     * @param listener the listener to notify
     * @param action runs the work and notifies the listener it is given
     * @param failure builds the failure for an exception that the action throws
     * @param <T> the response type
     */
    public static <T> void run(
        ActionListener<T> listener,
        Consumer<ActionListener<T>> action,
        Function<RuntimeException, Exception> failure
    ) {
        AtomicBoolean notified = new AtomicBoolean();
        ActionListener<T> once = ActionListener.notifyOnce(ActionListener.runBefore(listener, () -> notified.set(true)));
        try {
            action.accept(once);
        } catch (RuntimeException e) {
            if (notified.get()) {
                // Thrown after the listener was notified, so it is not a failure of the action.
                throw e;
            }
            once.onFailure(failure.apply(e));
        }
    }
}

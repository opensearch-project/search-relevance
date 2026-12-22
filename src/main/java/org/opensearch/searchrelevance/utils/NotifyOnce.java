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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.opensearch.core.action.ActionListener;

/**
 * Runs an action that reports to a listener, and makes sure that the listener is notified at most once.
 */
public final class NotifyOnce {

    private static final Logger LOGGER = LogManager.getLogger(NotifyOnce.class);

    private NotifyOnce() {}

    /**
     * Runs an action with a listener that is notified at most once. An exception thrown before the listener was notified
     * goes to the listener as the failure that {@code failure} builds from it. An exception thrown after the listener was
     * notified, such as one the listener throws, is logged and dropped: the listener already has the result, and a
     * rethrow would reach callers that notify the listener again.
     *
     * @param listener the listener to notify
     * @param action runs the work and notifies the listener it is given
     * @param failure builds the failure from an exception that the action throws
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
                LOGGER.warn("Exception thrown after the listener was notified", e);
                return;
            }
            try {
                once.onFailure(failure.apply(e));
            } catch (RuntimeException fromListener) {
                LOGGER.warn("Exception thrown after the listener was notified", fromListener);
            }
        }
    }
}

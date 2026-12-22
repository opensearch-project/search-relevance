/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.utils;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.junit.Before;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.core.action.ActionListener;
import org.opensearch.test.MockLogAppender;
import org.opensearch.test.OpenSearchTestCase;

/** Tests that an action's listener is notified at most once, and that a later exception is logged and dropped. */
public class NotifyOnceTests extends OpenSearchTestCase {

    @Mock
    private ActionListener<String> listener;

    private final IllegalArgumentException built = new IllegalArgumentException("built");

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
    }

    /** An exception thrown before the listener is notified reaches the failure builder and then the listener, once. */
    public void testAnExceptionBeforeTheListenerIsNotifiedIsReportedOnce() {
        IllegalStateException thrown = new IllegalStateException("action failed");
        List<RuntimeException> received = new ArrayList<>();

        NotifyOnce.run(listener, once -> { throw thrown; }, e -> {
            received.add(e);
            return built;
        });

        assertEquals(List.of(thrown), received);
        verify(listener, times(1)).onFailure(built);
        verify(listener, never()).onResponse(any());
    }

    /** An exception thrown after the listener was notified is logged and is not delivered. */
    public void testAnExceptionAfterTheListenerWasNotifiedIsLoggedAndDropped() throws Exception {
        try (MockLogAppender appender = MockLogAppender.createForLoggers(LogManager.getLogger(NotifyOnce.class))) {
            appender.addExpectation(
                new MockLogAppender.SeenEventExpectation(
                    "dropped",
                    NotifyOnce.class.getName(),
                    Level.WARN,
                    "Exception thrown after the listener was notified"
                )
            );
            NotifyOnce.run(listener, once -> {
                once.onResponse("done");
                throw new IllegalStateException("after the response");
            }, e -> built);
            appender.assertAllExpectationsMatched();
        }

        verify(listener).onResponse("done");
        verify(listener, never()).onFailure(any());
    }

    /** An exception the listener throws on the failure it is given is logged and dropped, and the listener is called once. */
    public void testAnExceptionFromTheListenerOnAFailureIsDropped() {
        doThrow(new IllegalStateException("listener failed")).when(listener).onFailure(any());

        NotifyOnce.run(listener, once -> { throw new IllegalStateException("action failed"); }, e -> built);
        NotifyOnce.run(listener, once -> once.onFailure(built), e -> built);

        verify(listener, times(2)).onFailure(built);
    }

    /** The listener is notified at most once. */
    public void testTheListenerIsNotifiedAtMostOnce() {
        NotifyOnce.run(listener, once -> {
            once.onResponse("first");
            once.onResponse("second");
            once.onFailure(built);
        }, e -> built);

        verify(listener).onResponse("first");
        verify(listener, never()).onResponse("second");
        verify(listener, never()).onFailure(any());
    }
}

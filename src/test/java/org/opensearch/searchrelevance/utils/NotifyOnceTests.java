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

import org.junit.Before;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.core.action.ActionListener;
import org.opensearch.test.OpenSearchTestCase;

/** Tests that an action's exception reaches its listener once, and that the listener's own exception is rethrown. */
public class NotifyOnceTests extends OpenSearchTestCase {

    @Mock
    private ActionListener<String> listener;

    private final IllegalArgumentException built = new IllegalArgumentException("built");

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
    }

    /** An exception thrown before the listener is notified reaches it as the built failure. */
    public void testAnExceptionBeforeTheListenerIsNotifiedIsReported() {
        NotifyOnce.run(listener, once -> { throw new IllegalStateException("action failed"); }, e -> built);

        verify(listener).onFailure(built);
    }

    /** An exception thrown after the listener was notified is rethrown, and the listener is not notified again. */
    public void testAnExceptionAfterTheListenerWasNotifiedIsRethrown() {
        IllegalStateException thrown = expectThrows(IllegalStateException.class, () -> NotifyOnce.run(listener, once -> {
            once.onResponse("done");
            throw new IllegalStateException("after the response");
        }, e -> built));

        assertEquals("after the response", thrown.getMessage());
        verify(listener).onResponse("done");
        verify(listener, never()).onFailure(any());
    }

    /** An exception the listener throws on a failure is rethrown, and the listener is called once. */
    public void testAnExceptionFromTheListenerIsRethrown() {
        doThrow(new IllegalStateException("listener failed")).when(listener).onFailure(any());

        expectThrows(IllegalStateException.class, () -> NotifyOnce.run(listener, once -> once.onFailure(built), e -> built));

        verify(listener, times(1)).onFailure(any());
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

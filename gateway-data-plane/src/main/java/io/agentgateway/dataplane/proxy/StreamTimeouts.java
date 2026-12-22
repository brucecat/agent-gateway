package io.agentgateway.dataplane.proxy;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.support.GatewayException;
import org.springframework.http.HttpStatus;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Applies a first-element timeout and a total-duration timeout to a streaming
 * body while preserving the upstream cancellation path. This bridge intentionally
 * buffers (SSE token frames are small) to keep the implementation independent of
 * the WebClient response lifecycle.
 */
public final class StreamTimeouts {

    private StreamTimeouts() {
    }

    public static Flux<org.springframework.core.io.buffer.DataBuffer> apply(
            Flux<org.springframework.core.io.buffer.DataBuffer> source, long firstTokenTimeoutMs,
            long overallTimeoutMs) {
        if (firstTokenTimeoutMs <= 0 && overallTimeoutMs <= 0) {
            return source;
        }
        return Flux.create(sink -> {
            AtomicBoolean firstSeen = new AtomicBoolean(false);
            AtomicBoolean terminated = new AtomicBoolean(false);
            AtomicReference<Disposable> sourceSubscription = new AtomicReference<>();
            AtomicReference<Disposable> overallTimer = new AtomicReference<>();
            AtomicReference<Disposable> firstTimer = new AtomicReference<>();

            if (overallTimeoutMs > 0) {
                overallTimer.set(Mono.delay(Duration.ofMillis(Math.max(1, overallTimeoutMs))).subscribe(ignored ->
                        fail(sink, terminated, sourceSubscription, firstTimer, overallTimer,
                                new GatewayException(HttpStatus.GATEWAY_TIMEOUT,
                                        GatewayErrorCodes.UPSTREAM_TIMEOUT,
                                        "Stream exceeded request timeout"))));
            }
            if (firstTokenTimeoutMs > 0) {
                firstTimer.set(Mono.delay(Duration.ofMillis(Math.max(1, firstTokenTimeoutMs))).subscribe(ignored -> {
                    if (firstSeen.compareAndSet(false, true)) {
                        fail(sink, terminated, sourceSubscription, firstTimer, overallTimer,
                                new GatewayException(HttpStatus.GATEWAY_TIMEOUT,
                                        GatewayErrorCodes.FIRST_TOKEN_TIMEOUT,
                                        "No first token within " + firstTokenTimeoutMs + "ms"));
                    }
                }));
            }

            Disposable subscription = source.subscribe(
                    data -> {
                        if (terminated.get()) {
                            return;
                        }
                        if (firstSeen.compareAndSet(false, true)) {
                            dispose(firstTimer);
                        }
                        sink.next(data);
                    },
                    error -> {
                        if (terminated.compareAndSet(false, true)) {
                            dispose(firstTimer);
                            dispose(overallTimer);
                            sink.error(error);
                        }
                    },
                    () -> {
                        if (terminated.compareAndSet(false, true)) {
                            dispose(firstTimer);
                            dispose(overallTimer);
                            sink.complete();
                        }
                    });
            sourceSubscription.set(subscription);
            if (terminated.get()) {
                subscription.dispose();
            }
            sink.onCancel(() -> {
                terminated.set(true);
                dispose(firstTimer);
                dispose(overallTimer);
                subscription.dispose();
            });
            sink.onDispose(() -> {
                terminated.set(true);
                dispose(firstTimer);
                dispose(overallTimer);
                subscription.dispose();
            });
        }, FluxSink.OverflowStrategy.BUFFER);
    }

    private static void fail(FluxSink<org.springframework.core.io.buffer.DataBuffer> sink, AtomicBoolean terminated,
                             AtomicReference<Disposable> sourceSubscription, AtomicReference<Disposable> firstTimer,
                             AtomicReference<Disposable> overallTimer, Throwable error) {
        if (terminated.compareAndSet(false, true)) {
            dispose(firstTimer);
            dispose(overallTimer);
            Disposable source = sourceSubscription.get();
            if (source != null) {
                source.dispose();
            }
            sink.error(error);
        }
    }

    private static void dispose(AtomicReference<Disposable> reference) {
        Disposable disposable = reference.getAndSet(null);
        if (disposable != null) {
            disposable.dispose();
        }
    }
}

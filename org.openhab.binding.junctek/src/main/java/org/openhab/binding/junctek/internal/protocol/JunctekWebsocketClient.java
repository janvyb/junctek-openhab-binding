/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.junctek.internal.protocol;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketConnect;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Maintains the WebSocket connection to a Junctek KM-F series device.
 *
 * The device runs a WebSocket server (RFC 6455): the client periodically sends a {@code :*} text
 * frame to request fresh measurements, which the device answers with separate {@code :A=},
 * {@code :B=} and {@code :C=} text frames. Handshake, framing and ping/pong are handled by the
 * injected Jetty {@link WebSocketClient} rather than by this class. When the connection drops, or
 * no message arrives within the configured message timeout (enforced via the session's idle
 * timeout), a reconnect is scheduled automatically until {@link #stop()} is called.
 *
 * All scheduling (reconnect, poll) runs on the {@link ScheduledExecutorService} passed to the
 * constructor. This class has no opinion on which pool that should be, but the caller should
 * <b>not</b> pass the shared "thingHandler" pool used by {@code BaseThingHandler.scheduler}: that
 * pool is shared by every Thing of every binding in the runtime and is fixed at a small number of
 * threads. Pass a dedicated pool instead, e.g. one obtained via
 * {@code ThreadPoolManager.getScheduledPool("junctek")}.
 *
 * This class does not own the lifecycle of the injected {@link WebSocketClient}: the caller is
 * responsible for starting it before use and stopping it after this client is no longer needed,
 * the same way it owns the {@link ScheduledExecutorService}.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
@WebSocket
public class JunctekWebsocketClient {

    private static final String POLL_REQUEST = ":*";

    private final Logger logger = LoggerFactory.getLogger(JunctekWebsocketClient.class);

    private final String hostname;
    private final int port;
    private final int reconnectIntervalSeconds;
    private final int messageTimeoutSeconds;
    private final int pollIntervalSeconds;
    private final WebSocketClient webSocketClient;
    private final ScheduledExecutorService scheduler;
    private final JunctekConnectionListener listener;

    private volatile boolean running;
    private @Nullable Session session;
    private @Nullable ScheduledFuture<?> reconnectFuture;
    private @Nullable ScheduledFuture<?> pollFuture;

    public JunctekWebsocketClient(String hostname, int port, int reconnectIntervalSeconds, int messageTimeoutSeconds,
            int pollIntervalSeconds, WebSocketClient webSocketClient, ScheduledExecutorService scheduler,
            JunctekConnectionListener listener) {
        this.hostname = hostname;
        this.port = port;
        this.reconnectIntervalSeconds = reconnectIntervalSeconds;
        this.messageTimeoutSeconds = messageTimeoutSeconds;
        this.pollIntervalSeconds = pollIntervalSeconds;
        this.webSocketClient = webSocketClient;
        this.scheduler = scheduler;
        this.listener = listener;
    }

    /**
     * Starts the client. The connection is established asynchronously.
     */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        connectAsync(0);
    }

    /**
     * Stops the client and closes the connection. The client cannot be restarted.
     */
    public synchronized void stop() {
        running = false;
        ScheduledFuture<?> future = reconnectFuture;
        if (future != null) {
            future.cancel(false);
            reconnectFuture = null;
        }
        closeSession();
    }

    /**
     * Sends a single WebSocket text frame to the device, e.g. the {@code :*} poll request.
     *
     * @return {@code true} if the frame was written, {@code false} if there is no open connection
     */
    public boolean send(String text) {
        Session currentSession = session;
        if (currentSession == null || !currentSession.isOpen()) {
            return false;
        }
        try {
            currentSession.getRemote().sendString(text);
            return true;
        } catch (IOException e) {
            logger.debug("Failed to send '{}': {}", text, e.getMessage());
            return false;
        }
    }

    private synchronized void connectAsync(long delaySeconds) {
        if (!running) {
            return;
        }
        reconnectFuture = scheduler.schedule(this::connect, delaySeconds, TimeUnit.SECONDS);
    }

    private void connect() {
        if (!running) {
            return;
        }
        try {
            webSocketClient.connect(this, new URI("ws://" + hostname + ":" + port + "/")).get();
        } catch (IOException | URISyntaxException | ExecutionException e) {
            onConnectFailed("Connection to " + hostname + ":" + port + " failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void sendPoll() {
        if (!send(POLL_REQUEST)) {
            logger.trace("Poll request not sent, no active connection");
        }
    }

    private synchronized void onConnectFailed(String reason) {
        if (!running) {
            return;
        }
        logger.debug("{}, reconnecting in {} seconds", reason, reconnectIntervalSeconds);
        listener.onDisconnected(reason);
        connectAsync(reconnectIntervalSeconds);
    }

    private synchronized void onConnectionDropped(String reason) {
        if (!running || session == null) {
            // already handled by a previous onClose/onError callback for the same drop
            // (Jetty may invoke both), or the client is stopping
            return;
        }
        logger.debug("{}, reconnecting in {} seconds", reason, reconnectIntervalSeconds);
        closeSession();
        listener.onDisconnected(reason);
        connectAsync(reconnectIntervalSeconds);
    }

    private synchronized void closeSession() {
        ScheduledFuture<?> poll = pollFuture;
        if (poll != null) {
            poll.cancel(false);
            pollFuture = null;
        }
        Session currentSession = session;
        if (currentSession != null) {
            currentSession.close();
            session = null;
        }
    }

    // WebSocket callbacks, invoked by the injected Jetty WebSocketClient

    @OnWebSocketConnect
    public synchronized void onConnect(Session newSession) {
        if (!running) {
            newSession.close();
            return;
        }
        // the device only replies to explicit polls, so the idle timeout is the only way to
        // detect a dead peer
        newSession.setIdleTimeout(messageTimeoutSeconds * 1_000L);
        session = newSession;
        pollFuture = scheduler.scheduleWithFixedDelay(this::sendPoll, 0, pollIntervalSeconds, TimeUnit.SECONDS);
        logger.debug("Connected to {}:{}", hostname, port);
        listener.onConnected();
    }

    @OnWebSocketMessage
    public void onMessage(String message) {
        listener.onLineReceived(message);
    }

    @OnWebSocketClose
    public void onClose(int statusCode, String reason) {
        onConnectionDropped("Connection closed: " + reason + " (status " + statusCode + ")");
    }

    @OnWebSocketError
    public void onError(Throwable cause) {
        onConnectionDropped("Connection error: " + cause.getMessage());
    }
}

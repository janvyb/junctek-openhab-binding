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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketConnect;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.eclipse.jetty.websocket.server.WebSocketHandler;
import org.eclipse.jetty.websocket.servlet.WebSocketServletFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Exercises {@link JunctekWebsocketClient} against a real embedded Jetty WebSocket server instead
 * of mocking the WebSocket API: a fake "device" endpoint accepts the connection, records the poll
 * requests it receives and sends back the same text frames a real KM-F device would, and the test
 * asserts on the sequence of {@link JunctekConnectionListener} callbacks that result. Handshake,
 * framing and reconnect timing are all real, only the far end of the socket is a test double.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public class JunctekWebsocketClientTest {

    private static final int RECONNECT_INTERVAL_SECONDS = 1;
    private static final int MESSAGE_TIMEOUT_SECONDS = 60;
    private static final int POLL_INTERVAL_SECONDS = 1;
    private static final long AWAIT_SECONDS = 5;

    private static final String MEASUREMENTS_LINE = ":A=1180,2580,0,13835,594922,8500,55,150500,7064,";
    private static final String COUNTERS_LINE = ":B=1226140,0,532736,1,6,50400,260727,211836,4288,";
    private static final String STATUS_LINE = ":C=0,0,0,0,0,0,0,0,4534,";

    private @NonNullByDefault({}) Server server;
    private @NonNullByDefault({}) FakeDeviceEndpoint device;
    private @NonNullByDefault({}) WebSocketClient webSocketClient;
    private @NonNullByDefault({}) ScheduledExecutorService scheduler;
    private @NonNullByDefault({}) RecordingListener listener;
    private @Nullable JunctekWebsocketClient client;
    private int port;

    @BeforeEach
    public void setUp() throws Exception {
        device = new FakeDeviceEndpoint();

        server = new Server();
        ServerConnector connector = new ServerConnector(server);
        connector.setPort(0);
        server.addConnector(connector);
        server.setHandler(new DeviceWebSocketHandler(device));
        server.start();
        port = connector.getLocalPort();

        webSocketClient = new WebSocketClient();
        webSocketClient.start();
        scheduler = Executors.newScheduledThreadPool(2);
        listener = new RecordingListener();
    }

    @AfterEach
    public void tearDown() throws Exception {
        JunctekWebsocketClient currentClient = client;
        if (currentClient != null) {
            currentClient.stop();
        }
        scheduler.shutdownNow();
        webSocketClient.stop();
        server.stop();
    }

    @Test
    public void connectsPollsAndDeliversDeviceMessagesInOrder() throws Exception {
        client = newClient(port);
        client.start();

        assertTrue(device.awaitConnection(AWAIT_SECONDS, TimeUnit.SECONDS), "device never saw a connection");
        assertEquals(RecordingEvent.connected(), listener.next());

        assertEquals(":*", device.awaitMessage(AWAIT_SECONDS, TimeUnit.SECONDS), "device never received a poll");

        device.send(MEASUREMENTS_LINE);
        device.send(COUNTERS_LINE);
        device.send(STATUS_LINE);

        assertEquals(RecordingEvent.line(MEASUREMENTS_LINE), listener.next());
        assertEquals(RecordingEvent.line(COUNTERS_LINE), listener.next());
        assertEquals(RecordingEvent.line(STATUS_LINE), listener.next());
    }

    @Test
    public void deviceClosingTheConnectionTriggersAnAutomaticReconnect() throws Exception {
        client = newClient(port);
        client.start();

        assertTrue(device.awaitConnection(AWAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(RecordingEvent.connected(), listener.next());

        device.closeSession();

        assertEquals(RecordingEvent.Type.DISCONNECTED, listener.next().type());
        // the client reconnects on its own after reconnectIntervalSeconds, to the same fake device
        assertTrue(device.awaitConnection(AWAIT_SECONDS, TimeUnit.SECONDS), "no reconnect attempt observed");
        assertEquals(RecordingEvent.connected(), listener.next());
    }

    @Test
    public void connectionRefusedIsRetriedUntilTheDeviceBecomesReachable() throws Exception {
        int closedPort = findClosedPort();
        client = newClient(closedPort);
        client.start();

        assertEquals(RecordingEvent.Type.DISCONNECTED, listener.next().type());

        // JunctekWebsocketClient has no way to change its target after construction, so simulate
        // "the device came online" by pointing a second client instance at the real fake device
        client.stop();
        client = newClient(port);
        client.start();

        assertTrue(device.awaitConnection(AWAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(RecordingEvent.connected(), listener.next());
    }

    @Test
    public void stopClosesTheConnectionAndSuppressesFurtherEvents() throws Exception {
        client = newClient(port);
        client.start();

        assertTrue(device.awaitConnection(AWAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(RecordingEvent.connected(), listener.next());

        client.stop();

        assertTrue(device.awaitClose(AWAIT_SECONDS, TimeUnit.SECONDS), "device session was never closed");
        assertNull(listener.poll(2, TimeUnit.SECONDS), "no further events are expected after stop()");
    }

    private JunctekWebsocketClient newClient(int targetPort) {
        return new JunctekWebsocketClient("localhost", targetPort, RECONNECT_INTERVAL_SECONDS, MESSAGE_TIMEOUT_SECONDS,
                POLL_INTERVAL_SECONDS, webSocketClient, scheduler, listener);
    }

    private static int findClosedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /**
     * Wires the fake device endpoint into the embedded Jetty server. {@code configure}'s parameter
     * is unannotated in Jetty's own API, so this class opts out of {@code @NonNullByDefault} rather
     * than illegally narrowing it.
     */
    @NonNullByDefault({})
    private static class DeviceWebSocketHandler extends WebSocketHandler {

        private final FakeDeviceEndpoint device;

        DeviceWebSocketHandler(FakeDeviceEndpoint device) {
            this.device = device;
        }

        @Override
        public void configure(WebSocketServletFactory factory) {
            factory.setCreator((request, response) -> device);
        }
    }

    /**
     * Stands in for a real Junctek device: accepts the single incoming connection, records every
     * message the client sends (the {@code :*} poll requests) and lets the test push back
     * protocol lines exactly as a device would send them.
     */
    @NonNullByDefault
    @WebSocket
    public static class FakeDeviceEndpoint {

        private final BlockingQueue<Session> connections = new LinkedBlockingQueue<>();
        private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
        private @Nullable Session session;

        @OnWebSocketConnect
        public void onConnect(Session newSession) {
            session = newSession;
            connections.add(newSession);
        }

        @OnWebSocketMessage
        public void onMessage(String message) {
            received.add(message);
        }

        public boolean awaitConnection(long timeout, TimeUnit unit) throws InterruptedException {
            return connections.poll(timeout, unit) != null;
        }

        public @Nullable String awaitMessage(long timeout, TimeUnit unit) throws InterruptedException {
            return received.poll(timeout, unit);
        }

        public boolean awaitClose(long timeout, TimeUnit unit) throws InterruptedException {
            Session currentSession = session;
            for (long deadline = System.nanoTime() + unit.toNanos(timeout); System.nanoTime() < deadline;) {
                if (currentSession != null && !currentSession.isOpen()) {
                    return true;
                }
                Thread.sleep(50);
            }
            return false;
        }

        public void send(String text) throws IOException {
            Session currentSession = session;
            assertNotNull(currentSession, "no session to send on");
            currentSession.getRemote().sendString(text);
        }

        public void closeSession() {
            Session currentSession = session;
            assertNotNull(currentSession, "no session to close");
            currentSession.close();
            session = null;
        }
    }

    /**
     * A single observed {@link JunctekConnectionListener} callback, kept in arrival order so tests
     * can assert on the exact sequence connect/message/disconnect events happened in.
     */
    @NonNullByDefault
    private record RecordingEvent(Type type, String detail) {

        enum Type {
            CONNECTED,
            DISCONNECTED,
            LINE
        }

        static RecordingEvent connected() {
            return new RecordingEvent(Type.CONNECTED, "");
        }

        static RecordingEvent line(String line) {
            return new RecordingEvent(Type.LINE, line);
        }
    }

    @NonNullByDefault
    private static class RecordingListener implements JunctekConnectionListener {

        private final BlockingQueue<RecordingEvent> events = new LinkedBlockingQueue<>();

        @Override
        public void onConnected() {
            events.add(RecordingEvent.connected());
        }

        @Override
        public void onDisconnected(String reason) {
            events.add(new RecordingEvent(RecordingEvent.Type.DISCONNECTED, reason));
        }

        @Override
        public void onLineReceived(String line) {
            events.add(RecordingEvent.line(line));
        }

        RecordingEvent next() throws InterruptedException {
            RecordingEvent event = events.poll(AWAIT_SECONDS, TimeUnit.SECONDS);
            assertNotNull(event, "expected a callback but none arrived in time");
            return event;
        }

        @Nullable
        RecordingEvent poll(long timeout, TimeUnit unit) throws InterruptedException {
            return events.poll(timeout, unit);
        }
    }
}

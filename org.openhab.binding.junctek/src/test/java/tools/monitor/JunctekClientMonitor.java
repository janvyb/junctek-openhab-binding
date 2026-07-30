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
package tools.monitor;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.openhab.binding.junctek.internal.protocol.JunctekConnectionListener;
import org.openhab.binding.junctek.internal.protocol.JunctekData;
import org.openhab.binding.junctek.internal.protocol.JunctekMessageParser;
import org.openhab.binding.junctek.internal.protocol.JunctekWebsocketClient;

/**
 * Connects to a real Junctek device using {@link JunctekWebsocketClient} and {@link JunctekMessageParser}
 * exactly as {@code JunctekHandler} does, and prints every received line plus its decoded fields to
 * the console. Useful for exercising and debugging the client/parser against a real device without
 * running a full openHAB instance.
 *
 * Run with: java JunctekClientMonitor.java &lt;host&gt; [port] [pollIntervalSeconds]
 *
 * @author Jan Vybiral - Initial contribution
 */
public class JunctekClientMonitor {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final int DEFAULT_PORT = 9988;
    private static final int DEFAULT_POLL_INTERVAL_SECONDS = 10;
    private static final int RECONNECT_INTERVAL_SECONDS = 10;
    private static final int MESSAGE_TIMEOUT_SECONDS = 60;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: java JunctekClientMonitor.java <host> [port] [pollIntervalSeconds]");
            System.exit(1);
            return;
        }
        String host = args[0];
        int port = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_PORT;
        int pollIntervalSeconds = args.length > 2 ? Integer.parseInt(args[2]) : DEFAULT_POLL_INTERVAL_SECONDS;

        JunctekMessageParser parser = new JunctekMessageParser();
        // a blocking read loop and periodic poll/reconnect run concurrently, so a single-thread
        // executor would deadlock the poll/reconnect scheduling behind the indefinite read
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

        WebSocketClient webSocketClient = new WebSocketClient();
        webSocketClient.start();

        JunctekWebsocketClient client = new JunctekWebsocketClient(host, port, RECONNECT_INTERVAL_SECONDS,
                MESSAGE_TIMEOUT_SECONDS, pollIntervalSeconds, webSocketClient, scheduler,
                new JunctekConnectionListener() {
                    @Override
                    public void onConnected() {
                        log("connected to " + host + ":" + port);
                    }

                    @Override
                    public void onDisconnected(String reason) {
                        log("disconnected: " + reason);
                    }

                    @Override
                    public void onLineReceived(String line) {
                        log(line);
                        parser.parse(line).ifPresentOrElse(data -> log("  " + describe(data)),
                                () -> log("  (not decoded)"));
                    }
                });

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            client.stop();
            scheduler.shutdownNow();
            try {
                webSocketClient.stop();
            } catch (Exception e) {
                // ignore, JVM is exiting anyway
            }
        }));

        log("connecting to " + host + ":" + port + " (poll every " + pollIntervalSeconds + "s, Ctrl+C to stop)");
        client.start();

        // keep the JVM alive; all real work happens on the scheduler/reader threads
        Thread.currentThread().join();
    }

    private static String describe(JunctekData data) {
        StringBuilder text = new StringBuilder();
        appendIfPresent(text, "voltage", data.voltage(), "V");
        appendIfPresent(text, "current", data.current(), "A");
        appendIfPresent(text, "power", data.power(), "W");
        appendIfPresent(text, "stateOfCharge", data.stateOfCharge(), "%");
        appendIfPresent(text, "remainingCapacity", data.remainingCapacity(), "Ah");
        appendIfPresent(text, "temperature", data.temperature(), "°C");
        if (data.charging() != null) {
            append(text, "direction", data.charging() ? "CHARGING" : "DISCHARGING");
        }
        if (data.remainingTimeSeconds() != null) {
            append(text, "remainingTime", formatDuration(data.remainingTimeSeconds()));
        }
        return text.isEmpty() ? "(no fields)" : text.toString();
    }

    private static void appendIfPresent(StringBuilder text, String name, Double value, String unit) {
        if (value != null) {
            append(text, name, String.format("%.3f %s", value, unit));
        }
    }

    private static void append(StringBuilder text, String name, String value) {
        if (!text.isEmpty()) {
            text.append("  ");
        }
        text.append(name).append('=').append(value);
    }

    private static String formatDuration(long totalSeconds) {
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        return hours + "h" + minutes + "m";
    }

    private static void log(String message) {
        System.out.println("[" + LocalTime.now().format(TIME_FORMAT) + "] " + message);
    }
}

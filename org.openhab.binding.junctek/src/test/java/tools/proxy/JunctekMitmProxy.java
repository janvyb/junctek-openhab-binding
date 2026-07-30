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
package tools.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Run with: java JunctekMitmProxy.java <targetHost> <targetPort>
 *
 * Listens on <targetPort>, waits for a single client connection, then connects
 * to <targetHost>:<targetPort> and relays traffic in both directions, logging
 * every chunk to the console before forwarding it.
 *
 * @author Jan Vybiral - Initial contribution
 */
public class JunctekMitmProxy {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("Usage: java JunctekMitmProxy.java <targetHost> <targetPort>");
            System.exit(1);
            return;
        }

        String targetHost = args[0];
        int targetPort = Integer.parseInt(args[1]);

        try (ServerSocket serverSocket = new ServerSocket(targetPort)) {
            System.out.println("Listening on port " + targetPort + ", waiting for client connection...");

            try (Socket clientSocket = serverSocket.accept()) {
                System.out.println("Client connected: " + clientSocket.getRemoteSocketAddress());

                try (Socket targetSocket = new Socket(targetHost, targetPort)) {
                    System.out.println("Connected to target " + targetHost + ":" + targetPort);

                    Thread clientToTarget = new Thread(() -> relay(clientSocket, targetSocket, "C->S"));
                    Thread targetToClient = new Thread(() -> relay(targetSocket, clientSocket, "S->C"));

                    clientToTarget.start();
                    targetToClient.start();

                    clientToTarget.join();
                    targetToClient.join();
                }
            }
        }

        System.out.println("Connection closed, exiting.");
    }

    private static void relay(Socket from, Socket to, String direction) {
        byte[] buffer = new byte[4096];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int read;
            while ((read = in.read(buffer)) != -1) {
                log(direction, buffer, read);
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException e) {
            System.out.println(direction + " relay stopped: " + e.getMessage());
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private static void log(String direction, byte[] data, int length) {
        String timestamp = LocalTime.now().format(TIME_FORMAT);
        System.out
                .println("[" + timestamp + "] " + direction + " (" + length + " bytes): " + toPrintable(data, length));
    }

    private static String toPrintable(byte[] data, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xFF;
            if (b >= 0x20 && b < 0x7F) {
                sb.append((char) b);
            } else if (b == '\n') {
                sb.append("\\n");
            } else if (b == '\r') {
                sb.append("\\r");
            } else {
                sb.append(String.format("\\x%02X", b));
            }
        }
        return sb.toString();
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing during shutdown, nothing to act on
        }
    }
}

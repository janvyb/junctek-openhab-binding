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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Callback interface used by {@link JunctekWebsocketClient} to report connection state changes
 * and received protocol lines.
 *
 * All callbacks are invoked from the injected Jetty WebSocket client's I/O threads.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public interface JunctekConnectionListener {

    /**
     * The WebSocket connection to the device has been established.
     */
    void onConnected();

    /**
     * The connection has been lost or could not be established. The client schedules
     * a reconnect on its own; this callback is for status reporting only.
     *
     * @param reason human readable description of the cause
     */
    void onDisconnected(String reason);

    /**
     * The payload of a single WebSocket text frame has been received from the device.
     *
     * @param line the protocol message, e.g. {@code :A=4810,567,0,421,...}
     */
    void onLineReceived(String line);
}

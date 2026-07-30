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
package org.openhab.binding.junctek.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The {@link JunctekConfiguration} class contains fields mapping thing configuration parameters.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public class JunctekConfiguration {

    /**
     * Hostname or IP address of the device.
     */
    public String hostname = "";

    /**
     * TCP port the device's WebSocket endpoint listens on.
     */
    public int port = 8899;

    /**
     * Delay in seconds before a lost connection is re-established.
     */
    public int reconnectInterval = 10;

    /**
     * Seconds between requests for fresh measurements from the device.
     */
    public int pollInterval = 10;

    /**
     * Seconds without any received message after which the connection is considered dead
     * and is re-established.
     */
    public int messageTimeout = 60;
}

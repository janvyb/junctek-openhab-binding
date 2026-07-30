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
import org.openhab.core.thing.ThingTypeUID;

/**
 * The {@link JunctekBindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public class JunctekBindingConstants {

    private static final String BINDING_ID = "junctek";

    // List of all Thing Type UIDs
    public static final ThingTypeUID THING_TYPE_BATTERY_MONITOR = new ThingTypeUID(BINDING_ID, "battery-monitor");

    // List of all Channel ids
    public static final String CHANNEL_VOLTAGE = "voltage";
    public static final String CHANNEL_CURRENT = "current";
    public static final String CHANNEL_POWER = "power";
    public static final String CHANNEL_STATE_OF_CHARGE = "state-of-charge";
    public static final String CHANNEL_REMAINING_CAPACITY = "remaining-capacity";
    public static final String CHANNEL_TEMPERATURE = "temperature";
    public static final String CHANNEL_DIRECTION = "direction";
    public static final String CHANNEL_REMAINING_TIME = "remaining-time";
}

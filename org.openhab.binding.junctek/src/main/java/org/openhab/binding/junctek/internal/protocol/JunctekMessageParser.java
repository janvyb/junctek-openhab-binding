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

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Parses the text based messages sent by Junctek KM-F series coulomb meters as WebSocket text
 * frames, in response to a {@code :*} poll request (see {@link JunctekWebsocketClient}).
 *
 * Each poll is answered with three separate messages of the form {@code :<type>=<value>,<value>,...,}
 * for example:
 *
 * <pre>
 * :A=1180,2580,0,13835,594922,8500,55,150500,7064,
 * :B=1226140,0,532736,1,6,50400,260727,211836,4288,
 * :C=0,0,0,0,0,0,0,0,4534,
 * </pre>
 *
 * The {@code :A=} message carries the live electrical measurements, cross-checked against the
 * vendor app's own display and against an independent implementation
 * (github.com/bootuz-dinamon/ha-addon-km140f, for a raw-TCP firmware variant of the same device
 * family): field 0 is voltage (&divide;100), field 1 is the current magnitude (&divide;1000),
 * field 2 is the charging direction ({@code 0} = discharging, {@code 1} = charging), field 3 is
 * the estimated remaining time in minutes, field 4 is the remaining capacity in Ah (&divide;1000)
 * and field 5 is the configured battery capacity in Ah (&divide;10). Power and state of charge are
 * not separate fields; both this parser and the independent implementation above derive them the
 * same way: power = voltage &times; current, state of charge = remaining capacity &divide;
 * configured capacity &times; 100. Current and power are negated while discharging, per
 * {@link JunctekData}'s sign convention. Field 6 is the display brightness setting and field 7 is
 * a constant, likely a serial/model id; neither is exposed as a channel. Field 8 is live but
 * doesn't correlate with any of the above and is not decoded.
 *
 * The {@code :C=} message appears to carry alarm/status flags and has not been mapped yet.
 *
 * The {@code :B=} message carries counters; fields 6 and 7 are the device's own clock (date
 * {@code YYMMDD} and time {@code HHMMSS}). An earlier version of this parser also decoded the
 * last field as the estimated remaining time in seconds, but a side-by-side capture against the
 * vendor app showed that value (e.g. {@code 4288} above, i.e. 71 minutes) does not match the
 * app's displayed estimate at all (230h35m in the same capture) - the real remaining-time field
 * is {@code :A=} field 3. The rest of {@code :B=} is not decoded.
 *
 * TODO: {@code :C=} and the remaining {@code :B=} fields still need to be verified against a
 * real device. See the project README for the protocol notes collected so far.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public class JunctekMessageParser {

    private static final String MEASUREMENTS_PREFIX = ":A=";
    private static final String COUNTERS_PREFIX = ":B=";
    private static final String STATUS_PREFIX = ":C=";

    private static final int MEASUREMENTS_VOLTAGE_INDEX = 0;
    private static final int MEASUREMENTS_CURRENT_INDEX = 1;
    private static final int MEASUREMENTS_DIRECTION_INDEX = 2;
    private static final String DIRECTION_CHARGING = "1";
    private static final int MEASUREMENTS_REMAINING_TIME_MINUTES_INDEX = 3;
    private static final int MEASUREMENTS_REMAINING_CAPACITY_INDEX = 4;
    private static final int MEASUREMENTS_CAPACITY_SETTING_INDEX = 5;
    private static final int MEASUREMENTS_MIN_FIELD_COUNT = 6;

    private static final double VOLTAGE_SCALE = 100.0;
    private static final double CURRENT_SCALE = 1000.0;
    private static final double CAPACITY_SCALE = 1000.0;
    private static final double CAPACITY_SETTING_SCALE = 10.0;
    private static final long SECONDS_PER_MINUTE = 60;

    private final Logger logger = LoggerFactory.getLogger(JunctekMessageParser.class);

    /**
     * Parses a single protocol message into measurements.
     *
     * @param line the raw message as received from the device, without line terminators
     * @return the decoded measurements, or an empty {@link Optional} if the message does not
     *         contain any (unknown message type, corrupted message, or status-only message)
     */
    public Optional<JunctekData> parse(String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }

        if (trimmed.startsWith(MEASUREMENTS_PREFIX)) {
            return parseMeasurements(splitFields(trimmed.substring(MEASUREMENTS_PREFIX.length())));
        }
        if (trimmed.startsWith(COUNTERS_PREFIX)) {
            return parseCounters(splitFields(trimmed.substring(COUNTERS_PREFIX.length())));
        }
        if (trimmed.startsWith(STATUS_PREFIX)) {
            return parseStatus(splitFields(trimmed.substring(STATUS_PREFIX.length())));
        }

        logger.trace("Ignoring unrecognized line: {}", trimmed);
        return Optional.empty();
    }

    /**
     * Decodes the fields of an {@code :A=} measurements line. See the class javadoc for the
     * field layout and how it was verified against the vendor app.
     */
    private Optional<JunctekData> parseMeasurements(String[] fields) {
        if (fields.length < MEASUREMENTS_MIN_FIELD_COUNT) {
            logger.trace("Measurements line has unexpected field count: {}", fields.length);
            return Optional.empty();
        }
        try {
            double voltage = Long.parseLong(fields[MEASUREMENTS_VOLTAGE_INDEX]) / VOLTAGE_SCALE;
            double currentMagnitude = Long.parseLong(fields[MEASUREMENTS_CURRENT_INDEX]) / CURRENT_SCALE;
            boolean charging = DIRECTION_CHARGING.equals(fields[MEASUREMENTS_DIRECTION_INDEX]);
            double current = charging ? currentMagnitude : -currentMagnitude;
            double power = voltage * current;
            double remainingCapacity = Long.parseLong(fields[MEASUREMENTS_REMAINING_CAPACITY_INDEX]) / CAPACITY_SCALE;
            double capacitySetting = Long.parseLong(fields[MEASUREMENTS_CAPACITY_SETTING_INDEX])
                    / CAPACITY_SETTING_SCALE;
            Double stateOfCharge = capacitySetting > 0 ? (remainingCapacity / capacitySetting) * 100 : null;
            long remainingTimeSeconds = Long.parseLong(fields[MEASUREMENTS_REMAINING_TIME_MINUTES_INDEX])
                    * SECONDS_PER_MINUTE;
            return Optional.of(new JunctekData(voltage, current, power, stateOfCharge, remainingCapacity, null,
                    charging, remainingTimeSeconds));
        } catch (NumberFormatException e) {
            logger.trace("Failed to parse measurements line: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Decodes the fields of a {@code :B=} counters line. Not currently mapped to any channel;
     * see the class javadoc for what's been ruled out so far.
     */
    private Optional<JunctekData> parseCounters(String[] fields) {
        logger.trace("Counters line not decoded ({} fields)", fields.length);
        return Optional.empty();
    }

    /**
     * Decodes the fields of a {@code :C=} status line.
     */
    private Optional<JunctekData> parseStatus(String[] fields) {
        // TODO: Implement once the field layout is verified against a real device.
        logger.trace("Status line not decoded yet ({} fields)", fields.length);
        return Optional.empty();
    }

    private String[] splitFields(String payload) {
        // lines end with a trailing comma, which String.split silently drops
        return payload.split(",");
    }
}

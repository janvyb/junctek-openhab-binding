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
import org.eclipse.jdt.annotation.Nullable;

/**
 * A single set of measurements decoded from one message of the device.
 *
 * All values are optional because a message may only carry a subset of the measurements
 * (e.g. the {@code :A=} line carries electrical values while the {@code :C=} line carries
 * status information). Fields that were not present in the parsed message are {@code null}
 * and the corresponding channels are left untouched.
 *
 * @param voltage battery voltage in volts
 * @param current current in amperes, positive while charging, negative while discharging
 * @param power power in watts
 * @param stateOfCharge state of charge in percent (0-100)
 * @param remainingCapacity remaining capacity in ampere-hours
 * @param temperature temperature in degrees Celsius
 * @param charging {@code true} while the battery is being charged, {@code false} while discharging
 * @param remainingTimeSeconds estimated time in seconds until the battery is full (charging)
 *            or empty (discharging)
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public record JunctekData(@Nullable Double voltage, @Nullable Double current, @Nullable Double power,
        @Nullable Double stateOfCharge, @Nullable Double remainingCapacity, @Nullable Double temperature,
        @Nullable Boolean charging, @Nullable Long remainingTimeSeconds) {
}

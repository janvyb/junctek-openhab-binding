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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link JunctekMessageParser}.
 *
 * The measurements sample line below was captured with a MITM proxy from a real KM105F while a
 * ~30W DC load was attached, side-by-side with a screenshot of the vendor app showing
 * 11.80V / 2.58A / 30.444W / 594.924 Ah remaining / 850.0 Ah capacity / 230h35m estimated / 69%
 * state of charge - see the protocol notes in the README for how each field was matched.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public class JunctekMessageParserTest {

    private static final String SAMPLE_MEASUREMENTS_LINE = ":A=1180,2580,0,13835,594922,8500,55,150500,7064,";
    private static final String SAMPLE_COUNTERS_LINE = ":B=1226140,0,532736,1,6,50400,260727,211836,4288,";
    private static final String SAMPLE_STATUS_LINE = ":C=0,0,0,0,0,0,0,0,4534,";

    private static final double DELTA = 0.001;

    private final JunctekMessageParser parser = new JunctekMessageParser();

    @Test
    public void measurementsLineDecodesElectricalValues() {
        // field 2 (direction) is "0" in this capture, i.e. discharging, so current/power are negative
        JunctekData data = parser.parse(SAMPLE_MEASUREMENTS_LINE).orElseThrow();

        assertEquals(11.80, data.voltage(), DELTA);
        assertEquals(-2.58, data.current(), DELTA);
        assertEquals(-30.444, data.power(), DELTA);
        assertEquals(594.922, data.remainingCapacity(), DELTA);
        assertEquals(69.991, data.stateOfCharge(), DELTA);
        assertEquals(830_100L, data.remainingTimeSeconds());
        assertEquals(Boolean.FALSE, data.charging());
        assertNull(data.temperature());
    }

    @Test
    public void measurementsLineWithChargingDirectionDecodesPositiveCurrent() {
        JunctekData data = parser.parse(":A=1180,2580,1,13835,594922,8500,55,150500,7064,").orElseThrow();

        assertEquals(2.58, data.current(), DELTA);
        assertEquals(30.444, data.power(), DELTA);
        assertEquals(Boolean.TRUE, data.charging());
    }

    @Test
    public void measurementsLineWithTooFewFieldsIsIgnored() {
        assertTrue(parser.parse(":A=1,2,3,").isEmpty());
    }

    @Test
    public void counterLineIsNotDecodedYet() {
        // :B= is not mapped to any channel - see the class javadoc for what's been ruled out
        assertTrue(parser.parse(SAMPLE_COUNTERS_LINE).isEmpty());
    }

    @Test
    public void statusLineIsNotDecodedYet() {
        // TODO: assert decoded values once the parser is implemented
        assertTrue(parser.parse(SAMPLE_STATUS_LINE).isEmpty());
    }

    @Test
    public void emptyLineIsIgnored() {
        assertTrue(parser.parse("").isEmpty());
        assertTrue(parser.parse("   ").isEmpty());
    }

    @Test
    public void unknownLineIsIgnored() {
        assertTrue(parser.parse(":X=1,2,3,").isEmpty());
        assertTrue(parser.parse("garbage").isEmpty());
    }
}

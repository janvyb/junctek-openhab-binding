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

import static org.openhab.binding.junctek.internal.JunctekBindingConstants.*;

import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.openhab.binding.junctek.internal.protocol.JunctekConnectionListener;
import org.openhab.binding.junctek.internal.protocol.JunctekData;
import org.openhab.binding.junctek.internal.protocol.JunctekMessageParser;
import org.openhab.binding.junctek.internal.protocol.JunctekWebsocketClient;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.io.net.http.WebSocketFactory;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.util.ThingWebClientUtil;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link JunctekHandler} maintains the connection to a Junctek battery monitor
 * and publishes the measurements it streams to the thing channels.
 *
 * @author Jan Vybiral - Initial contribution
 */
@NonNullByDefault
public class JunctekHandler extends BaseThingHandler implements JunctekConnectionListener {

    /**
     * {@link JunctekWebsocketClient} schedules its reconnect/poll tasks here rather than on the
     * "thingHandler" pool backing {@link #scheduler}: that pool is shared by every Thing of every
     * binding in the runtime and is fixed at a small number of threads, so this binding gets its
     * own dedicated pool instead of risking starving unrelated scheduled work.
     */
    private static final ScheduledExecutorService CLIENT_SCHEDULER = ThreadPoolManager.getScheduledPool("junctek");
    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final Logger logger = LoggerFactory.getLogger(JunctekHandler.class);
    private final JunctekMessageParser parser = new JunctekMessageParser();
    private final WebSocketFactory webSocketFactory;

    private @Nullable WebSocketClient webSocketClient;
    private @Nullable JunctekWebsocketClient client;

    public JunctekHandler(Thing thing, WebSocketFactory webSocketFactory) {
        super(thing);
        this.webSocketFactory = webSocketFactory;
    }

    @Override
    public void initialize() {
        JunctekConfiguration config = getConfigAs(JunctekConfiguration.class);

        if (config.hostname.isBlank()) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, "Hostname is not set");
            return;
        }

        updateStatus(ThingStatus.UNKNOWN);

        String consumerName = ThingWebClientUtil.buildWebClientConsumerName(thing.getUID(), null);
        WebSocketClient newWebSocketClient = webSocketFactory.createWebSocketClient(consumerName);
        newWebSocketClient.setConnectTimeout(CONNECT_TIMEOUT_MS);
        try {
            newWebSocketClient.start();
        } catch (Exception e) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                    "Failed to start WebSocket client: " + e.getMessage());
            return;
        }
        webSocketClient = newWebSocketClient;

        JunctekWebsocketClient newClient = new JunctekWebsocketClient(config.hostname, config.port,
                config.reconnectInterval, config.messageTimeout, config.pollInterval, newWebSocketClient,
                CLIENT_SCHEDULER, this);
        client = newClient;
        newClient.start();
    }

    @Override
    public void dispose() {
        JunctekWebsocketClient currentClient = client;
        if (currentClient != null) {
            currentClient.stop();
            client = null;
        }
        WebSocketClient currentWebSocketClient = webSocketClient;
        if (currentWebSocketClient != null) {
            try {
                currentWebSocketClient.stop();
            } catch (Exception e) {
                logger.debug("Failed to stop WebSocket client: {}", e.getMessage());
            }
            webSocketClient = null;
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            // The device streams its measurements continuously, so there is nothing to
            // actively refresh; the next message updates all channels anyway.
            return;
        }
        logger.debug("Channel {} does not accept commands, ignoring {}", channelUID, command);
    }

    // JunctekConnectionListener callbacks

    @Override
    public void onConnected() {
        updateStatus(ThingStatus.ONLINE);
    }

    @Override
    public void onDisconnected(String reason) {
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, reason);
    }

    @Override
    public void onLineReceived(String line) {
        logger.trace("Received line: {}", line);
        parser.parse(line).ifPresent(this::publishData);
    }

    private void publishData(JunctekData data) {
        Double voltage = data.voltage();
        if (voltage != null) {
            updateState(CHANNEL_VOLTAGE, new QuantityType<>(voltage, Units.VOLT));
        }
        Double current = data.current();
        if (current != null) {
            updateState(CHANNEL_CURRENT, new QuantityType<>(current, Units.AMPERE));
        }
        Double power = data.power();
        if (power != null) {
            updateState(CHANNEL_POWER, new QuantityType<>(power, Units.WATT));
        }
        Double stateOfCharge = data.stateOfCharge();
        if (stateOfCharge != null) {
            updateState(CHANNEL_STATE_OF_CHARGE, new QuantityType<>(stateOfCharge, Units.PERCENT));
        }
        Double remainingCapacity = data.remainingCapacity();
        if (remainingCapacity != null) {
            updateState(CHANNEL_REMAINING_CAPACITY, new QuantityType<>(remainingCapacity, Units.AMPERE_HOUR));
        }
        Double temperature = data.temperature();
        if (temperature != null) {
            updateState(CHANNEL_TEMPERATURE, new QuantityType<>(temperature, SIUnits.CELSIUS));
        }
        Boolean charging = data.charging();
        if (charging != null) {
            updateState(CHANNEL_DIRECTION, new StringType(charging ? "CHARGING" : "DISCHARGING"));
        }
        Long remainingTimeSeconds = data.remainingTimeSeconds();
        if (remainingTimeSeconds != null) {
            updateState(CHANNEL_REMAINING_TIME, new QuantityType<>(remainingTimeSeconds, Units.SECOND));
        }
    }
}

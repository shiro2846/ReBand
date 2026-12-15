package com.mydomain.bandhub.sdk;

import android.os.Bundle;

/**
 * Callback interface for receiving asynchronous events from BandHubService.
 */
oneway interface IHubEventListener {
    /**
     * Called when streaming sensor data arrives from the Band.
     * @param sensorType Integer ID matching BandSensor (e.g., HeartRate, Pedometer, Calories, Contact)
     * @param data Bundle containing normalized sensor readings
     */
    void onSensorData(int sensorType, in Bundle data);

    /**
     * Reserved for compatibility. Interactive wrist prompts are unavailable.
     */
    void onInteractionResult(String interactionId, String choice);

    /**
     * Called when a custom or built-in tile is opened on the Band.
     * @param tileUuid Tile UUID string
     */
    void onTileOpened(String tileUuid);

    /**
     * Called when a custom or built-in tile is closed on the Band.
     * @param tileUuid Tile UUID string
     */
    void onTileClosed(String tileUuid);

    /**
     * Called when an interactive button on a tile page is pressed by the user.
     * @param tileUuid Tile UUID string
     * @param pageUuid Page UUID string
     * @param elementId Button element ID that was pressed
     */
    void onTileButtonPressed(String tileUuid, String pageUuid, int elementId);

    /**
     * Called when the Band connection state changes.
     * @param isConnected True if connected and ready, false if disconnected
     */
    void onBandConnectionChanged(boolean isConnected);
}

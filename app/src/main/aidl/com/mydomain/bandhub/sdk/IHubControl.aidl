package com.mydomain.bandhub.sdk;

import com.mydomain.bandhub.sdk.IHubEventListener;

/**
 * Primary control interface exposed by BandHubService for external apps.
 */
interface IHubControl {
    /** IllegalStateException message prefix when a started tile write has an unknown outcome. */
    const String ERROR_TILE_OUTCOME_UNKNOWN = "TILE_OUTCOME_UNKNOWN";

    /**
     * Register a listener for sensor telemetry and interaction callbacks.
     */
    void registerListener(IHubEventListener listener);

    /**
     * Unregister a previously registered listener.
     */
    void unregisterListener(IHubEventListener listener);

    /**
     * Request a supported sensor after registering a listener. Readings use the requested sensor ID.
     * Returns false when the sensor is unsupported or the Band is not ready.
     */
    boolean startSensorStream(int sensorType);

    /**
     * Release this app's request without stopping other consumers.
     */
    boolean stopSensorStream(int sensorType);

    /** Reserved for compatibility. Throws UnsupportedOperationException. */
    String showPrompt(String title, in String[] options);

    /** Reserved for compatibility. Throws UnsupportedOperationException. */
    void resolveInteraction(String interactionId, String result);

    /**
     * Check if a Microsoft Band is currently connected and ready.
     */
    boolean isBandConnected();

    /**
     * Get the current battery percentage (0-100) or -1 if unknown / disconnected.
     */
    int getBatteryPercentage();

    /**
     * Get the active firmware version string, or empty string if disconnected.
     */
    String getFirmwareVersion();

    /**
     * Get the active hardware version string (e.g. "20" for Band 2, "10" for Band 1).
     */
    String getHardwareVersion();

    /**
     * Display a modal dialog popup on the Band screen.
     * @param title Title header text
     * @param body Body message text
     */
    void showDialog(String title, String body);

    /**
     * Send a notification message to the calling app's tile (or generic tile).
     * @param tileUuid Target tile UUID (or null / empty string for generic notification)
     * @param title Message title
     * @param body Message body
     * @param withDialog If true, shows an immediate modal dialog on the wrist
     */
    void sendMessage(String tileUuid, String title, String body, boolean withDialog);

    /**
     * Trigger a predefined haptic vibration pattern on the Band.
     * @param vibrationPatternId ID matching BandVibration.Pattern (e.g. 7 for ToastTextMessage)
     */
    void vibrate(int vibrationPatternId);

    /**
     * Check if a custom or built-in tile with the given UUID is installed on the Start Strip.
     * @param tileUuid Tile UUID string
     */
    boolean isTileInstalled(String tileUuid);

    /**
     * Get the remaining tile capacity on the Start Strip.
     */
    int getRemainingTileCapacity();

    /**
     * Remove a custom tile owned by the calling app from the Band.
     * Queued removals expire after ten seconds. A started removal with an unknown outcome reports
     * ERROR_TILE_OUTCOME_UNKNOWN instead of false.
     * @param tileUuid Tile UUID string
     */
    boolean removeTile(String tileUuid);

    /**
     * Update text contents of a page layout element on a custom tile owned by the calling app.
     * @param tileUuid Tile UUID string
     * @param pageUuid Page UUID string
     * @param elementId ID of the TextBlock or WrappedTextBlock element
     * @param text New text content to display
     */
    boolean setPageText(String tileUuid, String pageUuid, int elementId, String text);

    /**
     * Install a custom dynamic tile with pre-quantized 4-bit alpha RLE icons and binary .lblob layout.
     * An existing tile can be updated only by its owning app.
     * @param tileUuid Tile UUID string
     * @param name Display name for the tile
     * @param layoutBlob Precompiled binary .lblob layout
     * @param rleIcons Flat concatenated icon bytes, each padded to 1024 bytes (BandTileInstaller.ICON_SLOT_SIZE)
     */
    boolean installCustomTileWithIcons(String tileUuid, String name, in byte[] layoutBlob, in byte[] rleIcons);

    /**
     * Update the registered RLE icon slots for an existing dynamic tile owned by the calling app.
     * Used to stream or update 2D sprite color layers in-place without touching the Start Strip.
     * @param tileUuid Tile UUID string
     * @param rleIcons Flat concatenated icon bytes, each padded to 1024 bytes (BandTileInstaller.ICON_SLOT_SIZE)
     */
    boolean setTileIcons(String tileUuid, in byte[] rleIcons);

    /**
     * Upload or update a binary .lblob page layout for a dynamic tile owned by the calling app.
     * @param tileUuid Tile UUID string
     * @param layoutIndex Layout slot index (0..4)
     * @param layoutBlob Precompiled binary .lblob layout
     */
    boolean setTileLayout(String tileUuid, int layoutIndex, in byte[] layoutBlob);

    /**
     * Send a supported SetPages or tile/page clear packet for a tile owned by the calling app.
     * @param commandPacketWithPayload Full serialized command packet + payload bytes
     */
    boolean sendRawTileCommand(in byte[] commandPacketWithPayload);

    /**
     * Get the estimated score (0-100) from the connected Band's latest verified sleep session,
     * or -1 if unavailable.
     */
    int getLatestSleepScore();
}

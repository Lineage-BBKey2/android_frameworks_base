/* SPDX-License-Identifier: Apache-2.0 */
package android.media;

import android.os.SystemProperties;

/**
 * Maps a local call slider to the configured call levels while AudioService
 * retains its expanded Bluetooth-compatible range. Does not change audio policy.
 *
 * @hide
 */
public final class CallVolumeSliderRange {
    public final int frameworkMin;
    public final int frameworkMax;
    public final int displayMin;
    public final int displayMax;
    private final int mDevices;
    private final int mConfiguredMax;

    private CallVolumeSliderRange(int frameworkMin, int frameworkMax,
            int displayMin, int displayMax, int devices, int configuredMax) {
        this.frameworkMin = frameworkMin;
        this.frameworkMax = frameworkMax;
        this.displayMin = displayMin;
        this.displayMax = displayMax;
        mDevices = devices;
        mConfiguredMax = configuredMax;
    }

    public static CallVolumeSliderRange identity(int min, int max) {
        return new CallVolumeSliderRange(min, max, min, max, 0, -1);
    }

    public static CallVolumeSliderRange forStream(AudioManager audio, int stream) {
        final int min = audio.getStreamMinVolumeInt(stream);
        final int max = audio.getStreamMaxVolume(stream);
        if (stream != AudioManager.STREAM_VOICE_CALL) return identity(min, max);

        // AudioService uses this property to initialize MAX_STREAM_VOLUME for
        // VOICE_CALL before expanding the public range for SCO. Query the route
        // through AudioService too, avoiding per-process native strategy caches.
        final int configuredMax = SystemProperties.getInt("ro.config.vc_call_vol_steps", -1);
        final int devices = audio.getDevicesForStream(stream);
        final int localDevices = AudioManager.DEVICE_OUT_EARPIECE
                | AudioManager.DEVICE_OUT_SPEAKER
                | AudioManager.DEVICE_OUT_WIRED_HEADSET
                | AudioManager.DEVICE_OUT_WIRED_HEADPHONE
                | AudioManager.DEVICE_OUT_USB_HEADSET;
        final boolean localOnly = devices != 0 && (devices & ~localDevices) == 0;
        final int displayMax = localOnly && min > 0 && configuredMax > min
                && configuredMax < max ? configuredMax : max;
        return new CallVolumeSliderRange(min, max, min, displayMax, devices, configuredMax);
    }

    public int toDisplay(int level) {
        return rescale(level, frameworkMin, frameworkMax, displayMin, displayMax);
    }

    public int toFramework(int level) {
        return rescale(level, displayMin, displayMax, frameworkMin, frameworkMax);
    }

    public boolean sameBounds(CallVolumeSliderRange other) {
        return other != null && frameworkMin == other.frameworkMin
                && frameworkMax == other.frameworkMax && displayMin == other.displayMin
                && displayMax == other.displayMax;
    }

    private static int rescale(int level, int fromMin, int fromMax, int toMin, int toMax) {
        if (fromMin == toMin && fromMax == toMax) return level;
        if (fromMax <= fromMin || toMax <= toMin) return level;
        final int clamped = Math.max(fromMin, Math.min(fromMax, level));
        return toMin + Math.round((clamped - fromMin)
                * (float) (toMax - toMin) / (fromMax - fromMin));
    }

    @Override
    public String toString() {
        return "framework=" + frameworkMin + ".." + frameworkMax
                + " slider=" + displayMin + ".." + displayMax
                + " configuredMax=" + mConfiguredMax + " devices=0x"
                + Integer.toHexString(mDevices);
    }
}

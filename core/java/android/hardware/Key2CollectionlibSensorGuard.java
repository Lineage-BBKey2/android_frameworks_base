/*
 * SPDX-License-Identifier: Apache-2.0
 */

package android.hardware;

import android.app.ActivityThread;
import android.content.Context;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.android.internal.R;

/**
 * Opt-in filter for high-rate Google Play services location accelerometer requests.
 * @hide
 */
public final class Key2CollectionlibSensorGuard {
    public static final String SETTING = "key2_gms_collectionlib_guard";

    private static final String TAG = "Key2SensorGuard";
    private static final String GOOGLE_PLAY_SERVICES = "com.google.android.gms";
    private static final String COLLECTIONLIB = "com.google.android.location.collectionlib.";
    private static final int PERIOD_50_HZ_US = 20_000;

    private Key2CollectionlibSensorGuard() {}

    /** Returns whether the product supports an owner-user sensor guard. */
    public static boolean isSupported(Context context) {
        return UserHandle.myUserId() == UserHandle.USER_SYSTEM
                && context.getResources().getBoolean(
                        R.bool.config_enableKey2CollectionlibSensorGuard);
    }

    static String getListenerName(SensorEventListener listener) {
        Class<?> listenerClass = listener.getClass();
        Class<?> enclosingClass = listenerClass.getEnclosingClass();
        return (enclosingClass != null ? enclosingClass : listenerClass).getName();
    }

    static boolean shouldBlock(Context context, SensorEventListener listener, Sensor sensor,
            int delayUs) {
        if (sensor.getType() != Sensor.TYPE_ACCELEROMETER
                || delayUs > PERIOD_50_HZ_US
                || !GOOGLE_PLAY_SERVICES.equals(ActivityThread.currentPackageName())) {
            return false;
        }

        // Match the same listener names that appear in SensorService's registration history.
        String listenerName = getListenerName(listener);
        switch (listenerName) {
            case COLLECTIONLIB + "SensorScanner$SensorEventListenerAdapter":
            case COLLECTIONLIB + "BatchSignalCollector$BatchSensorEventListener":
            case COLLECTIONLIB + "SensorTimestampCalibrator$CalibrationSensorListener":
                break;
            default:
                return false;
        }

        if (!isSupported(context)) {
            return false;
        }
        try {
            if (Settings.Secure.getInt(context.getContentResolver(), SETTING, 0) != 1) {
                return false;
            }
        } catch (SecurityException e) {
            // Leave registration available if this process cannot read the secure setting.
            return false;
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "Blocked accelerometer registration for " + listenerName
                    + " at " + delayUs + " us");
        }
        return true;
    }
}

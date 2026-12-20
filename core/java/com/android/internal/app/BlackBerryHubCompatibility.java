/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.internal.app;

import android.Manifest;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.UserHandle;

import com.android.internal.util.HexDump;

import java.util.ArrayList;

/**
 * Compatibility for the original Privacy Shade 1.5.0.103 and Hub+ Services 2.2646.2.
 *
 * This helper only inspects packages and permissions. It never grants permissions,
 * changes package state or calls into the Hub+ provider.
 * @hide
 */
public final class BlackBerryHubCompatibility {
    public static final String SHADE_PACKAGE = "com.blackberry.privacyfilter";
    public static final String HUB_PACKAGE = "com.blackberry.infrastructure";
    public static final String CONCIERGE_AUTHORITY = "com.blackberry.concierge.service";

    private static final byte[] BLACKBERRY_CERTIFICATE = HexDump.hexStringToByteArray(
            "2C57985A7B46765617A029CC6AFAE861B0E5EAAC3F9CAA0B29F41C49EBAF378B");
    private static final String[] REQUIRED_PERMISSIONS = {
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CALL_PHONE,
    };

    private BlackBerryHubCompatibility() {}

    /** The package manager must be scoped to the user whose apps are being checked. */
    public static boolean isSupportedPair(PackageManager pm, int userId) {
        try {
            final PackageInfo shade = pm.getPackageInfo(SHADE_PACKAGE, 0);
            final PackageInfo hub = pm.getPackageInfo(HUB_PACKAGE, 0);
            if (shade.applicationInfo == null || hub.applicationInfo == null
                    || !shade.applicationInfo.enabled || !hub.applicationInfo.enabled
                    || UserHandle.getUserId(shade.applicationInfo.uid) != userId
                    || UserHandle.getUserId(hub.applicationInfo.uid) != userId
                    || shade.getLongVersionCode() != 53
                    || shade.applicationInfo.targetSdkVersion != 26
                    || hub.getLongVersionCode() != 142825014
                    || hub.applicationInfo.targetSdkVersion != 36
                    || !pm.hasSigningCertificate(SHADE_PACKAGE,
                            BLACKBERRY_CERTIFICATE, PackageManager.CERT_INPUT_SHA256)
                    || !pm.hasSigningCertificate(HUB_PACKAGE,
                            BLACKBERRY_CERTIFICATE, PackageManager.CERT_INPUT_SHA256)) {
                return false;
            }

            final ProviderInfo provider = pm.resolveContentProvider(CONCIERGE_AUTHORITY, 0);
            return provider != null && provider.enabled && provider.exported
                    && HUB_PACKAGE.equals(provider.packageName)
                    && "com.blackberry.concierge.service.ConciergeService".equals(provider.name)
                    && provider.applicationInfo != null
                    && provider.applicationInfo.uid == hub.applicationInfo.uid;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            // Optional packages, or a package inaccessible to this caller/user.
            return false;
        }
    }

    /** Returns only the missing permissions from the fixed, supported Hub+ permission list. */
    public static String[] getMissingRequiredPermissions(PackageManager pm) {
        final ArrayList<String> missing = new ArrayList<>();
        for (String permission : REQUIRED_PERMISSIONS) {
            if (pm.checkPermission(permission, HUB_PACKAGE) != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        return missing.toArray(new String[0]);
    }

    /** Only call for a supported pair; Hub+ itself performs the authoritative final check. */
    public static boolean hasRequiredPermissions(PackageManager pm) {
        for (String permission : REQUIRED_PERMISSIONS) {
            if (pm.checkPermission(permission, HUB_PACKAGE) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }
}

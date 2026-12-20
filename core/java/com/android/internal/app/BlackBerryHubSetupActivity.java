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

import static android.view.WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.android.internal.R;

/**
 * User-controlled permission setup for the legacy Privacy Shade dependency.
 * Only the activity-start interceptor can launch this private activity.
 * @hide
 */
public final class BlackBerryHubSetupActivity extends AlertActivity {
    private static final String TAG = "BlackBerryHubSetup";
    private static final int REQUEST_HUB_PERMISSIONS = 1;
    private static final String STATE_REQUEST_IN_PROGRESS = "request_in_progress";
    private static final String STATE_REQUEST_INCOMPLETE = "request_incomplete";

    private boolean mRequestInProgress;
    private boolean mRequestIncomplete;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addSystemFlags(SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS);

        if (savedInstanceState != null) {
            mRequestInProgress = savedInstanceState.getBoolean(STATE_REQUEST_IN_PROGRESS);
            mRequestIncomplete = savedInstanceState.getBoolean(STATE_REQUEST_INCOMPLETE);
        }

        final PackageManager pm = getPackageManager();
        if (!BlackBerryHubCompatibility.isSupportedPair(pm, getUserId())) {
            finish();
            return;
        }
        if (BlackBerryHubCompatibility.hasRequiredPermissions(pm)) {
            if (mRequestInProgress || mRequestIncomplete) {
                notifyPermissionSetupComplete();
            }
            finish();
            return;
        }

        final AlertController.AlertParams p = mAlertParams;
        p.mTitle = getText(R.string.blackberry_hub_setup_title);
        p.mMessage = getText(mRequestIncomplete
                ? R.string.blackberry_hub_setup_incomplete
                : R.string.blackberry_hub_setup_message);
        p.mPositiveButtonText = getText(R.string.blackberry_hub_setup_grant_permissions);
        p.mNegativeButtonText = getText(android.R.string.cancel);
        p.mNegativeButtonListener = (dialog, which) -> finish();
        p.mNeutralButtonText = getText(R.string.blackberry_hub_setup_open_settings);
        p.mNeutralButtonListener = (dialog, which) -> openHubSettings();
        setupAlert();

        // AlertController normally dismisses its activity after a button click. Keep
        // this private activity alive until PermissionController returns a result.
        mAlert.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(
                view -> requestHubPermissions());
        mAlert.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(!mRequestInProgress);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_REQUEST_IN_PROGRESS, mRequestInProgress);
        outState.putBoolean(STATE_REQUEST_INCOMPLETE, mRequestIncomplete);
    }

    private void requestHubPermissions() {
        if (mRequestInProgress) {
            return;
        }

        // Never take a package name or permission list from an incoming intent.
        // Revalidate the signed, version-pinned pair before each request.
        final PackageManager pm = getPackageManager();
        if (!BlackBerryHubCompatibility.isSupportedPair(pm, getUserId())) {
            finish();
            return;
        }
        final String[] missing = BlackBerryHubCompatibility.getMissingRequiredPermissions(pm);
        if (missing.length == 0) {
            notifyPermissionSetupComplete();
            finish();
            return;
        }

        // Use the same protected Android intent as system-triggered permission
        // prompts. PermissionController, not this activity, decides what to show
        // and whether to grant each permission in response to the user's choice.
        final Intent request = pm.buildRequestPermissionsIntent(missing)
                .setAction(PackageManager.ACTION_REQUEST_PERMISSIONS_FOR_OTHER)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, BlackBerryHubCompatibility.HUB_PACKAGE);
        mRequestInProgress = true;
        mAlert.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        try {
            Log.d(TAG, "Requesting " + missing.length + " missing Hub+ permissions");
            startActivityForResult(request, REQUEST_HUB_PERMISSIONS);
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Unable to request Hub+ permissions", e);
            showIncompleteSetup();
            Toast.makeText(this, R.string.blackberry_hub_setup_request_unavailable,
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_HUB_PERMISSIONS) {
            return;
        }
        mRequestInProgress = false;

        // A cancelled or system-triggered activity need not return grant results.
        // Recheck the actual permissions instead of trusting resultCode or extras.
        final PackageManager pm = getPackageManager();
        if (!BlackBerryHubCompatibility.isSupportedPair(pm, getUserId())) {
            finish();
            return;
        }
        final boolean granted = BlackBerryHubCompatibility.hasRequiredPermissions(pm);
        Log.d(TAG, "Hub+ permission request completed; all required permissions granted="
                + granted);
        if (granted) {
            notifyPermissionSetupComplete();
            finish();
        } else {
            showIncompleteSetup();
        }
    }

    private void notifyPermissionSetupComplete() {
        Toast.makeText(this, R.string.blackberry_hub_setup_complete,
                Toast.LENGTH_LONG).show();
    }

    private void showIncompleteSetup() {
        mRequestInProgress = false;
        mRequestIncomplete = true;
        mAlert.setMessage(getText(R.string.blackberry_hub_setup_incomplete));
        mAlert.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(true);
    }

    private void openHubSettings() {
        // The packages could have been changed while the dialog was visible.
        if (!BlackBerryHubCompatibility.isSupportedPair(getPackageManager(), getUserId())) {
            finish();
            return;
        }

        final Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", BlackBerryHubCompatibility.HUB_PACKAGE, null))
                .setPackage("com.android.settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.blackberry_hub_setup_settings_unavailable,
                    Toast.LENGTH_LONG).show();
        }
        finish();
    }

    public static Intent createIntent(Context context) {
        return new Intent(context, BlackBerryHubSetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
    }
}

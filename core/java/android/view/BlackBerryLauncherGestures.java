/*
 * Copyright (C) 2026 The LineageOS Project
 *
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

package android.view;

import android.annotation.Nullable;
import android.app.Activity;
import android.app.Fragment;
import android.app.FragmentManager;
import android.app.KeyguardManager;
import android.app.role.RoleManager;
import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.RectF;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.preference.PreferenceManager;
import android.util.Log;
import android.widget.Adapter;
import android.widget.AdapterView;
import android.widget.AnalogClock;
import android.widget.Button;
import android.widget.Chronometer;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.Space;
import android.widget.TextClock;
import android.widget.TextView;

import com.android.internal.util.HexDump;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Optional vertical gesture fallbacks for supported BlackBerry Launcher builds, running
 * entirely in its own process. No new permissions, input injection or exported component.
 * Private members match the verified 129 and 131 APKs. Layout IDs differ by version.
 */
final class BlackBerryLauncherGestures {
    private static final String TAG = "BlackBerryLauncherGestures";
    private static final String PACKAGE = "com.blackberry.blackberrylauncher";
    private static final String MAIN = PACKAGE + ".MainActivity";
    private static final String GRID = PACKAGE + ".PositionalGridView";
    private static final String PREFS = "com.blackberry.BlackBerryLauncher.LauncherPrefs";
    private static final byte[] CERTIFICATE = HexDump.hexStringToByteArray(
            "2C57985A7B46765617A029CC6AFAE861B"
                    + "0E5EAAC3F9CAA0B29F41C49EBAF378B");
    private static final byte[] KRAB_CERTIFICATE = HexDump.hexStringToByteArray(
            "93940C5A5366D4D98F56730F109B9624"
                    + "967D8CD9BF4F055185161753B1915AEC");
    private static final long VERSION = 129;
    private static final long VERSION_10227 = 131;

    // Shared IDs in the verified APKs, not framework resource IDs.
    private static final int DESKTOP_CONTAINER = 0x7f090075;
    private static final int PANEL_GRID = 0x7f090114;
    private static final int OVERVIEW_BAR = 0x7f090111;
    private static final int OVERLAY_CONTAINER = 0x7f09010e;
    private static final int POPUP_WIDGET_PREF_KEY = 0x7f110205;
    private static final int APP_ITEM_TYPE = 0;
    private static final int FOLDER_ITEM_TYPE = 4;
    private static final int WIDGET_ITEM_TYPE = 5;
    private static final int ALL_APPS_ITEM_TYPE = 999;
    private static final float MIN_DISTANCE_DP = 48;
    private static final float DIRECTION_RATIO = 1.5f;
    // Inspect at most one widget per gesture, with a bounded recursive walk.
    private static final int MAX_WIDGET_VIEWS = 128;
    private static final int MAX_WIDGET_DEPTH = 16;

    // Null means the original gesture must remain untouched. EMPTY_ORIGIN is
    // genuinely empty grid space; an item origin records the actual mapped model.
    private static final SwipeOrigin EMPTY_ORIGIN = new SwipeOrigin(null, null, null);

    private final AdapterView<?> mGrid;
    private final int mDockId;
    private final int mDragViewId;
    private final int mDropBarId;
    private final int mPopupContainerId;
    private final int mHintLayoutId;
    @Nullable private SwipeOrigin mOrigin;
    // Resolve lazily, only when inspecting a widget in the supported launcher.
    @Nullable private Field mWidgetTouchListenerField;
    private float mDownX;
    private float mDownY;
    private long mDownTime = -1;
    private int mPointerId;

    private static final class SwipeOrigin {
        @Nullable final View child;
        @Nullable final Adapter adapter;
        @Nullable final Object item;
        @Nullable final View widgetContent;

        SwipeOrigin(@Nullable View child, @Nullable Adapter adapter, @Nullable Object item) {
            this(child, adapter, item, null);
        }

        SwipeOrigin(@Nullable View child, @Nullable Adapter adapter, @Nullable Object item,
                @Nullable View widgetContent) {
            this.child = child;
            this.adapter = adapter;
            this.item = item;
            this.widgetContent = widgetContent;
        }

        boolean matches(@Nullable SwipeOrigin other) {
            return other != null && child == other.child && adapter == other.adapter
                    && item == other.item && widgetContent == other.widgetContent;
        }
    }

    private BlackBerryLauncherGestures(AdapterView<?> grid, boolean version131) {
        mGrid = grid;
        // Both 131 builds use hotseat instead of dock and moved several other IDs.
        mDockId = version131 ? 0x7f0900b7 : 0x7f090081;
        mDragViewId = version131 ? 0x7f090083 : 0x7f090084;
        mDropBarId = version131 ? 0x7f090084 : 0x7f090085;
        mPopupContainerId = version131 ? 0x7f090127 : 0x7f090128;
        mHintLayoutId = version131 ? 0x7f0900b3 : 0x7f0900b4;
    }

    @Nullable
    static BlackBerryLauncherGestures create(@Nullable Context context,
            GestureDetector.OnGestureListener listener) {
        if (context == null || !listener.getClass().getName().equals(GRID + "$b")
                || !PACKAGE.equals(context.getPackageName())
                || context.getApplicationInfo().uid != Process.myUid()
                || context.getApplicationInfo().targetSdkVersion != Build.VERSION_CODES.P) {
            return null;
        }
        try {
            final PackageManager pm = context.getPackageManager();
            final PackageInfo info = pm.getPackageInfo(PACKAGE, 0);
            final long version = info.getLongVersionCode();
            final boolean version131 = version == VERSION_10227;
            if ((version != VERSION && !version131) || info.applicationInfo == null
                    || info.applicationInfo.uid != Process.myUid()
                    || !(pm.hasSigningCertificate(PACKAGE, CERTIFICATE,
                            PackageManager.CERT_INPUT_SHA256)
                            || (version131 && pm.hasSigningCertificate(PACKAGE, KRAB_CERTIFICATE,
                                    PackageManager.CERT_INPUT_SHA256)))) {
                return null;
            }

            // PositionalGridView's private fling listener holds its owning grid in a.
            final Field owner = listener.getClass().getDeclaredField("a");
            owner.setAccessible(true);
            final Object grid = owner.get(listener);
            if (!(grid instanceof AdapterView) || !GRID.equals(grid.getClass().getName())) {
                return null;
            }
            return new BlackBerryLauncherGestures((AdapterView<?>) grid, version131);
        } catch (PackageManager.NameNotFoundException | ReflectiveOperationException
                | RuntimeException | LinkageError e) {
            Log.w(TAG, "Unable to initialize original launcher gesture", e);
            return null;
        }
    }

    void observeTouch(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mOrigin = null;
            mDownTime = -1;
            if (!isSingleFinger(event) || Looper.myLooper() != Looper.getMainLooper()
                    || !isHomeGrid()) {
                return;
            }
            mDownX = event.getX();
            mDownY = event.getY();
            mDownTime = event.getDownTime();
            mPointerId = event.getPointerId(0);
            try {
                final Activity home = getNormalHome();
                if (home != null) {
                    mOrigin = findEligibleOrigin(home, mDownX, mDownY);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Log.w(TAG, "Unable to check launcher workspace", e);
            }
        } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL
                || event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                || event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
                || !isSingleFinger(event) || event.getDownTime() != mDownTime
                || event.getPointerId(0) != mPointerId) {
            mOrigin = null;
        }
    }

    void finishTouch() {
        mOrigin = null;
        mDownTime = -1;
    }

    boolean onUnhandledFling(MotionEvent up, float velocityX, float velocityY,
            int minimumFlingVelocity) {
        final SwipeOrigin origin = mOrigin;
        // Consume the candidate once, even if the app dispatches the event again.
        mOrigin = null;
        if (!isSingleFinger(up) || Looper.myLooper() != Looper.getMainLooper()
                || !isHomeGrid() || up.getDownTime() != mDownTime
                || up.getPointerId(0) != mPointerId) {
            return false;
        }
        final float dx = Math.abs(up.getX() - mDownX);
        final float dy = up.getY() - mDownY;
        final boolean down = dy > 0;
        final float verticalDistance = Math.abs(dy);
        final float verticalVelocity = down ? velocityY : -velocityY;
        final float distance = MIN_DISTANCE_DP
                * mGrid.getResources().getDisplayMetrics().density;
        if (!(verticalDistance >= distance && verticalDistance >= DIRECTION_RATIO * dx
                && verticalVelocity > minimumFlingVelocity
                && verticalVelocity >= DIRECTION_RATIO * Math.abs(velocityX))) {
            return false;
        }

        // The native page/dock handler already processes downward flings starting
        // on empty space, even when its onFling() returns false. Never repeat it.
        if (down && origin == EMPTY_ORIGIN) {
            return false;
        }
        final String direction = down ? "Swipe down" : "Swipe up";
        if (origin == null) {
            Log.d(TAG, direction + " ignored: protected item or non-normal workspace");
            return false;
        }
        try {
            final Activity home = getNormalHome();
            if (home == null || !origin.matches(findEligibleOrigin(home, mDownX, mDownY))
                    || !isDefaultHome(home)) {
                Log.d(TAG, direction + " ignored: workspace, origin or default Home changed");
                return false;
            }
            final KeyguardManager keyguard = home.getSystemService(KeyguardManager.class);
            if (keyguard == null || keyguard.isKeyguardLocked()) {
                return false;
            }
            if (down) {
                // The verified item branch has already declined the gesture.
                // Call the correct original empty-space callback exactly once.
                final boolean handled = dispatchNotificationGesture(home, origin, velocityY);
                if (handled) {
                    cancelWidgetTap(origin);
                }
                return handled;
            }

            final boolean handled = openDrawer(home);
            if (handled) {
                cancelWidgetTap(origin);
                Log.d(TAG, "Swipe up dispatched original app drawer click ("
                        + describeOrigin(origin) + ")");
            } else {
                Log.d(TAG, "Swipe up ignored: original app drawer item unavailable");
            }
            return handled;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Unable to dispatch original launcher vertical gesture", e);
            return false;
        }
    }

    private boolean isHomeGrid() {
        return mGrid.getId() == PANEL_GRID || mGrid.getId() == mDockId;
    }

    private String describeOrigin(SwipeOrigin origin) {
        final String grid = mGrid.getId() == mDockId ? "dock" : "workspace";
        if (origin == EMPTY_ORIGIN) {
            return "empty " + grid;
        }
        if (origin.widgetContent != null) {
            return grid + " static widget";
        }
        return grid + ((PACKAGE + ".f.b").equals(origin.item.getClass().getName())
                ? " folder" : " icon or shortcut");
    }

    private void cancelWidgetTap(SwipeOrigin origin) {
        if (origin.widgetContent != null && origin.child != null
                && origin.child.getParent() == mGrid) {
            // PositionalGridView observes the gesture in onInterceptTouchEvent
            // but returns false, even when its GestureDetector handled the fling.
            // Ask ViewGroup's existing touch dispatch to cancel the widget child
            // instead of delivering the final UP as a potential widget click.
            // The normal dispatch clears this flag, including on the next DOWN.
            origin.child.mPrivateFlags |= View.PFLAG_CANCEL_NEXT_UP_EVENT;
        }
    }

    @Nullable
    private Object getHomeGestureListener(Activity home) throws ReflectiveOperationException {
        final Method getter = mGrid.getClass().getDeclaredMethod("getOnGestureListener");
        getter.setAccessible(true);
        final Object gesture = getter.invoke(mGrid);
        if (gesture == null) {
            return null;
        }
        if (mGrid.getId() == mDockId) {
            // The dock uses its owning desktop fragment as its gesture listener.
            return (PACKAGE + ".l").equals(gesture.getClass().getName())
                    && gesture == home.getFragmentManager().findFragmentById(DESKTOP_CONTAINER)
                    ? gesture : null;
        }
        return mGrid.getId() == PANEL_GRID
                && (PACKAGE + ".ah").equals(gesture.getClass().getName()) ? gesture : null;
    }

    private boolean dispatchNotificationGesture(Activity home, SwipeOrigin origin,
            float velocityY) throws ReflectiveOperationException {
        final Object gesture = getHomeGestureListener(home);
        if (gesture == null) {
            return false;
        }
        final Method emptySpaceFling = gesture.getClass().getDeclaredMethod(
                "a", Context.class, float.class);
        emptySpaceFling.setAccessible(true);

        // The page (ah) and dock (l) each own an empty-space fling callback
        // that handles the notification hint and invokes the expand-panel helper.
        // A false return does not establish that no action occurred; consume
        // our fallback after dispatch to prevent duplicate requests.
        emptySpaceFling.invoke(gesture, mGrid.getContext(), velocityY);
        Log.d(TAG, "Swipe down dispatched original notification panel gesture ("
                + describeOrigin(origin) + ")");
        return true;
    }

    private static boolean isSingleFinger(MotionEvent e) {
        // An overlay elsewhere on the Home window (even a one-pixel window)
        // can set FLAG_WINDOW_IS_PARTIALLY_OBSCURED for an unobscured touch.
        // Keep the directly obscured touch check and normal input dispatch,
        // but do not disable Launcher gestures solely for partial obscuration.
        return e.getPointerCount() == 1 && e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                && (e.getFlags() & MotionEvent.FLAG_WINDOW_IS_OBSCURED) == 0;
    }

    @Nullable
    private Activity getNormalHome() {
        if (!isHomeGrid() || !isUsable(mGrid)
                || !mGrid.hasWindowFocus()) {
            return null;
        }
        Context context = mGrid.getContext();
        for (int i = 0; i < 8 && context instanceof ContextWrapper; i++) {
            if (context instanceof Activity) {
                break;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        if (!(context instanceof Activity) || !MAIN.equals(context.getClass().getName())) {
            return null;
        }
        final Activity home = (Activity) context;
        if (home.isFinishing() || home.isDestroyed() || !home.hasWindowFocus()
                || mGrid.getRootView() != home.getWindow().getDecorView()
                || !home.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getBoolean("KEY_HELP_OVERLAY_SHOWN", false)) {
            return null;
        }
        final FragmentManager fragments = home.getFragmentManager();
        final Fragment desktop = fragments.findFragmentById(DESKTOP_CONTAINER);
        if (fragments.isStateSaved() || fragments.getBackStackEntryCount() != 0
                || desktop == null || !desktop.isResumed() || desktop.isHidden()
                || !isDescendantOf(mGrid, desktop.getView())) {
            return null;
        }
        // Do not activate over the app's drawer, tutorial, other popup, edit/overview
        // mode or while an item is being dragged.
        if (!isUnoccupiedContainer(home.findViewById(mPopupContainerId))
                || !isUnoccupiedContainer(home.findViewById(OVERLAY_CONTAINER))
                || isVisible(home.findViewById(mDragViewId))
                || isVisible(home.findViewById(mDropBarId))
                || isVisible(home.findViewById(OVERVIEW_BAR))
                || hasVisibleChildren(home.findViewById(mHintLayoutId))) {
            return null;
        }
        final View dock = home.findViewById(mDockId);
        if (!isUsable(dock) || !isDescendantOf(dock, desktop.getView())
                || (mGrid.getId() == mDockId && mGrid != dock)) {
            return null;
        }
        return home;
    }

    private static boolean isDefaultHome(Activity home) {
        final RoleManager roles = home.getSystemService(RoleManager.class);
        if (roles == null || !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
            return false;
        }
        final ResolveInfo resolved = home.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY);
        return resolved != null && resolved.activityInfo != null
                && PACKAGE.equals(resolved.activityInfo.packageName)
                && MAIN.equals(resolved.activityInfo.name)
                && resolved.activityInfo.applicationInfo != null
                && resolved.activityInfo.applicationInfo.uid == Process.myUid();
    }

    private static boolean isVisible(@Nullable View view) {
        return view != null && view.isShown() && view.getAlpha() > 0;
    }

    private static boolean isUsable(@Nullable View view) {
        return isVisible(view) && view.isAttachedToWindow() && view.isEnabled();
    }

    private static boolean isUnoccupiedContainer(@Nullable View view) {
        return view instanceof ViewGroup && ((ViewGroup) view).getChildCount() == 0;
    }

    private static boolean hasVisibleChildren(@Nullable View view) {
        if (!(view instanceof ViewGroup)) {
            return false;
        }
        final ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (isVisible(group.getChildAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDescendantOf(View child, @Nullable View ancestor) {
        for (View view = child; view != null; ) {
            if (view == ancestor) {
                return true;
            }
            final ViewParent parent = view.getParent();
            view = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /**
     * Only empty space, verified app/shortcut and folder models, and known
     * non-scrollable widgets can start the fallback. The native page/dock
     * handlers decline these flings unless an icon popup is enabled.
     * Protect scrollable/unknown widgets and the dock's native All Apps action.
     */
    @Nullable
    private SwipeOrigin findEligibleOrigin(Activity home, float x, float y)
            throws ReflectiveOperationException {
        if (!(x >= 0 && x < mGrid.getWidth() && y >= 0 && y < mGrid.getHeight())) {
            return null;
        }
        // Only the original desktop page or dock listener handles this fallback;
        // the same grid widget is also used by other launcher screens.
        if (getHomeGestureListener(home) == null) {
            return null;
        }

        View hit = null;
        final RectF bounds = new RectF();
        for (int i = 0; i < mGrid.getChildCount(); i++) {
            final View child = mGrid.getChildAt(i);

            // Match the launcher's original child hit test. Also account for
            // translated/scaled children, so an animating widget is protected.
            bounds.set(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
            final boolean layoutHit = bounds.contains(x, y);
            bounds.set(0, 0, child.getWidth(), child.getHeight());
            child.getMatrix().mapRect(bounds);
            bounds.offset(child.getLeft() - mGrid.getScrollX(),
                    child.getTop() - mGrid.getScrollY());
            final boolean visualHit = bounds.contains(x, y);
            if (!layoutHit && !visualHit) {
                continue;
            }
            if (hit != null || !layoutHit || !visualHit) {
                // Overlapping or moving children have an ambiguous hit target.
                return null;
            }
            hit = child;
        }

        if (hit == null) {
            return EMPTY_ORIGIN;
        }
        if (!isUsable(hit)) {
            return null;
        }

        // A tag alone is not sufficient: verify the same child-to-position
        // mapping that PositionalGridView$b uses, and the native page model.
        final Adapter adapter = mGrid.getAdapter();
        if (adapter == null) {
            return null;
        }
        final String adapterName = adapter.getClass().getName();
        if (!(PACKAGE + ".c.c").equals(adapterName) && !(PACKAGE + ".c.e").equals(adapterName)) {
            return null;
        }
        final ClassLoader loader = mGrid.getClass().getClassLoader();
        final Class<?> adapterClass = loader.loadClass(PACKAGE + ".c.f");
        if (!adapterClass.isInstance(adapter)) {
            return null;
        }
        final Field positions = mGrid.getClass().getDeclaredField("a");
        positions.setAccessible(true);
        final Object value = positions.get(mGrid);
        if (!(value instanceof Map)) {
            return null;
        }
        final Object mapped = ((Map<?, ?>) value).get(hit);
        if (!(mapped instanceof Integer)) {
            return null;
        }
        final int position = (Integer) mapped;
        if (position < 0 || position >= adapter.getCount()) {
            return null;
        }
        final Object item = adapter.getItem(position);
        final Object tag = hit.getTag();
        final Class<?> appIcon = loader.loadClass(PACKAGE + ".f.j");
        final Class<?> folder = loader.loadClass(PACKAGE + ".f.b");
        final Class<?> widget = loader.loadClass(PACKAGE + ".f.o");
        if (item == null || tag == null || item.getClass() != tag.getClass()
                || (item.getClass() != appIcon && item.getClass() != folder
                        && item.getClass() != widget)) {
            // Keep unknown models and the native All Apps fling action untouched.
            return null;
        }
        final Method panelGetter = adapterClass.getDeclaredMethod("a");
        panelGetter.setAccessible(true);
        final Object panel = panelGetter.invoke(adapter);
        final Class<?> panelClass = loader.loadClass(PACKAGE + ".f.h");
        if (!panelClass.isInstance(panel)) {
            return null;
        }
        final Method itemAt = panelClass.getDeclaredMethod("h", int.class);
        itemAt.setAccessible(true);
        if (itemAt.invoke(panel, position) != item) {
            return null;
        }
        final Class<?> model = loader.loadClass(PACKAGE + ".f.e");
        final Method id = model.getDeclaredMethod("l");
        id.setAccessible(true);
        if (!id.invoke(item).equals(id.invoke(tag))) {
            return null;
        }

        if (item.getClass() == widget) {
            if (mGrid.getId() != PANEL_GRID || hit.getClass() != AppWidgetHostView.class) {
                // No promise/loading views or custom host implementations.
                return null;
            }
            final AppWidgetHostView host = (AppWidgetHostView) hit;
            final Method widgetType = widget.getDeclaredMethod("a");
            final Method widgetHost = widget.getDeclaredMethod("b");
            final Method widgetId = widget.getDeclaredMethod("h");
            widgetType.setAccessible(true);
            widgetHost.setAccessible(true);
            widgetId.setAccessible(true);
            if (!Integer.valueOf(WIDGET_ITEM_TYPE).equals(widgetType.invoke(item))
                    || !Integer.valueOf(WIDGET_ITEM_TYPE).equals(widgetType.invoke(tag))
                    || widgetHost.invoke(item) != host || widgetHost.invoke(tag) != host
                    || host.getAppWidgetId() <= 0 || host.getAppWidgetInfo() == null
                    || !Integer.valueOf(host.getAppWidgetId()).equals(widgetId.invoke(item))
                    || !Integer.valueOf(host.getAppWidgetId()).equals(widgetId.invoke(tag))) {
                return null;
            }
            final View content = findStaticWidgetContent(host);
            if (content == null) {
                return null;
            }
            return new SwipeOrigin(hit, adapter, item, content);
        }
        if (hit instanceof AppWidgetHostView) {
            return null;
        }

        // Match the app's own data/g.h() preference lookup. The key is an
        // original APK string resource; its default is true.
        final boolean popupsEnabled = PreferenceManager.getDefaultSharedPreferences(home)
                .getBoolean(home.getString(POPUP_WIDGET_PREF_KEY), true);
        if (!isEligibleHomeItem(appIcon, folder, item, popupsEnabled)
                || !isEligibleHomeItem(appIcon, folder, tag, popupsEnabled)) {
            return null;
        }

        return new SwipeOrigin(hit, adapter, item);
    }

    @Nullable
    private View findStaticWidgetContent(AppWidgetHostView host)
            throws ReflectiveOperationException {
        // A RemoteViews widget is normally one inflated child. Leave missing,
        // replacing or otherwise non-standard content alone.
        if (host.getChildCount() != 1) {
            return null;
        }
        final View content = host.getChildAt(0);
        if (!isUsable(content) || content.getWidth() <= 0 || content.getHeight() <= 0) {
            return null;
        }

        Field touchListener = mWidgetTouchListenerField;
        if (touchListener == null) {
            touchListener = View.ListenerInfo.class.getDeclaredField("mOnTouchListener");
            touchListener.setAccessible(true);
            mWidgetTouchListenerField = touchListener;
        }
        if (hasWidgetGestureBehavior(host, touchListener)) {
            return null;
        }
        // Inspect the whole current content tree, not just its touched child.
        // A list/grid/stack must stay protected even when empty or at an edge,
        // and a hidden or newly populated child must not evade the class check.
        return isStaticWidgetView(content, touchListener, 0, new int[] {MAX_WIDGET_VIEWS})
                ? content : null;
    }

    private static boolean isStaticWidgetView(View view, Field touchListener,
            int depth, int[] remaining) throws IllegalAccessException {
        if (depth > MAX_WIDGET_DEPTH || remaining[0] <= 0) {
            return false;
        }
        remaining[0]--;

        final Class<?> type = view.getClass();
        // Use exact framework classes, not instanceof: a subclass can override
        // touch handling. Do not allow collection views, flippers, compound
        // controls, or unknown types merely because they cannot scroll right now.
        final boolean layout = type == FrameLayout.class || type == LinearLayout.class
                || type == RelativeLayout.class || type == GridLayout.class;
        final boolean leaf = type == View.class || type == Space.class
                || type == TextView.class || type == ImageView.class
                || type == TextClock.class || type == AnalogClock.class
                || type == Chronometer.class || type == ProgressBar.class
                || type == Button.class || type == ImageButton.class;
        if ((!layout && !leaf) || hasWidgetGestureBehavior(view, touchListener)) {
            return false;
        }
        if (view instanceof TextView) {
            final TextView text = (TextView) view;
            if (text.isTextSelectable() || text.getMovementMethod() != null) {
                return false;
            }
        }
        if (layout) {
            final ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (!isStaticWidgetView(group.getChildAt(i), touchListener, depth + 1, remaining)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hasWidgetGestureBehavior(View view, Field touchListener)
            throws IllegalAccessException {
        // A static layout may still have explicitly installed touch handling.
        // Ordinary RemoteViews click listeners are allowed; the original touch
        // stream is cancelled only when a qualifying launcher fling succeeds.
        return view.getTouchDelegate() != null || view.isNestedScrollingEnabled()
                || view.canScrollVertically(-1) || view.canScrollVertically(1)
                || view.canScrollHorizontally(-1) || view.canScrollHorizontally(1)
                || (view.mListenerInfo != null && touchListener.get(view.mListenerInfo) != null);
    }

    private static boolean isEligibleHomeItem(Class<?> appIcon, Class<?> folder,
            Object item, boolean popupsEnabled) throws ReflectiveOperationException {
        final Class<?> model = item.getClass();
        final Method type = model.getDeclaredMethod("a");
        type.setAccessible(true);
        final Object itemType = type.invoke(item);
        // Both native home listeners decline flings on folder models.
        if (model == folder) {
            return Integer.valueOf(FOLDER_ITEM_TYPE).equals(itemType);
        }
        if (model != appIcon || !Integer.valueOf(APP_ITEM_TYPE).equals(itemType)) {
            return false;
        }
        // f/j represents ordinary icons, BlackBerry action shortcuts and Android
        // shortcuts. Do not inspect or invoke their launch targets. The original
        // fling handlers distinguish these items only by popup availability.
        final Method popupGetter = model.getDeclaredMethod("o");
        popupGetter.setAccessible(true);
        final Object popup = popupGetter.invoke(item);
        // Protect a supported popup even if the native open attempt failed.
        return popup instanceof Boolean && !(popupsEnabled && (Boolean) popup);
    }

    private boolean openDrawer(Activity home) throws ReflectiveOperationException {
        final View view = home.findViewById(mDockId);
        if (!(view instanceof AdapterView) || !GRID.equals(view.getClass().getName())
                || !isUsable(view)) {
            return false;
        }
        final AdapterView<?> dock = (AdapterView<?>) view;
        final Adapter adapter = dock.getAdapter();
        if (adapter == null || dock.getOnItemClickListener() == null) {
            return false;
        }

        // Use the same child-to-adapter-position map as the original tap listener.
        // Dock child order can differ from adapter order after rearrangement.
        final Field positions = dock.getClass().getDeclaredField("a");
        positions.setAccessible(true);
        final Object value = positions.get(dock);
        if (!(value instanceof Map)) {
            return false;
        }
        final Map<?, ?> map = (Map<?, ?>) value;
        final Class<?> model = dock.getClass().getClassLoader().loadClass(PACKAGE + ".f.e");
        final Method type = model.getDeclaredMethod("a");
        final Method id = model.getDeclaredMethod("l");
        type.setAccessible(true);
        id.setAccessible(true);

        View button = null;
        int position = -1;
        for (int i = 0; i < dock.getChildCount(); i++) {
            final View child = dock.getChildAt(i);
            final Object mapped = map.get(child);
            if (!(mapped instanceof Integer) || !isUsable(child)) {
                continue;
            }
            final int p = (Integer) mapped;
            if (p < 0 || p >= adapter.getCount()) {
                continue;
            }
            final Object item = adapter.getItem(p);
            final Object tag = child.getTag();
            if (!model.isInstance(item) || !model.isInstance(tag)
                    || !Integer.valueOf(ALL_APPS_ITEM_TYPE).equals(type.invoke(item))
                    || !Integer.valueOf(ALL_APPS_ITEM_TYPE).equals(type.invoke(tag))
                    || !id.invoke(item).equals(id.invoke(tag))) {
                continue;
            }
            if (button != null) {
                // Ambiguous mapping: leave the original gesture behavior unchanged.
                return false;
            }
            button = child;
            position = p;
        }
        if (button == null || dock.getAdapter() != adapter || button.getParent() != dock) {
            return false;
        }
        // Invoke the original app-drawer button's item-click callback. It owns the
        // fragment transaction, animations, navigation and app-drawer configuration.
        return dock.performItemClick(button, position, adapter.getItemId(position));
    }
}

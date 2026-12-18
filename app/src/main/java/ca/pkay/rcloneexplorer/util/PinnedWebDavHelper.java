package ca.pkay.rcloneexplorer.util;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import ca.pkay.rcloneexplorer.Items.RemoteItem;
import ca.pkay.rcloneexplorer.Services.StreamingService;

public final class PinnedWebDavHelper {

    private static final String TAG = "PinnedWebDavHelper";
    private static final String PREF_ENABLED = "pinned_webdav_enabled";
    private static final String PREF_REMOTE = "pinned_webdav_remote";
    private static final String PREF_PATH = "pinned_webdav_path";
    private static final String PREF_PORT = "pinned_webdav_port";
    private static final String PREF_ALLOW_REMOTE = "pinned_webdav_allow_remote";
    private static final String PREF_USER = "pinned_webdav_user";
    private static final String PREF_PASS = "pinned_webdav_pass";

    public static final int DEFAULT_PORT = 8080;

    private PinnedWebDavHelper() {
    }

    public static boolean isPinned(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (!prefs.getBoolean(PREF_ENABLED, false)) {
            return false;
        }
        String remote = prefs.getString(PREF_REMOTE, "");
        return remote != null && !remote.isEmpty();
    }

    public static boolean isPinnedLocation(@NonNull Context context, @Nullable String remoteName, @Nullable String path) {
        if (!isPinned(context) || remoteName == null) {
            return false;
        }
        String pinnedRemote = getPinnedRemote(context);
        String pinnedPath = getPinnedPath(context);
        String normalizedPath = normalizePath(remoteName, path);
        String normalizedPinnedPath = normalizePath(pinnedRemote, pinnedPath);
        return remoteName.equals(pinnedRemote) && normalizedPath.equals(normalizedPinnedPath);
    }

    @NonNull
    public static String getPinnedRemote(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String remote = prefs.getString(PREF_REMOTE, "");
        return remote != null ? remote : "";
    }

    @NonNull
    public static String getPinnedPath(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String remote = getPinnedRemote(context);
        String path = prefs.getString(PREF_PATH, "");
        return normalizePath(remote, path);
    }

    public static int getPinnedPort(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getInt(PREF_PORT, DEFAULT_PORT);
    }

    public static boolean getAllowRemoteAccess(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean(PREF_ALLOW_REMOTE, false);
    }

    @NonNull
    public static String getUser(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String user = prefs.getString(PREF_USER, "");
        return user != null ? user : "";
    }

    @NonNull
    public static String getPassword(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String pass = prefs.getString(PREF_PASS, "");
        return pass != null ? pass : "";
    }

    public static void savePin(
            @NonNull Context context,
            @NonNull String remoteName,
            @Nullable String path,
            int port,
            boolean allowRemoteAccess,
            @Nullable String user,
            @Nullable String password
    ) {
        String normalizedPath = normalizePath(remoteName, path);
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(PREF_ENABLED, true)
                .putString(PREF_REMOTE, remoteName)
                .putString(PREF_PATH, normalizedPath)
                .putInt(PREF_PORT, port > 0 ? port : DEFAULT_PORT)
                .putBoolean(PREF_ALLOW_REMOTE, allowRemoteAccess)
                .putString(PREF_USER, user != null ? user : "")
                .putString(PREF_PASS, password != null ? password : "")
                .apply();
    }

    public static void clearPin(@NonNull Context context) {
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(PREF_ENABLED, false)
                .remove(PREF_REMOTE)
                .remove(PREF_PATH)
                .remove(PREF_USER)
                .remove(PREF_PASS)
                .apply();
    }

    @NonNull
    public static String normalizePath(@NonNull String remoteName, @Nullable String path) {
        if (path == null || path.isEmpty()) {
            return "//" + remoteName;
        }
        return path;
    }

    @NonNull
    public static String getDisplayLabel(@NonNull String remoteName, @Nullable String path) {
        String normalized = normalizePath(remoteName, path);
        if (normalized.equals("//" + remoteName)) {
            return remoteName + ":/";
        }
        return remoteName + ":" + normalized;
    }

    /**
     * Starts WebDAV StreamingService for the specified remote and folder.
     *
     * @return true if a new service start was requested, false if already serving the exact same target.
     */
    public static boolean startWebDavService(
            @NonNull Context context,
            @NonNull RemoteItem remote,
            @Nullable String path,
            int port,
            boolean allowRemoteAccess,
            @Nullable String user,
            @Nullable String password,
            boolean forceRestart
    ) {
        String normalizedPath = normalizePath(remote.getName(), path);
        int resolvedPort = port > 0 ? port : DEFAULT_PORT;
        String resolvedUser = user != null ? user : "";
        String resolvedPassword = password != null ? password : "";

        if (!forceRestart && StreamingService.isServingSame(
                remote.getName(),
                normalizedPath,
                StreamingService.SERVE_WEBDAV,
                resolvedPort,
                allowRemoteAccess,
                resolvedUser,
                resolvedPassword
        )) {
            return false;
        }

        context.stopService(new Intent(context, StreamingService.class));

        Intent intent = new Intent(context, StreamingService.class);
        intent.putExtra(StreamingService.SERVE_PATH_ARG, normalizedPath);
        intent.putExtra(StreamingService.REMOTE_ARG, remote);
        intent.putExtra(StreamingService.SHOW_NOTIFICATION_TEXT, true);
        intent.putExtra(StreamingService.SERVE_PORT, resolvedPort);
        intent.putExtra(StreamingService.SERVE_PROTOCOL, StreamingService.SERVE_WEBDAV);
        intent.putExtra(StreamingService.ALLOW_REMOTE_ACCESS, allowRemoteAccess);
        intent.putExtra(StreamingService.AUTHENTICATION_USERNAME, resolvedUser);
        intent.putExtra(StreamingService.AUTHENTICATION_PASSWORD, resolvedPassword);

        try {
            ContextCompat.startForegroundService(context, intent);
            return true;
        } catch (IllegalStateException | SecurityException e) {
            FLog.e(TAG, "Unable to start WebDAV foreground service", e);
            ActivityHelper.tryStartService(context, intent);
            return true;
        }
    }
}

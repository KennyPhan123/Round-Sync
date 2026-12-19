package ca.pkay.rcloneexplorer.Services;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.util.concurrent.atomic.AtomicInteger;

import ca.pkay.rcloneexplorer.BroadcastReceivers.ServeCancelAction;
import ca.pkay.rcloneexplorer.Items.RemoteItem;
import ca.pkay.rcloneexplorer.R;
import ca.pkay.rcloneexplorer.Rclone;
import ca.pkay.rcloneexplorer.util.FLog;
import ca.pkay.rcloneexplorer.util.NotificationUtils;
import ca.pkay.rcloneexplorer.util.PinnedWebDavHelper;


public class StreamingService extends Service {

    private static final String TAG = "StreamingService";
    private static volatile String activeServeKey = null;
    private static volatile String activeWebDavRemote = null;
    private static volatile String activeWebDavPath = null;
    private static volatile int activeWebDavPort = -1;
    private static volatile boolean activeWebDavHasAuth = false;
    private static volatile Process activeProcess = null;
    private static volatile boolean serveStarting = false;

    public static final String SERVE_PATH_ARG = "ca.pkay.rcexplorer.streaming_service.arg1";
    public static final String REMOTE_ARG = "ca.pkay.rcexplorer.streaming_service.arg2";
    public static final String SHOW_NOTIFICATION_TEXT = "ca.pkay.rcexplorer.streaming_service.arg3";
    public static final String SERVE_PORT = "ca.pkay.rcexplorer.streaming_service.arg4";
    public static final String SERVE_PROTOCOL = "ca.pkay.rcexplorer.serve_protocol";
    public static final String ALLOW_REMOTE_ACCESS = "ca.pkay.rcexplorer.allow_remote_access";
    public static final String AUTHENTICATION_USERNAME = "ca.pkay.rcexplorer.username";
    public static final String AUTHENTICATION_PASSWORD = "ca.pkay.rcexplorer.password";
    public static final int SERVE_HTTP = 11;
    public static final int SERVE_WEBDAV = 12;
    public static final int SERVE_FTP = 13;
    public static final int SERVE_DLNA = 14;
    private final String CHANNEL_ID = "ca.pkay.rcexplorer.streaming_channel";
    private final String CHANNEL_NAME = "Streaming service";
    private final int PERSISTENT_NOTIFICATION_ID = 179;
    private final AtomicInteger serveGeneration = new AtomicInteger(0);
    private Rclone rclone;
    private volatile Process runningProcess;
    private volatile Thread serveThread;

    @Override
    public void onCreate() {
        super.onCreate();
        setNotificationChannel();
        rclone = new Rclone(this);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static boolean isProcessAlive(@Nullable Process proc) {
        if (proc == null) {
            return false;
        }
        try {
            proc.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    public static boolean isAnyActive() {
        return serveStarting || (activeServeKey != null && isProcessAlive(activeProcess));
    }

    public static boolean isServingSame(
            String remoteName,
            String servePath,
            int protocol,
            int port,
            boolean allowRemoteAccess,
            String user,
            String password
    ) {
        String current = activeServeKey;
        if (current == null) {
            return false;
        }
        if (!serveStarting && !isProcessAlive(activeProcess)) {
            return false;
        }
        return current.equals(buildServeKey(remoteName, servePath, protocol, port, allowRemoteAccess, user, password));
    }

    public static int getActiveUnauthWebDavPort(@Nullable String remoteName, @Nullable String dirPath) {
        if (activeServeKey == null || activeWebDavPort <= 0 || activeWebDavHasAuth || remoteName == null) {
            return -1;
        }
        if (!isProcessAlive(activeProcess)) {
            return -1;
        }
        if (!remoteName.equals(activeWebDavRemote) || activeWebDavPath == null) {
            return -1;
        }
        String normalizedDir = PinnedWebDavHelper.normalizePath(remoteName, dirPath);
        if (activeWebDavPath.equals("//" + remoteName)
                || normalizedDir.equals(activeWebDavPath)
                || normalizedDir.startsWith(activeWebDavPath + "/")) {
            return activeWebDavPort;
        }
        return -1;
    }

    @Nullable
    public static String getRelativePathForActiveWebDav(@Nullable String remoteName, @Nullable String filePath) {
        if (remoteName == null || filePath == null || activeWebDavPath == null) {
            return null;
        }
        if (activeWebDavPath.equals("//" + remoteName)) {
            return filePath;
        }
        String prefix = activeWebDavPath + "/";
        if (filePath.startsWith(prefix)) {
            return filePath.substring(prefix.length());
        }
        return null;
    }

    public static boolean isServingPinned(@NonNull Context context) {
        if (!PinnedWebDavHelper.isPinned(context)) {
            return false;
        }
        return isServingSame(
                PinnedWebDavHelper.getPinnedRemote(context),
                PinnedWebDavHelper.getPinnedPath(context),
                SERVE_WEBDAV,
                PinnedWebDavHelper.getPinnedPort(context),
                PinnedWebDavHelper.getAllowRemoteAccess(context),
                PinnedWebDavHelper.getUser(context),
                PinnedWebDavHelper.getPassword(context)
        );
    }

    private static void clearActiveState() {
        activeServeKey = null;
        activeWebDavRemote = null;
        activeWebDavPath = null;
        activeWebDavPort = -1;
        activeWebDavHasAuth = false;
        activeProcess = null;
        serveStarting = false;
    }

    private static String buildServeKey(
            String remoteName,
            String servePath,
            int protocol,
            int port,
            boolean allowRemoteAccess,
            String user,
            String password
    ) {
        String safeRemote = remoteName != null ? remoteName : "";
        String safePath = PinnedWebDavHelper.normalizePath(safeRemote, servePath);
        String safeUser = user != null ? user : "";
        String safePass = password != null ? password : "";
        return safeRemote + "|" + safePath + "|" + protocol + "|" + port + "|" + allowRemoteAccess + "|" + safeUser + "|" + safePass;
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        final RemoteItem remote = intent.getParcelableExtra(REMOTE_ARG);
        if (remote == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        final String servePath = PinnedWebDavHelper.normalizePath(remote.getName(), intent.getStringExtra(SERVE_PATH_ARG));
        final boolean showNotificationText = intent.getBooleanExtra(SHOW_NOTIFICATION_TEXT, false);
        final int protocol = intent.getIntExtra(SERVE_PROTOCOL, SERVE_HTTP);
        final int port = intent.getIntExtra(SERVE_PORT, 8080);
        final boolean allowRemoteAccess = intent.getBooleanExtra(ALLOW_REMOTE_ACCESS, false);
        final String authenticationUsername = intent.getStringExtra(AUTHENTICATION_USERNAME);
        final String authenticationPassword = intent.getStringExtra(AUTHENTICATION_PASSWORD);

        int pendingFlags = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pendingFlags = PendingIntent.FLAG_IMMUTABLE;
        }

        Intent cancelIntent = new Intent(this, ServeCancelAction.class);
        PendingIntent cancelPendingIntent = PendingIntent.getBroadcast(this, 0, cancelIntent, pendingFlags);

        String notificationTitle = (protocol == SERVE_WEBDAV)
                ? "WebDAV: " + PinnedWebDavHelper.getDisplayLabel(remote.getName(), servePath)
                : getString(R.string.streaming_service_notification_title);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_streaming)
                .setContentTitle(notificationTitle)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(R.drawable.ic_cancel_download, getString(R.string.cancel), cancelPendingIntent);

        if (showNotificationText) {
            Uri uri = Uri.parse("http://127.0.0.1:" + port);
            Intent webPageIntent = new Intent(Intent.ACTION_VIEW, uri);
            webPageIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            PendingIntent webPagePendingIntent = PendingIntent.getActivity(this, 0, webPageIntent, pendingFlags);
            builder.setContentIntent(webPagePendingIntent);
            builder.setContentText(allowRemoteAccess
                    ? getString(R.string.streaming_service_notification_content_lan, port)
                    : getString(R.string.streaming_service_notification_content, port));
        }

        // Promote to foreground immediately on the main thread (required on Android 12+/14+/15+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(PERSISTENT_NOTIFICATION_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(PERSISTENT_NOTIFICATION_ID, builder.build());
        }

        final int myGen = serveGeneration.incrementAndGet();
        stopServeProcess();

        final String serveKey = buildServeKey(
                remote.getName(),
                servePath,
                protocol,
                port,
                allowRemoteAccess,
                authenticationUsername,
                authenticationPassword
        );
        activeServeKey = serveKey;
        serveStarting = true;

        Thread worker = new Thread(() -> {
            try {
                Process proc;
                switch (protocol) {
                    case SERVE_FTP:
                        proc = rclone.serve(Rclone.SERVE_PROTOCOL_FTP, port, allowRemoteAccess, authenticationUsername, authenticationPassword, remote, servePath);
                        break;
                    case SERVE_WEBDAV:
                        proc = rclone.serve(Rclone.SERVE_PROTOCOL_WEBDAV, port, allowRemoteAccess, authenticationUsername, authenticationPassword, remote, servePath);
                        break;
                    case SERVE_DLNA:
                        proc = rclone.serve(Rclone.SERVE_PROTOCOL_DLNA, port, allowRemoteAccess, authenticationUsername, authenticationPassword, remote, servePath);
                        break;
                    case SERVE_HTTP:
                    default:
                        proc = rclone.serve(Rclone.SERVE_PROTOCOL_HTTP, port, allowRemoteAccess, authenticationUsername, authenticationPassword, remote, servePath);
                        break;
                }

                if (serveGeneration.get() != myGen) {
                    if (proc != null) {
                        proc.destroy();
                    }
                    return;
                }

                runningProcess = proc;
                activeProcess = proc;
                serveStarting = false;
                if (proc != null) {
                    activeServeKey = serveKey;
                    if (protocol == SERVE_WEBDAV) {
                        activeWebDavRemote = remote.getName();
                        activeWebDavPath = servePath;
                        activeWebDavPort = port;
                        boolean hasUser = authenticationUsername != null && !authenticationUsername.isEmpty();
                        boolean hasPass = authenticationPassword != null && !authenticationPassword.isEmpty();
                        activeWebDavHasAuth = hasUser || hasPass;
                    } else {
                        activeWebDavRemote = null;
                        activeWebDavPath = null;
                        activeWebDavPort = -1;
                        activeWebDavHasAuth = false;
                    }

                    try {
                        proc.waitFor();
                    } catch (InterruptedException e) {
                        FLog.e(TAG, "serve thread interrupted while waiting for process", e);
                        Thread.currentThread().interrupt();
                    }

                    try {
                        if (serveGeneration.get() == myGen && proc.exitValue() != 0) {
                            rclone.logErrorOutput(proc);
                        }
                    } catch (IllegalThreadStateException ignored) {
                        // Process still shutting down
                    }
                }
            } finally {
                if (serveGeneration.get() == myGen) {
                    clearActiveState();
                    stopForeground(true);
                    stopSelf(startId);
                }
            }
        }, "rclone-serve-" + myGen);
        serveThread = worker;
        worker.start();

        return START_NOT_STICKY;
    }

    private void stopServeProcess() {
        Process proc = runningProcess;
        runningProcess = null;
        if (proc != null) {
            proc.destroy();
        }
        Thread thread = serveThread;
        serveThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }
        clearActiveState();
    }

    @Override
    public void onTimeout(int startId) {
        serveGeneration.incrementAndGet();
        stopServeProcess();
        stopForeground(true);
        stopSelf(startId);
    }

    @Override
    public void onDestroy() {
        serveGeneration.incrementAndGet();
        stopServeProcess();
        super.onDestroy();
    }

    private void setNotificationChannel() {
        NotificationUtils.createNotificationChannel(this,
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
                getString(R.string.streaming_service_notification_channel_description)
        );
    }
}

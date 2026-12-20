package com.example.shiina.shell;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Surface;

// Resident service running as shell (uid 2000): the built-in phone helper
// launched over wireless debugging / USB script / su / Shizuku.
interface IShiinaShell {
    int createDisplay(in Surface surface, int width, int height, int dpi) = 1;
    void releaseDisplay(int displayId) = 2;
    // 0=started 1=user is using the app on the main screen 2=no entry 3=error
    int startApp(int displayId, String packageName) = 3;
    int topTaskId(int displayId) = 4;
    boolean moveTask(int taskId, int displayId) = 5;
    boolean injectKey(int displayId, int keyCode) = 6;
    boolean injectTap(int displayId, int x, int y) = 7;
    boolean setAudioMuted(String packageName, boolean muted) = 8;
    int restartApp(int displayId, String packageName) = 9;
    String getAudioMode(String packageName) = 10;
    boolean setAudioMode(String packageName, String mode) = 11;
    int displayOfTask(int taskId) = 12;
    String packageOfTask(int taskId) = 13;
    // Set the clipboard to plain text as shell (no "copied" overlay). 0=set 1=could not read original 2=error
    int setClipText(String text) = 14;
    boolean restoreClip() = 15;
    // Open a link or settings page; restricted to the allowlist in the helper impl.
    int startView(int displayId, String action, String uri, String packageName) = 17;
    int displayOfPackage(String packageName) = 18;
    String savedClipText() = 19;
    boolean restoreClipText(String original, String ours) = 20;
    // [uid, pid] of the helper process; the app verifies the binder belongs to it.
    int[] identity() = 21;
    // Undo this binding's changes (restore clipboard/audio, release virtual displays); helper keeps running.
    void releaseAll() = 22;
    // Connect to this app process's WebView devtools socket as shell; null when refused/unreachable.
    ParcelFileDescriptor openDevtoolsSocket(String name) = 23;
    // Run a command in a task display context; Bundle with exitCode/output.
    Bundle runSystemCommand(int displayId, String command) = 24;
    String topActivity(int displayId) = 25;
    // Send Ctrl+key (only Ctrl+A / Ctrl+V pass): 0=undelivered 1=full 2=partial
    int injectCtrlKey(int displayId, int keyCode) = 26;
    String listUsers() = 27;
    String listPackages(int userId) = 28;
    boolean isSystemPackage(String packageName) = 29;
    int startShare(int displayId, String packageName, String text) = 30;
    int watchMainScreen(int windowMs) = 31;
    Bundle mainArrivals(long sinceUptimeMs) = 32;
    int userOfTask(int taskId) = 33;
    boolean injectStroke(int displayId, in int[] xs, in int[] ys, in long[] times) = 34;
    int startSystemAction(int displayId, in Intent intent, in PendingIntent asShiina) = 35;
    // Run a setup command as shell (grants, accessibility list); Bundle with exitCode/output.
    Bundle runCommand(String command) = 36;
    // Should the helper revive the app after it is killed (1=revive 2=restore a11y first)?
    void setRestoreWish(int flags) = 37;
    Bundle appCopyUsers() = 38;
    int startAppInUser(int displayId, String packageName, int userId, boolean cold) = 39;
    int displayOfPackageInUser(String packageName, int userId) = 40;
    boolean wakeDevice() = 41;
    boolean dismissDeviceKeyguard() = 42;
    boolean enterDeviceCredential(int kind, in byte[] credential, int clear) = 43;
    String getAudioModeInUser(String packageName, int userId) = 44;
    boolean setAudioMutedInUser(String packageName, int userId, boolean muted) = 45;
    boolean setAudioModeInUser(String packageName, int userId, String mode) = 46;
    boolean visibleOnMainScreen(String packageName, int userId) = 47;
    Bundle finishDisplay(int displayId, in String[] keep, in String[] close) = 48;
    boolean revealDeviceCredential() = 49;
    // Type printable ASCII as key events on one virtual-screen task. 0=undelivered 1=full 2=partial
    int injectAsciiText(int displayId, int taskId, String packageName, String text) = 50;
    boolean revealDeviceCredentialTap(int x, int y) = 51;
    Bundle probeCallAudio(int mode) = 52;
    Bundle openCallAudio(int mode, IBinder owner) = 53;
    void stopCallAudio(IBinder owner) = 54;
    boolean flushCallAudio(IBinder owner) = 55;
    Bundle callAudioStats(IBinder owner) = 56;
    Bundle listFiles(String path, String afterName, int limit) = 57;
    Bundle openFile(String path) = 58;
    Bundle searchFiles(String path, String name, String extension, long modifiedAfter, long modifiedBefore, int maxDepth, int maxEntries, int timeoutMs) = 59;
    Bundle setDeviceFilePolicy(int protocol, String session, long revision, in String[] roots, in boolean[] recursive) = 60;
    int startShareFile(int displayId, String packageName, String uri, String mime, String text) = 61;
    boolean resizeDisplay(int displayId, in Surface surface, int width, int height, int dpi) = 62;
    @nullable int[] findTaskForPackage(String packageName, int userId, int displayId) = 63;
    @nullable String readClipText() = 64;
    @nullable ParcelFileDescriptor recordSystemAudio(int seconds, out Bundle info) = 65;
    // Helper running as root (Shizuku root mode): launch a shell helper that drops to shell first.
    boolean startShellHelper(String apkPath, String packageName, int appUid, String certPin, String nonce) = 66;
    boolean injectTouchEvent(int displayId, int action, long downTime, long eventTime, in int[] pointerIds, in float[] xs, in float[] ys) = 67;
    // Last key-inject outcome (see core KeyInjection): 0=unknown 1=ok 2=denied 3=not granted
    int keyInjectState() = 68;
    @nullable String[] audibleApps(int displayId, in String[] keys) = 69;
    boolean silencePlayers(String packageName, int userId) = 70;
    // Close the tasks open on one of Shiina's displays ("home": the display has no launcher).
    boolean homeDisplay(int displayId) = 71;
    // Whether this helper still owns [displayId]. The task-end finish releases
    // the display helper-side, so the app asks here before trusting a cached
    // id: false means the id is dead and must be rebuilt, true means alive.
    boolean isDisplayAlive(int displayId) = 72;
    void destroy() = 16777114;
}

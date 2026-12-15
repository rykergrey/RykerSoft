package com.rykersoft.updates;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.CheckBox;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Single-app updater. Only native code chooses the catalog, package and installer. */
public final class AppUpdates {
    private static final String FEED = "https://raw.githubusercontent.com/rykergrey/RykerSoft/main/registry.json";
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static boolean started;
    private static java.lang.ref.WeakReference<AlertDialog> visible = new java.lang.ref.WeakReference<>(null);

    private static AlertDialog panel() {
        return visible.get();
    }

    public static final class Provider extends FileProvider {}

    private static SharedPreferences prefs(Activity a) {
        return a.getSharedPreferences("app-updates", Context.MODE_PRIVATE);
    }

    public static void start(Activity a) {
        if (started) return;
        started = true;
        if (prefs(a).getBoolean("automatic", true)) check(a, true);
    }

    public static void open(Activity a) {
        if (panel() != null && panel().isShowing()) return;
        check(a, false);
    }

    private static boolean alive(Activity a) {
        return !a.isFinishing() && !a.isDestroyed();
    }

    private static AlertDialog.Builder dialog(Activity a, String text) {
        CheckBox toggle = new CheckBox(a);
        toggle.setText("Check automatically at startup");
        toggle.setChecked(prefs(a).getBoolean("automatic", true));
        toggle.setOnCheckedChangeListener((view, value) ->
            prefs(a).edit().putBoolean("automatic", value).apply());
        return new AlertDialog.Builder(a).setTitle("App updates").setMessage(text)
            .setView(toggle).setNegativeButton("Close", null);
    }

    private static void show(AlertDialog.Builder builder) {
        visible = new java.lang.ref.WeakReference<>(builder.show());
    }

    private static long code(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static void check(Activity a, boolean automatic) {
        if (!alive(a)) return;
        if (!automatic) show(dialog(a, "Checking for updates…"));
        AlertDialog pending = panel();
        worker.execute(() -> {
            String status = "";
            JSONObject update = null;
            try {
                PackageInfo installed = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
                status = "Installed " + installed.versionName + " (" + code(installed) + ")\n\n";
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                download(FEED, bytes, 8 * 1024 * 1024);
                JSONArray apps = new JSONObject(bytes.toString("UTF-8")).getJSONArray("apps");
                JSONObject entry = null;
                for (int i = 0; i < apps.length(); i++) {
                    JSONObject item = apps.getJSONObject(i);
                    if (a.getPackageName().equals(item.optString("packageName"))) entry = item;
                }
                if (entry == null) throw new IOException();
                if (entry.getLong("latestVersionCode") > code(installed)) {
                    status += "Available " + entry.getString("latestVersionName") + "\n"
                        + entry.optString("changelog").replace(" | ", "\n");
                    if (entry.optString("apkUrl").matches("https://github[.]com/rykergrey/RykerSoft-APKs/releases/download/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+[.]apk")
                            && entry.optString("apkSha256").matches("[a-fA-F0-9]{64}")) update = entry;
                    else status += "\nVerified download unavailable.";
                } else status += "You’re up to date.";
            } catch (Exception e) {
                status += "Couldn’t check the release catalog. Try again later.";
            }
            final String message = status;
            final JSONObject release = update;
            a.runOnUiThread(() -> {
                if (!alive(a)) return;
                if (automatic) {
                    if (release == null || (panel() != null && panel().isShowing()) || !a.hasWindowFocus()
                            || !prefs(a).getBoolean("automatic", true)) return;
                } else {
                    if (pending != panel() || !pending.isShowing()) return;
                    pending.dismiss();
                }
                AlertDialog.Builder b = dialog(a, message);
                if (release == null) b.setPositiveButton("Check again", (d, w) -> check(a, false));
                else b.setPositiveButton("Download and install", (d, w) -> install(a, release));
                show(b);
            });
        });
    }

    private static void download(String url, OutputStream out, int limit) throws IOException {
        URL target = new URL(url);
        for (int hop = 0; hop < 5; hop++) {
            String host = target.getHost();
            if (!"https".equals(target.getProtocol()) || !(host.equals("github.com")
                    || host.equals("raw.githubusercontent.com") || host.equals("release-assets.githubusercontent.com")
                    || host.equals("objects.githubusercontent.com"))) throw new IOException();
            HttpURLConnection connection = (HttpURLConnection) target.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setUseCaches(false);
            try {
                int response = connection.getResponseCode();
                if (response >= 300 && response <= 399) {
                    target = new URL(target, connection.getHeaderField("Location"));
                    continue;
                }
                if (response != 200) throw new IOException();
                try (InputStream input = connection.getInputStream()) {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = input.read(buffer)) != -1;) {
                        if ((limit -= n) < 0) throw new IOException();
                        out.write(buffer, 0, n);
                    }
                }
                return;
            } finally { connection.disconnect(); }
        }
        throw new IOException();
    }

    private static void install(Activity a, JSONObject release) {
        PackageManager pm = a.getPackageManager();
        if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
            show(dialog(a, "Allow installs from this app, then return and choose Download and install again.")
                .setPositiveButton("Open settings", (d, w) -> {
                    try { a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + a.getPackageName()))); }
                    catch (RuntimeException e) { show(dialog(a, "Open Android Settings to allow installs from this app.")); }
                }));
            return;
        }
        show(dialog(a, "Downloading and verifying…\nClose to skip installation."));
        AlertDialog pending = panel();
        worker.execute(() -> {
            File folder = new File(a.getCacheDir(), "ryker-updates");
            File file = new File(folder, "release.apk");
            try {
                folder.mkdirs();
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                try (OutputStream out = new java.security.DigestOutputStream(new FileOutputStream(file), hash)) {
                    download(release.getString("apkUrl"), out, 512 * 1024 * 1024);
                }
                StringBuilder hex = new StringBuilder();
                for (byte value : hash.digest()) hex.append(String.format("%02x", value & 255));
                if (!hex.toString().equalsIgnoreCase(release.getString("apkSha256"))) throw new IOException();
                PackageInfo original = pm.getPackageInfo(a.getPackageName(), PackageManager.GET_SIGNATURES);
                PackageInfo next = pm.getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNATURES);
                if (next == null || !original.packageName.equals(next.packageName)
                        || code(next) != release.getLong("latestVersionCode") || code(next) <= code(original)
                        || next.signatures == null || next.signatures.length == 0
                        || !Arrays.equals(original.signatures, next.signatures)) throw new IOException();
                Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".updates", file);
                a.runOnUiThread(() -> {
                    if (!alive(a) || pending != panel() || !pending.isShowing()) return;
                    pending.dismiss();
                    try {
                        a.startActivity(new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    } catch (RuntimeException e) { show(dialog(a, "Android couldn’t open the installer.")); }
                });
            } catch (Exception e) {
                file.delete();
                a.runOnUiThread(() -> {
                    if (alive(a) && pending == panel() && pending.isShowing()) {
                        pending.dismiss();
                        show(dialog(a, "Download or verification failed. Nothing was installed.")
                            .setPositiveButton("Retry", (d, w) -> check(a, false)));
                    }
                });
            }
        });
    }
}

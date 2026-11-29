package com.limelight.utils;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.preference.PreferenceManager;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import android.widget.Toast;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.computers.IdentityManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Settings > Debug logging, the Android counterpart of our Qt client's debug mode
 * (alantian/moonlight-qt app/diagnostics): the persisted toggle (same key as Qt,
 * "debuglogging", default off), a private log file while it is on, and a redacted
 * ZIP export shared through the system share sheet.
 *
 * Off: nothing is written to disk and the only effect is LimeLog's (always-on)
 * redaction of secrets.
 */
public final class DebugLogs {
    public static final String PREF_KEY = "debuglogging";

    // Number of most recent process logs included in an export (and kept on disk)
    private static final int LOG_COUNT = 5;
    // Per-file cap, as Qt's debug mode
    private static final long MAX_FILE_BYTES = 32L * 1024 * 1024;
    private static final String LOG_DIR = "logs";
    private static final String EXPORT_DIR = "log-export";

    private static volatile boolean enabled;
    private static Context appContext;
    private static FileLogHandler fileHandler;
    private static boolean exporting;

    // Keep a strong reference: SharedPreferences holds listeners weakly
    private static final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (prefs, key) -> {
        if (PREF_KEY.equals(key)) {
            apply(prefs.getBoolean(PREF_KEY, false));
        }
    };

    private DebugLogs() {}

    public static boolean isEnabled() {
        return enabled;
    }

    /** Called once per process (DebugLogsProvider.onCreate runs before any activity or service). */
    public static synchronized void init(Context context) {
        if (appContext != null) {
            return;
        }
        appContext = context.getApplicationContext();
        LogRedactor.setUniqueId(IdentityManager.peekUniqueId(appContext));
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        prefs.registerOnSharedPreferenceChangeListener(prefListener);
        apply(prefs.getBoolean(PREF_KEY, false));
    }

    private static synchronized void apply(boolean on) {
        if (on == enabled) {
            return;
        }
        if (on) {
            File dir = logDir();
            if (dir != null && (dir.isDirectory() || dir.mkdirs())) {
                pruneLogs(dir, LOG_COUNT - 1);
                File file = new File(dir, "Moonlight-" + timestamp() + ".log");
                try {
                    fileHandler = new FileLogHandler(file);
                    LimeLog.getLogger().addHandler(fileHandler);
                } catch (IOException e) {
                    fileHandler = null;
                }
            }
            enabled = true;
            LimeLog.info("Debug logging enabled: " + buildDescription() + ", Android " + Build.VERSION.RELEASE +
                    " (API " + Build.VERSION.SDK_INT + "), " + Build.MANUFACTURER + " " + Build.MODEL);
        }
        else {
            LimeLog.info("Debug logging disabled");
            enabled = false;
            if (fileHandler != null) {
                LimeLog.getLogger().removeHandler(fileHandler);
                fileHandler.close();
                fileHandler = null;
            }
        }
    }

    // App-private and excluded from backups
    private static File logDir() {
        return appContext == null ? null : new File(appContext.getNoBackupFilesDir(), LOG_DIR);
    }

    static File exportDir(Context context) {
        return new File(context.getCacheDir(), EXPORT_DIR);
    }

    private static String timestamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }

    private static String buildDescription() {
        return "Moonlight " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ", " +
                BuildConfig.BUILD_TYPE + (BuildConfig.ROOT_BUILD ? ", root" : "") + ")";
    }

    private static File[] newestLogs(File dir) {
        File[] files = dir.listFiles((d, name) -> name.startsWith("Moonlight-") && name.endsWith(".log"));
        if (files == null) {
            return new File[0];
        }
        // Names sort by time; newest first
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        return files;
    }

    private static void pruneLogs(File dir, int keep) {
        File[] files = newestLogs(dir);
        for (int i = keep; i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    /** Writes the (already redacted) LimeLog lines to the current debug log file. */
    private static final class FileLogHandler extends Handler {
        private final Writer writer;
        private final SimpleDateFormat format = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
        private long bytesWritten;
        private boolean full;

        FileLogHandler(File file) throws IOException {
            writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8);
        }

        @Override
        public synchronized void publish(LogRecord record) {
            if (full || record == null) {
                return;
            }
            String line = format.format(new Date(record.getMillis())) + " " + levelName(record.getLevel()) +
                    " [" + Thread.currentThread().getName() + "] " + record.getMessage() + "\n";
            try {
                if (bytesWritten + line.length() >= MAX_FILE_BYTES) {
                    full = true;
                    line = "Log size limit reached!\n";
                }
                writer.write(line);
                // Flush every line so a crash does not lose the end of the log
                writer.flush();
                bytesWritten += line.length();
            } catch (IOException ignored) {
            }
        }

        private static String levelName(Level level) {
            if (level == Level.SEVERE) return "E";
            if (level == Level.WARNING) return "W";
            return "I";
        }

        @Override
        public synchronized void flush() {
            try {
                writer.flush();
            } catch (IOException ignored) {
            }
        }

        @Override
        public synchronized void close() {
            try {
                writer.close();
            } catch (IOException ignored) {
            }
            full = true;
        }
    }

    /** Plain-text environment summary included in exported ZIPs. */
    static String systemInfo(Context context) {
        StringBuilder s = new StringBuilder();
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        s.append("Moonlight system information\n");
        s.append("Generated: ").append(iso.format(new Date())).append("\n\n");
        s.append("Build: ").append(buildDescription()).append(", ").append(BuildConfig.APPLICATION_ID).append("\n");
        s.append("OS: Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            s.append(", security patch ").append(Build.VERSION.SECURITY_PATCH);
        }
        s.append(")\n");
        s.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(", ").append(Build.HARDWARE).append(")\n");
        s.append("ABIs: ").append(TextUtils.join(", ", Build.SUPPORTED_ABIS)).append("\n");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            s.append("SoC: ").append(Build.SOC_MANUFACTURER).append(" ").append(Build.SOC_MODEL).append("\n");
        }

        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            Display display = wm.getDefaultDisplay();
            DisplayMetrics metrics = new DisplayMetrics();
            display.getRealMetrics(metrics);
            s.append("Display: ").append(metrics.widthPixels).append("x").append(metrics.heightPixels)
                    .append(" @").append(display.getRefreshRate()).append(" Hz, ").append(metrics.densityDpi).append(" dpi");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && display.getHdrCapabilities() != null) {
                s.append(", HDR types ").append(Arrays.toString(display.getHdrCapabilities().getSupportedHdrTypes()));
            }
            s.append("\n");
        }

        s.append("Debug mode: ").append(enabled ? "on" : "off").append("\n");
        s.append("Log file: ").append(enabled && fileHandler != null ? "yes (private app storage)" : "(logcat only)").append("\n");

        s.append("\nNotes: logs are redacted for export (host IP addresses replaced with <ip#N>, MAC addresses replaced with <mac#N>, pairing data, session keys, client unique id and tokens removed).\n");
        s.append("logcat.txt holds this process's log since it started (system log buffer, may be truncated); Moonlight-*.log are the debug log files of the most recent runs.\n");
        return s.toString();
    }

    // This process's logcat (apps can read their own log lines without a permission),
    // copied to a file so the export can read it twice without holding it in memory
    private static File readLogcat(File dir) throws IOException {
        String[] cmd = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ?
                new String[] {"logcat", "-d", "-v", "threadtime", "--pid=" + Process.myPid()} :
                new String[] {"logcat", "-d", "-v", "threadtime"};
        File file = new File(dir, "logcat.tmp");
        java.lang.Process p = null;
        try (OutputStream out = new FileOutputStream(file)) {
            try {
                p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                p.getOutputStream().close();
                copyCapped(p.getInputStream(), out);
            } catch (IOException e) {
                out.write(("Unable to read logcat: " + e.getMessage() + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
        return file;
    }

    private static final byte[] TRUNCATED = "\n[export: truncated at 32 MB]\n".getBytes(StandardCharsets.UTF_8);

    private static void copyCapped(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            int take = (int) Math.min(n, MAX_FILE_BYTES - total);
            out.write(buf, 0, take);
            total += take;
            if (take < n) {
                out.write(TRUNCATED);
                break;
            }
        }
    }

    // The first MAX_FILE_BYTES of a file, plus the truncation note if it is longer
    private static LogRedactor.Source cappedFile(final File file) {
        return () -> {
            final InputStream in = new FileInputStream(file);
            final long length = file.length();
            InputStream capped = new InputStream() {
                private long remaining = Math.min(length, MAX_FILE_BYTES);
                private int noteIndex = length > MAX_FILE_BYTES ? 0 : TRUNCATED.length;

                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : (one[0] & 0xFF);
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (len == 0) {
                        return 0;
                    }
                    if (remaining > 0) {
                        int n = in.read(b, off, (int) Math.min(len, remaining));
                        if (n > 0) {
                            remaining -= n;
                            return n;
                        }
                        remaining = 0;
                    }
                    if (noteIndex < TRUNCATED.length) {
                        int n = Math.min(len, TRUNCATED.length - noteIndex);
                        System.arraycopy(TRUNCATED, noteIndex, b, off, n);
                        noteIndex += n;
                        return n;
                    }
                    return -1;
                }

                @Override
                public void close() throws IOException {
                    in.close();
                }
            };
            return new InputStreamReader(capped, StandardCharsets.UTF_8);
        };
    }

    private static void addEntry(ZipOutputStream zip, String name, LogRedactor.Source source) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        // Not closed: closing it would close the ZIP stream
        Writer writer = new OutputStreamWriter(zip, StandardCharsets.UTF_8);
        LogRedactor.redactForExport(source, writer);
        writer.flush();
        zip.closeEntry();
    }

    /** Builds Moonlight-logs-&lt;time&gt;.zip (system info + newest debug logs + logcat, redacted) and opens the share sheet. */
    public static void exportLogs(final Activity activity) {
        synchronized (DebugLogs.class) {
            if (exporting) {
                return;
            }
            exporting = true;
        }
        final Context context = activity.getApplicationContext();
        final String info;
        try {
            init(context);
            info = systemInfo(activity);
            Toast.makeText(activity, R.string.debug_logs_exporting, Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            synchronized (DebugLogs.class) {
                exporting = false;
            }
            throw e;
        }

        new Thread(() -> {
            File zipFile = null;
            String error = null;
            int logs = 0;
            File logcat = null;
            try {
                // LimeLog's file handler flushes every line, so the debug logs are complete on disk
                File dir = exportDir(context);
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("unable to create " + EXPORT_DIR);
                }
                // Only the newest export is kept
                File[] old = dir.listFiles();
                if (old != null) {
                    for (File f : old) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
                logcat = readLogcat(dir);
                zipFile = new File(dir, "Moonlight-logs-" + timestamp() + ".zip");
                try (OutputStream os = new FileOutputStream(zipFile);
                     ZipOutputStream zip = new ZipOutputStream(os)) {
                    addEntry(zip, "system-info.txt", () -> new StringReader(info));
                    File logDir = logDir();
                    if (logDir != null) {
                        File[] files = newestLogs(logDir);
                        for (int i = 0; i < files.length && i < LOG_COUNT; i++) {
                            if (!files[i].canRead()) {
                                continue;
                            }
                            addEntry(zip, files[i].getName(), cappedFile(files[i]));
                            logs++;
                        }
                    }
                    // Already capped (and marked) while copying
                    final File logcatFile = logcat;
                    addEntry(zip, "logcat.txt", () -> new InputStreamReader(new FileInputStream(logcatFile), StandardCharsets.UTF_8));
                }
            } catch (Throwable e) {
                error = e.getMessage() != null ? e.getMessage() : e.toString();
                zipFile = null;
            } finally {
                if (logcat != null) {
                    //noinspection ResultOfMethodCallIgnored
                    logcat.delete();
                }
            }

            final File result = zipFile;
            final String failure = error;
            final int logCount = logs;
            try {
                activity.runOnUiThread(() -> {
                    try {
                        if (activity.isFinishing() || activity.isDestroyed()) {
                            return;
                        }
                        if (failure != null || result == null) {
                            Toast.makeText(activity, activity.getString(R.string.debug_logs_export_failed, failure), Toast.LENGTH_LONG).show();
                            return;
                        }
                        share(activity, result, logCount);
                    } finally {
                        synchronized (DebugLogs.class) {
                            exporting = false;
                        }
                    }
                });
            } catch (Throwable e) {
                synchronized (DebugLogs.class) {
                    exporting = false;
                }
            }
        }).start();
    }

    private static void share(Activity activity, File zip, int logCount) {
        Uri uri = DebugLogsProvider.uriFor(zip.getName());
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/zip");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.putExtra(Intent.EXTRA_SUBJECT, zip.getName());
        send.setClipData(ClipData.newRawUri(zip.getName(), uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(Intent.createChooser(send,
                    activity.getString(R.string.debug_logs_share_title, logCount)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, R.string.debug_logs_no_share_target, Toast.LENGTH_LONG).show();
        }
    }
}

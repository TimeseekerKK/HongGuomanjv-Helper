package com.hg.assist;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import io.github.libxposed.api.XposedInterface;

/**
 * Logcat + Xposed module log + three files:
 * private files dir, app external files dir, and (opt-in via log_public=1) a user-visible
 * copy in Downloads/HgAssist.
 */
final class Log2 {
    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 512L * 1024L;
    private static final int MAX_MEMORY = 128 * 1024;
    private static final String SHARED_NAME = "hgassist.log";
    private static final String SHARED_DIR = "HgAssist";
    private static volatile File privateFile;
    private static volatile File externalFile;
    private static volatile File directSharedFile = sharedFileCandidate();
    private static volatile Uri mediaUri;
    private static volatile boolean directSharedOk = true;
    private static volatile Context app;
    private static volatile XposedInterface xposed;
    private static final StringBuilder BUF = new StringBuilder();

    private Log2() {
    }

    private static File sharedFileCandidate() {
        try {
            return new File(Environment.getExternalStorageDirectory(),
                    "Download/" + SHARED_DIR + "/" + SHARED_NAME);
        } catch (Throwable t) {
            return null;
        }
    }

    static void setXposed(XposedInterface xposedInterface) {
        xposed = xposedInterface;
    }

    static void setContext(Context context) {
        app = context;
        try {
            privateFile = new File(context.getFilesDir(), "hgassist.log");
        } catch (Throwable ignored) {
        }
        try {
            File ext = context.getExternalFilesDir(null);
            if (ext != null) externalFile = new File(ext, "hgassist.log");
        } catch (Throwable ignored) {
        }
        try {
            File pub = new File(Environment.getExternalStorageDirectory(),
                    "Download/" + SHARED_DIR);
            directSharedFile = new File(pub, SHARED_NAME);
        } catch (Throwable ignored) {
        }
    }

    /** Public (shared storage) logging is off unless log_public=1 is configured. */
    static boolean publicLogEnabled() {
        return Config.bool("log_public", false);
    }

    static String sharedPath() {
        return "/sdcard/Download/" + SHARED_DIR + "/" + SHARED_NAME;
    }

    static void i(String msg) {
        write("I", msg);
    }

    static void w(String msg) {
        write("W", msg);
    }

    static void e(String msg, Throwable t) {
        write("E", msg + (t == null ? "" : " " + t));
    }

    private static void write(String level, String msg) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                + " pid=" + android.os.Process.myPid()
                + " " + Thread.currentThread().getName()
                + " " + level + " " + (msg == null ? "null" : msg);
        int priority = "E".equals(level) ? Log.ERROR : ("W".equals(level) ? Log.WARN : Log.INFO);
        try {
            Log.println(priority, T.TAG, line);
        } catch (Throwable ignored) {
        }
        XposedInterface xi = xposed;
        if (xi != null) {
            try {
                xi.log(priority, T.TAG, line);
            } catch (Throwable ignored) {
            }
        }
        synchronized (LOCK) {
            BUF.append(line).append('\n');
            if (BUF.length() > MAX_MEMORY) {
                BUF.delete(0, BUF.length() - MAX_MEMORY);
            }
            append(privateFile, line, true);
            append(externalFile, line, true);
            appendShared(line);
        }
    }

    private static void append(File f, String line, boolean rotate) {
        if (f == null) return;
        try {
            if (rotate && f.length() > MAX_BYTES) {
                File old = new File(f.getParentFile(), f.getName() + ".1");
                if (old.exists()) old.delete();
                f.renameTo(old);
            }
            try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8")) {
                w.write(line);
                w.write('\n');
            }
        } catch (Throwable ignored) {
        }
    }

    private static void appendShared(String line) {
        if (!publicLogEnabled()) return;
        if (!directSharedOk) {
            appendViaMediaStore(line);
            return;
        }
        File f = directSharedFile;
        if (f != null) {
            try {
                File dir = f.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8")) {
                    w.write(line);
                    w.write('\n');
                }
                return;
            } catch (Throwable t) {
                directSharedOk = false;
            }
        }
        appendViaMediaStore(line);
    }

    private static void appendViaMediaStore(String line) {
        Context c = app;
        if (c == null || Build.VERSION.SDK_INT < 29) return;
        try {
            Uri uri = mediaUri;
            if (uri == null) {
                uri = findOrCreateMedia(c);
                mediaUri = uri;
            }
            if (uri == null) return;
            try {
            try (OutputStreamWriter w = new OutputStreamWriter(
                    c.getContentResolver().openOutputStream(uri, "wa"), "UTF-8")) {
                    w.write(line);
                    w.write('\n');
                }
            } catch (Throwable t) {
                mediaUri = null;
                Uri retry = findOrCreateMedia(c);
                mediaUri = retry;
                if (retry == null) return;
                try (OutputStreamWriter w = new OutputStreamWriter(
                        c.getContentResolver().openOutputStream(retry, "w"), "UTF-8")) {
                    w.write(BUF.toString());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Uri findOrCreateMedia(Context context) {
        ContentResolver cr = context.getContentResolver();
        Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        String selection = MediaStore.Downloads.DISPLAY_NAME + "=? AND "
                + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
        String[] args = {SHARED_NAME, "Download/" + SHARED_DIR + "%"};
        Cursor cursor = null;
        try {
            cursor = cr.query(collection, new String[]{MediaStore.Downloads._ID},
                    selection, args, null);
            if (cursor != null && cursor.moveToFirst()) {
                long id = cursor.getLong(0);
                return Uri.withAppendedPath(collection, String.valueOf(id));
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) try {
                cursor.close();
            } catch (Throwable ignored) {
            }
        }
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, SHARED_NAME);
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            values.put(MediaStore.Downloads.RELATIVE_PATH, "Download/" + SHARED_DIR);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = cr.insert(collection, values);
            if (uri != null) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, done, null, null);
            }
            return uri;
        } catch (Throwable t) {
            return null;
        }
    }
}

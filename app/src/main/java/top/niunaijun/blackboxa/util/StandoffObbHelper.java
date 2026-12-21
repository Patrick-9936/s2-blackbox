package top.niunaijun.blackboxa.util;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standoff 2 OBB copy helper for BlackBox.
 *
 * Destination: /storage/emulated/0/SdCard/Android/obb/com.axlebolt.standoff2/
 * Expected file: main.*.com.axlebolt.standoff2.obb
 *
 * Flow:
 * 1) If the OBB is already present -> Toast "OBB already installed".
 * 2) If a readable copy exists in the legacy Android/obb path -> copy directly.
 * 3) Otherwise launch SAF ACTION_OPEN_DOCUMENT_TREE at Android/obb/com.axlebolt.standoff2,
 *    walk the returned tree recursively and copy the first matching OBB.
 */
public final class StandoffObbHelper {

    private static final String TAG = "StandoffObbHelper";

    public static final String STANDOFF_PACKAGE = "com.axlebolt.standoff2";
    public static final int REQUEST_CODE_OBB_FIX = 20482;

    private static final String OBB_PREFIX = "main.";
    private static final String OBB_SUFFIX = ".com.axlebolt.standoff2.obb";
    private static final String DEFAULT_OBB_NAME = "main.203992.com.axlebolt.standoff2.obb";

    private static final String INITIAL_TREE_URI =
            "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fobb%2Fcom.axlebolt.standoff2";

    private static final int MAX_TREE_DEPTH = 6;
    private static final int MAX_TREE_ENTRIES = 4000;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean sCopying = new AtomicBoolean(false);

    private StandoffObbHelper() {
    }

    public static File getDestinationDir() {
        File ext = Environment.getExternalStorageDirectory();
        return new File(ext, "SdCard/Android/obb/" + STANDOFF_PACKAGE);
    }

    public static boolean isObbReady() {
        try {
            return findObbFile(getDestinationDir()) != null;
        } catch (Throwable t) {
            Log.w(TAG, "isObbReady failed: " + t);
            return false;
        }
    }

    private static boolean isObbName(String name) {
        if (name == null) {
            return false;
        }
        int middleLen = name.length() - OBB_PREFIX.length() - OBB_SUFFIX.length();
        return middleLen > 0 && name.startsWith(OBB_PREFIX) && name.endsWith(OBB_SUFFIX);
    }

    private static File findObbFile(File dir) {
        if (dir == null) {
            return null;
        }
        try {
            if (!dir.exists() || !dir.isDirectory()) {
                return null;
            }
            File[] files = dir.listFiles();
            if (files == null) {
                return null;
            }
            for (File file : files) {
                if (file != null && file.isFile() && file.length() > 0 && isObbName(file.getName())) {
                    return file;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "findObbFile failed: " + t);
        }
        return null;
    }

    /**
     * Starts the OBB copy flow. Shows the SAF folder picker when a direct copy is
     * not possible. The activity must forward onActivityResult to
     * {@link #handleActivityResult(Activity, int, int, Intent)}.
     */
    public static void requestObbFix(final Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            if (isObbReady()) {
                toast(activity, "OBB already installed");
                return;
            }
            if (sCopying.get()) {
                toast(activity, "OBB copy already in progress...");
                return;
            }

            // 1) Direct copy if the legacy location happens to be readable
            //    (Android 10 and below, or some OEMs / file managers).
            File legacyDir = new File(Environment.getExternalStorageDirectory(),
                    "Android/obb/" + STANDOFF_PACKAGE);
            final File direct = findObbFile(legacyDir);
            if (direct != null && direct.canRead()) {
                startDirectCopy(activity, direct);
                return;
            }

            // 2) SAF folder picker, initial location = Android/obb/com.axlebolt.standoff2.
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(INITIAL_TREE_URI));
            }
            try {
                activity.startActivityForResult(intent, REQUEST_CODE_OBB_FIX);
            } catch (ActivityNotFoundException e) {
                Log.w(TAG, "SAF picker with initial URI failed, retrying plain", e);
                Intent plain = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                plain.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try {
                    activity.startActivityForResult(plain, REQUEST_CODE_OBB_FIX);
                } catch (Throwable t) {
                    Log.e(TAG, "no document tree picker available", t);
                    toast(activity, "No file picker available on this device");
                }
            } catch (Throwable t) {
                Log.e(TAG, "failed to launch SAF picker", t);
                toast(activity, "Failed to open folder picker: " + t.getMessage());
            }
        } catch (Throwable t) {
            Log.e(TAG, "requestObbFix failed", t);
            toast(activity, "OBB fix failed: " + t.getMessage());
        }
    }

    /**
     * Forward MainActivity.onActivityResult here.
     *
     * @return true if this helper handled the result code.
     */
    public static boolean handleActivityResult(final Activity activity, int requestCode,
            int resultCode, Intent data) {
        if (requestCode != REQUEST_CODE_OBB_FIX) {
            return false;
        }
        if (activity == null) {
            return true;
        }
        try {
            if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
                toast(activity, "OBB copy cancelled");
                return true;
            }
            final Uri treeUri = data.getData();
            final ContentResolver resolver = activity.getContentResolver();
            final Context appContext = activity.getApplicationContext() != null
                    ? activity.getApplicationContext() : activity;

            try {
                resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable t) {
                Log.w(TAG, "takePersistableUriPermission failed (continuing): " + t);
            }

            if (isObbReady()) {
                toast(activity, "OBB already installed");
                return true;
            }
            if (!sCopying.compareAndSet(false, true)) {
                toast(activity, "OBB copy already in progress...");
                return true;
            }

            toast(activity, "Looking for Standoff 2 OBB...");

            Thread worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    String message;
                    try {
                        message = copyFromTree(resolver, treeUri, appContext);
                    } catch (Throwable t) {
                        Log.e(TAG, "copyFromTree failed", t);
                        message = "OBB copy failed: " + t.getMessage();
                    } finally {
                        sCopying.set(false);
                    }
                    final String result = message;
                    UI.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appContext, result, Toast.LENGTH_LONG).show();
                        }
                    });
                    Log.i(TAG, "OBB flow result: " + result);
                }
            }, "StandoffObbCopy");
            worker.start();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "handleActivityResult failed", t);
            if (sCopying.get()) {
                sCopying.set(false);
            }
            toast(activity, "OBB copy failed: " + t.getMessage());
            return true;
        }
    }

    private static void startDirectCopy(final Activity activity, final File source) {
        if (!sCopying.compareAndSet(false, true)) {
            toast(activity, "OBB copy already in progress...");
            return;
        }
        final Context appContext = activity.getApplicationContext() != null
                ? activity.getApplicationContext() : activity;
        toast(activity, "Copying OBB from Android/obb...");

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                String message;
                try {
                    message = copyFromFile(source);
                } catch (Throwable t) {
                    Log.e(TAG, "direct OBB copy failed", t);
                    message = "OBB copy failed: " + t.getMessage();
                } finally {
                    sCopying.set(false);
                }
                final String result = message;
                UI.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(appContext, result, Toast.LENGTH_LONG).show();
                    }
                });
                Log.i(TAG, "Direct OBB flow result: " + result);
            }
        }, "StandoffObbCopy");
        worker.start();
    }

    private static String copyFromTree(ContentResolver resolver, Uri treeUri, Context appContext) {
        FoundObb found = null;
        try {
            if (DocumentsContract.isDocumentUri(appContext, treeUri)) {
                FoundObb single = querySingleDocument(resolver, treeUri);
                if (single != null && isObbName(single.name)) {
                    found = single;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "document uri probe failed: " + t);
        }

        if (found == null) {
            String rootDocId = null;
            try {
                rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
            } catch (Throwable t) {
                try {
                    rootDocId = DocumentsContract.getDocumentId(treeUri);
                } catch (Throwable t2) {
                    Log.w(TAG, "cannot resolve document id from tree uri: " + treeUri, t2);
                }
            }
            if (rootDocId != null) {
                int[] counter = new int[] { 0 };
                found = searchTree(resolver, treeUri, rootDocId, 0, counter);
            }
        }

        if (found == null) {
            // Fallback: maybe the user granted MANAGE_EXTERNAL_STORAGE and the obb is in a readable legacy location.
            File fallback = findObbInLegacyLocations();
            if (fallback != null && fallback.canRead()) {
                try {
                    return copyFromFile(fallback);
                } catch (Throwable t) {
                    Log.e(TAG, "copyFromFile failed", t);
                    return "OBB copy failed: " + t.getMessage();
                }
            }
            return "OBB file not found (expected main.*.com.axlebolt.standoff2.obb)";
        }

        try {
            return copyFromUri(resolver, found);
        } catch (Throwable t) {
            Log.e(TAG, "copyFromUri failed", t);
            return "OBB copy failed: " + t.getMessage();
        }
    }

    private static File findObbInLegacyLocations() {
        try {
            File ext = Environment.getExternalStorageDirectory();
            File[] dirs = new File[] {
                    new File(ext, "Android/obb/" + STANDOFF_PACKAGE),
                    new File(ext, "Download"),
                    new File(ext, "Download/" + STANDOFF_PACKAGE),
                    getDestinationDir()
            };
            for (File dir : dirs) {
                File obb = findObbFile(dir);
                if (obb != null && obb.canRead()) {
                    return obb;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "legacy location scan failed: " + t);
        }
        return null;
    }

    private static FoundObb searchTree(ContentResolver resolver, Uri treeUri,
            String parentDocId, int depth, int[] counter) {
        if (depth > MAX_TREE_DEPTH || counter[0] > MAX_TREE_ENTRIES) {
            return null;
        }
        Cursor cursor = null;
        List<String> subDirs = new ArrayList<>();
        try {
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
            String[] projection = new String[] {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
            };
            cursor = resolver.query(childrenUri, projection, null, null, null);
            if (cursor == null) {
                return null;
            }
            int idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            int sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);

            while (cursor.moveToNext()) {
                counter[0]++;
                if (counter[0] > MAX_TREE_ENTRIES) {
                    break;
                }
                String docId = idIdx >= 0 && !cursor.isNull(idIdx) ? cursor.getString(idIdx) : null;
                String name = nameIdx >= 0 && !cursor.isNull(nameIdx) ? cursor.getString(nameIdx) : null;
                String mime = mimeIdx >= 0 && !cursor.isNull(mimeIdx) ? cursor.getString(mimeIdx) : null;
                long size = sizeIdx >= 0 && !cursor.isNull(sizeIdx) ? cursor.getLong(sizeIdx) : -1L;
                if (docId == null) {
                    continue;
                }
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if (!isDir && isObbName(name)) {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    Log.i(TAG, "found OBB in tree: " + name + " size=" + size);
                    return new FoundObb(docUri, name, size);
                }
                if (isDir) {
                    subDirs.add(docId);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "tree query failed at depth " + depth + ": " + t);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }

        for (String subDir : subDirs) {
            if (counter[0] > MAX_TREE_ENTRIES) {
                break;
            }
            FoundObb found = searchTree(resolver, treeUri, subDir, depth + 1, counter);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static FoundObb querySingleDocument(ContentResolver resolver, Uri docUri) {
        Cursor cursor = null;
        try {
            String[] projection = new String[] {
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
            };
            cursor = resolver.query(docUri, projection, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                String name = nameIdx >= 0 && !cursor.isNull(nameIdx) ? cursor.getString(nameIdx) : null;
                String mime = mimeIdx >= 0 && !cursor.isNull(mimeIdx) ? cursor.getString(mimeIdx) : null;
                long size = sizeIdx >= 0 && !cursor.isNull(sizeIdx) ? cursor.getLong(sizeIdx) : -1L;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    return null;
                }
                return new FoundObb(docUri, name, size);
            }
        } catch (Throwable t) {
            Log.w(TAG, "querySingleDocument failed: " + t);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static String copyFromUri(ContentResolver resolver, FoundObb found) throws Exception {
        if (found.size > 0) {
            long usable = getDestinationDir().getUsableSpace();
            if (usable > 0 && usable < found.size + 16L * 1024L * 1024L) {
                return "Not enough free space for OBB (" + (found.size / (1024 * 1024))
                        + " MB needed)";
            }
        }
        InputStream in = resolver.openInputStream(found.uri);
        if (in == null) {
            return "Cannot open source OBB";
        }
        try {
            return writeToDestination(in, isObbName(found.name) ? found.name : DEFAULT_OBB_NAME);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String copyFromFile(File source) throws Exception {
        if (source == null || !source.isFile() || !source.canRead()) {
            return "Cannot read source OBB";
        }
        long usable = getDestinationDir().getUsableSpace();
        long length = source.length();
        if (usable > 0 && length > 0 && usable < length + 16L * 1024L * 1024L) {
            return "Not enough free space for OBB (" + (length / (1024 * 1024)) + " MB needed)";
        }
        InputStream in = new FileInputStream(source);
        try {
            return writeToDestination(in, isObbName(source.getName()) ? source.getName() : DEFAULT_OBB_NAME);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String writeToDestination(InputStream in, String fileName) throws Exception {
        File destDir = getDestinationDir();
        if (!destDir.exists() && !destDir.mkdirs()) {
            return "Cannot create destination folder: " + destDir.getAbsolutePath();
        }
        if (!destDir.isDirectory()) {
            return "Destination is not a folder: " + destDir.getAbsolutePath();
        }
        File dest = new File(destDir, fileName);
        File tmp = new File(destDir, fileName + ".part");

        OutputStream out = null;
        long total = 0L;
        try {
            out = new FileOutputStream(tmp);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (read > 0) {
                    out.write(buffer, 0, read);
                    total += read;
                }
            }
            out.flush();
            try {
                ((FileOutputStream) out).getFD().sync();
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
            out = null;
            tmp.delete();
            throw t instanceof Exception ? (Exception) t : new Exception(t);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }

        if (total <= 0L) {
            tmp.delete();
            return "Source OBB is empty";
        }
        if (dest.exists() && !dest.delete()) {
            tmp.delete();
            return "Cannot overwrite existing OBB: " + dest.getAbsolutePath();
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            return "Cannot finalize OBB file: " + dest.getAbsolutePath();
        }
        Log.i(TAG, "OBB copied: " + dest.getAbsolutePath() + " (" + total + " bytes)");
        return "OBB installed: " + dest.getName();
    }

    private static void toast(Context context, String message) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        final String text = message;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(app, text, Toast.LENGTH_LONG).show();
        } else {
            UI.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(app, text, Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    private static final class FoundObb {
        final Uri uri;
        final String name;
        final long size;

        FoundObb(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }
}

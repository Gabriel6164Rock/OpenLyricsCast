package com.openlyricscast.mobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Pure-SDK ContentProvider exposing cache/ocr_capture.jpg safely via content:// URI
 * to avoid FileUriExposedException on Android 14/15 camera intents.
 */
public class PhotoCaptureProvider extends ContentProvider {

    public static final String AUTHORITY = "com.openlyricscast.mobile.provider";
    public static final String CAPTURE_FILENAME = "ocr_capture.jpg";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/" + CAPTURE_FILENAME);

    @Override
    public boolean onCreate() {
        return true;
    }

    public static File getCaptureFile(android.content.Context ctx) {
        return new File(ctx.getCacheDir(), CAPTURE_FILENAME);
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (getContext() == null) {
            throw new FileNotFoundException("Context unavailable");
        }
        File file = getCaptureFile(getContext());
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        if (mode != null && mode.contains("w") && !file.exists()) {
            try {
                file.createNewFile();
            } catch (IOException e) {
                throw new FileNotFoundException("Unable to create capture file: " + e.getMessage());
            }
        }
        int pfdMode = ParcelFileDescriptor.parseMode(mode == null ? "r" : mode);
        return ParcelFileDescriptor.open(file, pfdMode);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String[] cols = projection != null ? projection : new String[] {
            OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE
        };
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        File file = getContext() != null ? getCaptureFile(getContext()) : null;
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = CAPTURE_FILENAME;
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = (file != null && file.exists()) ? file.length() : 0L;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}

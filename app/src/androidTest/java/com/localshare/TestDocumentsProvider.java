package com.localshare;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Serves a small file tree from the test package, with documents named by relative path. */
public class TestDocumentsProvider extends DocumentsProvider {
    static final String AUTHORITY = "com.localshare.test.documents";
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};

    /** Resets the tree and lets the app use it, as the picker would. Runs in the provider's own process. */
    public static class Setup extends ContentProvider {
        @Override
        public Bundle call(String method, String arg, Bundle extras) {
            try {
                deleteTree(base(getContext()));
                write("share/hello.txt", "hello wishare");
                write("share/sub/nested.txt", "nested file");
                write("private/secret.txt", "top secret");
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            for (String root : new String[]{"share", "private"}) {
                getContext().grantUriPermission("com.localshare", DocumentsContract.buildTreeDocumentUri(AUTHORITY, root),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            }
            return Bundle.EMPTY;
        }

        private void write(String path, String text) throws IOException {
            File file = new File(base(getContext()), path);
            file.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri u) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }

    private static File base(Context context) {
        return new File(context.getFilesDir(), "documents");
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private File file(String id) throws FileNotFoundException {
        File file = new File(base(getContext()), id);
        if (!file.exists()) throw new FileNotFoundException(id);
        return file;
    }

    private void addRow(MatrixCursor cursor, String id) throws FileNotFoundException {
        File file = file(id);
        cursor.addRow(new Object[]{id, file.getName(), file.isDirectory() ? Document.MIME_TYPE_DIR : "text/plain", file.length(), file.lastModified(),
                Document.FLAG_DIR_SUPPORTS_CREATE | Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_WRITE});
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] projection) { return new MatrixCursor(new String[0]); }

    @Override
    public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        addRow(cursor, id);
        return reorder(cursor, projection);
    }

    @Override
    public Cursor queryChildDocuments(String parentId, String[] projection, String sortOrder) throws FileNotFoundException {
        if (parentId.endsWith("/broken")) throw new IllegalStateException("provider failure");
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        for (String name : file(parentId).list()) addRow(cursor, parentId + "/" + name);
        return reorder(cursor, projection);
    }

    /** Callers read columns by position, so honour the order they asked for. */
    private static Cursor reorder(MatrixCursor all, String[] projection) {
        if (projection == null) return all;
        MatrixCursor result = new MatrixCursor(projection);
        while (all.moveToNext()) {
            Object[] row = new Object[projection.length];
            for (int i = 0; i < row.length; i++) row[i] = all.getString(all.getColumnIndexOrThrow(projection[i]));
            result.addRow(row);
        }
        return result;
    }

    @Override
    public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String createDocument(String parentId, String mimeType, String name) {
        File file = new File(new File(base(getContext()), parentId), name);
        try {
            if (Document.MIME_TYPE_DIR.equals(mimeType)) file.mkdir();
            else file.createNewFile();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return parentId + "/" + name;
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException { deleteTree(file(id)); }

    @Override
    public String renameDocument(String id, String name) throws FileNotFoundException {
        File file = file(id);
        file.renameTo(new File(file.getParentFile(), name));
        return id.substring(0, id.lastIndexOf('/') + 1) + name;
    }

    @Override public boolean isChildDocument(String parentId, String id) { return id.startsWith(parentId + "/"); }
}

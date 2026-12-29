package com.localshare.storage;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import com.localshare.domain.service.AccessControlService;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.security.SecureTokenGenerator;
import com.localshare.server.LocalHttpServer;
import com.localshare.server.ServerConfig;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Reads and writes shared files through the Storage Access Framework, addressing them by opaque id.
 * It does not check permissions: callers must ask AccessControlService first.
 */
public class SafStorageGateway {
    private static final String TAG = "SafStorageGateway";
    public static final String MIME_FOLDER = "inode/directory";
    private static final String MIME_UNKNOWN = "application/octet-stream";
    private static final int MAX_DEPTH = 100;
    private static final Map<String, String> MIME_TYPES = new HashMap<>();

    static {
        String[][] types = {
                {"png", "image/png"}, {"jpg", "image/jpeg"}, {"jpeg", "image/jpeg"}, {"gif", "image/gif"}, {"webp", "image/webp"},
                {"svg", "image/svg+xml"}, {"pdf", "application/pdf"}, {"mp4", "video/mp4"}, {"mkv", "video/webm"}, {"webm", "video/webm"},
                {"mp3", "audio/mpeg"}, {"wav", "audio/wav"}, {"ogg", "audio/ogg"}, {"m4a", "audio/mp4"}, {"aac", "audio/aac"},
                {"txt", "text/plain; charset=utf-8"}, {"json", "application/json"}, {"html", "text/html; charset=utf-8"},
                {"css", "text/css"}, {"js", "application/javascript"}, {"zip", "application/zip"}};
        for (String[] type : types) MIME_TYPES.put(type[0], type[1]);
    }

    private final Context ctx;
    private final DbHelper dbHelper;

    public static class ChildItem {
        public String opaqueId;
        public String displayName;
        public boolean isFolder;
        public long size;
        public String mimeType;
        public long lastModified;
    }

    public static class Meta {
        public String displayName;
        public long size;
        public String mime;
    }

    public static class StreamResult {
        public InputStream inputStream;
        public String displayName;
        public String mimeType;
        public long length;
        public boolean isPartial;
        public String contentRange;

        /** False for the follow-up requests of a resumed download or a seeking player, which are not new transfers. */
        public boolean isFromStart() {
            return !isPartial || contentRange.startsWith("bytes 0-");
        }
    }

    public static final class ZipEntrySource {
        public final String entryName;
        public final String opaqueId;

        ZipEntrySource(String entryName, String opaqueId) {
            this.entryName = entryName;
            this.opaqueId = opaqueId;
        }
    }

    /** Closes the descriptor together with the stream. */
    private static final class PfdInputStream extends FileInputStream {
        private final ParcelFileDescriptor pfd;

        PfdInputStream(ParcelFileDescriptor pfd) {
            super(pfd.getFileDescriptor());
            this.pfd = pfd;
        }

        @Override
        public void close() throws IOException {
            super.close();
            pfd.close();
        }
    }

    private static final class Row {
        String displayName;
        String safUri;
        boolean isFolder;
        String parentId;
    }

    public SafStorageGateway(Context context, DbHelper dbHelper) {
        this.ctx = context;
        this.dbHelper = dbHelper;
    }

    public static String cleanDisplayName(String name) {
        if (name == null) return "Untitled";
        String clean = name.substring(Math.max(name.lastIndexOf(':'), name.lastIndexOf('/')) + 1).replaceAll("\\p{Cntrl}", "").trim();
        return clean.isEmpty() ? "Untitled" : clean;
    }

    public static String getMimeFromExtension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        String mime = dot < 0 ? null : MIME_TYPES.get(name.substring(dot + 1).toLowerCase(Locale.US));
        return mime == null ? MIME_UNKNOWN : mime;
    }

    private static String mimeOf(String providerMime, String name) {
        return providerMime == null || MIME_UNKNOWN.equals(providerMime) ? getMimeFromExtension(name) : providerMime;
    }

    /** Parses "bytes=start-end" against a file size. Returns null when absent or unusable, meaning "send the whole file". */
    public static long[] parseRange(String header, long fileSize) {
        if (header == null || !header.startsWith("bytes=") || fileSize <= 0) return null;
        String[] bounds = header.substring(6).trim().split("-", 2);
        if (bounds.length != 2) return null;
        try {
            long start = Long.parseLong(bounds[0].trim());
            long end = bounds[1].trim().isEmpty() ? fileSize - 1 : Math.min(Long.parseLong(bounds[1].trim()), fileSize - 1);
            return start < 0 || start > end ? null : new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Limits an open file to the requested range, or to the whole file. */
    public static StreamResult toStreamResult(FileInputStream in, String name, String mime, long fileSize, String rangeHeader) throws IOException {
        StreamResult result = new StreamResult();
        result.displayName = name;
        result.mimeType = mime;
        result.inputStream = in;
        result.length = fileSize;
        long[] range = parseRange(rangeHeader, fileSize);
        if (range != null) {
            in.getChannel().position(range[0]);
            result.length = range[1] - range[0] + 1;
            result.inputStream = new LocalHttpServer.LimitedInputStream(in, result.length);
            result.isPartial = true;
            result.contentRange = "bytes " + range[0] + "-" + range[1] + "/" + fileSize;
        }
        return result;
    }

    private Row findRow(String opaqueId) {
        try (Cursor c = dbHelper.getReadableDatabase().rawQuery("SELECT display_name, saf_uri, is_folder, parent_opaque_id FROM shared_resources "
                + "WHERE opaque_id=? AND saf_uri NOT IN (SELECT saf_uri FROM excluded_resources)", new String[]{opaqueId})) {
            if (!c.moveToFirst()) return null;
            Row row = new Row();
            row.displayName = cleanDisplayName(c.getString(0));
            row.safUri = c.getString(1);
            row.isFolder = c.getInt(2) == 1;
            row.parentId = c.getString(3);
            return row;
        }
    }

    private Row requireRow(String opaqueId) throws FileNotFoundException {
        Row row = findRow(opaqueId);
        if (row == null) throw new FileNotFoundException("Not shared");
        return row;
    }

    private DocumentFile requireDocument(Row row) throws FileNotFoundException {
        Uri uri = Uri.parse(row.safUri);
        DocumentFile document = row.isFolder || DocumentsContract.isTreeUri(uri)
                ? DocumentFile.fromTreeUri(ctx, uri) : DocumentFile.fromSingleUri(ctx, uri);
        // fromTreeUri can fall back to the shared root; deleting or renaming that instead of the file would be a disaster.
        boolean wrongItem = document != null && uri.getPathSegments().contains("document") && !uri.equals(document.getUri());
        if (document == null || wrongItem || !document.exists()) throw new FileNotFoundException("No longer on this device");
        return document;
    }

    /** The document URI of an item that is still shared, or null. */
    public Uri resolveUri(String opaqueId) {
        Row row = findRow(opaqueId);
        return row == null ? null : Uri.parse(row.safUri);
    }

    public Meta getMeta(String opaqueId) throws FileNotFoundException {
        DocumentFile document = requireDocument(requireRow(opaqueId));
        Meta meta = new Meta();
        meta.displayName = cleanDisplayName(document.getName());
        meta.size = document.length();
        meta.mime = document.isDirectory() ? MIME_FOLDER : mimeOf(document.getType(), meta.displayName);
        return meta;
    }

    private Uri resolveRootTreeUri(String opaqueId) throws FileNotFoundException {
        Row row = requireRow(opaqueId);
        for (int depth = 0; row.parentId != null && !row.parentId.isEmpty() && depth < MAX_DEPTH; depth++) row = requireRow(row.parentId);
        return Uri.parse(row.safUri);
    }

    /** Lists a shared folder, giving each child a stable opaque id. */
    public List<ChildItem> listChildren(String folderId) throws IOException {
        Uri folder = Uri.parse(requireRow(folderId).safUri);
        Uri root = resolveRootTreeUri(folderId);
        String documentId = DocumentsContract.isDocumentUri(ctx, folder)
                ? DocumentsContract.getDocumentId(folder) : DocumentsContract.getTreeDocumentId(root);
        String[] columns = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
        List<ChildItem> children = new ArrayList<>();
        try (Cursor c = ctx.getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(root, documentId), columns, null, null, null)) {
            if (c == null) throw new FileNotFoundException("Folder unavailable");
            while (c.moveToNext()) {
                String uri = DocumentsContract.buildDocumentUriUsingTree(root, c.getString(0)).toString();
                if (isExcluded(uri)) continue;
                ChildItem child = new ChildItem();
                child.displayName = cleanDisplayName(c.getString(1));
                child.isFolder = Document.MIME_TYPE_DIR.equals(c.getString(2));
                child.size = child.isFolder ? 0 : c.getLong(3);
                child.mimeType = child.isFolder ? MIME_FOLDER : mimeOf(c.getString(2), child.displayName);
                child.lastModified = c.getLong(4);
                child.opaqueId = upsertChild(folderId, uri, child);
                children.add(child);
            }
        } catch (SecurityException | IllegalArgumentException e) {
            Log.w(TAG, "Folder can no longer be read", e);
            throw new FileNotFoundException("Folder unavailable");
        }
        return children;
    }

    private boolean isExcluded(String uri) {
        try (Cursor c = dbHelper.getReadableDatabase().rawQuery("SELECT 1 FROM excluded_resources WHERE saf_uri=?", new String[]{uri})) {
            return c.moveToFirst();
        }
    }

    private String upsertChild(String parentId, String uri, ChildItem child) {
        SQLiteDatabase db = dbHelper.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put("display_name", child.displayName);
        try (Cursor c = db.rawQuery("SELECT opaque_id, display_name FROM shared_resources WHERE parent_opaque_id=? AND saf_uri=?", new String[]{parentId, uri})) {
            if (c.moveToFirst()) {
                String id = c.getString(0);
                if (!child.displayName.equals(c.getString(1))) db.update("shared_resources", values, "opaque_id=?", new String[]{id});
                return id;
            }
        }
        String id = SecureTokenGenerator.generateOpaqueId();
        values.put("opaque_id", id);
        values.put("saf_uri", uri);
        values.put("is_folder", child.isFolder ? 1 : 0);
        values.put("parent_opaque_id", parentId);
        values.put("added_at", child.lastModified > 0 ? child.lastModified : System.currentTimeMillis());
        db.insertOrThrow("shared_resources", null, values);
        return id;
    }

    public StreamResult openForDownload(String opaqueId, String rangeHeader) throws IOException {
        DocumentFile document = requireDocument(requireRow(opaqueId));
        if (document.isDirectory()) throw new FileNotFoundException("Folders cannot be downloaded directly");
        ParcelFileDescriptor pfd;
        try {
            pfd = ctx.getContentResolver().openFileDescriptor(document.getUri(), "r");
        } catch (SecurityException e) {
            throw new FileNotFoundException("File unavailable");
        }
        if (pfd == null) throw new FileNotFoundException("File unavailable");
        String name = cleanDisplayName(document.getName());
        PfdInputStream in = new PfdInputStream(pfd);
        try {
            // Cloud-backed providers may not know the size up front; -1 makes the server stream until the end.
            return toStreamResult(in, name, mimeOf(document.getType(), name), pfd.getStatSize(), rangeHeader);
        } catch (IOException e) {
            in.close();
            throw e;
        }
    }

    /** Saves an upload under a free name, and removes it again if the client disconnects half way. */
    public long createAndWrite(String folderId, String fileName, InputStream in, long expectedBytes) throws IOException {
        DocumentFile folder = requireDocument(requireRow(folderId));
        if (!folder.isDirectory() || !folder.canWrite()) throw new IOException("Folder is read-only");
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String extension = dot > 0 ? fileName.substring(dot) : "";
        String name = fileName;
        for (int i = 1; folder.findFile(name) != null; i++) name = stem + " (" + i + ")" + extension;

        DocumentFile file = folder.createFile(getMimeFromExtension(name).split(";")[0], name);
        if (file == null) throw new IOException("Could not create file");
        long written = 0;
        boolean complete = false;
        try (OutputStream out = ctx.getContentResolver().openOutputStream(file.getUri())) {
            if (out == null) throw new IOException("Could not open file");
            byte[] buffer = new byte[ServerConfig.BUFFER_SIZE];
            for (int n; (n = in.read(buffer)) != -1; written += n) out.write(buffer, 0, n);
            if (written != expectedBytes) throw new IOException("Upload was interrupted");
            complete = true;
        } finally {
            if (!complete) file.delete();
        }
        return written;
    }

    public boolean renameResource(String opaqueId, String newName) throws FileNotFoundException {
        Row row = requireRow(opaqueId);
        DocumentFile document = requireDocument(row);
        if (!document.renameTo(newName)) return false;
        new AccessControlService(dbHelper).itemRenamed(SharedResourceDao.itemKey(row.safUri), SharedResourceDao.itemKey(document.getUri().toString()));
        ContentValues values = new ContentValues();
        values.put("display_name", cleanDisplayName(newName));
        values.put("saf_uri", document.getUri().toString());
        dbHelper.getWritableDatabase().update("shared_resources", values, "opaque_id=?", new String[]{opaqueId});
        return true;
    }

    public boolean deleteResource(String opaqueId) throws FileNotFoundException {
        if (!requireDocument(requireRow(opaqueId)).delete()) return false;
        new SharedResourceDao(dbHelper).delete(opaqueId);
        return true;
    }

    public ChildItem createFolder(String parentId, String name) throws IOException {
        DocumentFile parent = requireDocument(requireRow(parentId));
        if (!parent.isDirectory() || !parent.canWrite()) throw new IOException("Folder is read-only");
        DocumentFile created = parent.createDirectory(name);
        if (created == null) throw new IOException("Could not create folder");
        ChildItem item = new ChildItem();
        item.displayName = cleanDisplayName(created.getName() != null ? created.getName() : name);
        item.isFolder = true;
        item.mimeType = MIME_FOLDER;
        item.lastModified = System.currentTimeMillis();
        item.opaqueId = upsertChild(parentId, created.getUri().toString(), item);
        return item;
    }

    /** Collects the files below an item, skipping anything the caller may not download. */
    public void collectZipEntries(String opaqueId, String prefix, Predicate<String> canDownload, List<ZipEntrySource> out) throws IOException {
        Row row = findRow(opaqueId);
        if (row == null || !canDownload.test(opaqueId)) return;
        String name = prefix + row.displayName;
        if (!row.isFolder) {
            out.add(new ZipEntrySource(name, opaqueId));
            return;
        }
        for (ChildItem child : listChildren(opaqueId)) collectZipEntries(child.opaqueId, name + "/", canDownload, out);
    }
}

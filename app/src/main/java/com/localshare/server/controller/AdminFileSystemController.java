package com.localshare.server.controller;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import com.localshare.domain.service.AccessControlService;
import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;
import com.localshare.server.ServerConfig;
import com.localshare.server.ServerRuntime;
import com.localshare.server.ZipResponder;
import com.localshare.storage.SafStorageGateway;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Lets admins manage the phone's shared storage. Every path is confined to that storage. */
public class AdminFileSystemController {
    private static final int MAX_NAME_BODY = 4096;
    private static final int MAX_LIST_BODY = 65536;
    /** How the system's file picker names the same storage. See SharedResourceDao.itemKey. */
    private static final String ITEM_KEY_PREFIX = "com.android.externalstorage.documents/primary:";
    private final Context ctx;
    private final AccessControlService acs;
    private final File root;

    public AdminFileSystemController(Context context, AccessControlService acs) throws IOException {
        this(context, acs, Environment.getExternalStorageDirectory());
    }

    AdminFileSystemController(Context context, AccessControlService acs, File root) throws IOException {
        this.ctx = context;
        this.acs = acs;
        this.root = root.getCanonicalFile();
    }

    public static boolean hasAllFilesAccess(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Resolves symlinks and ".." first, then refuses anything that ends up outside the storage root. */
    File resolve(String path) throws IOException {
        File file = new File(root, path == null ? "" : path).getCanonicalFile();
        if (!file.equals(root) && !file.getPath().startsWith(root.getPath() + File.separator)) throw new SecurityException("Outside storage");
        return file;
    }

    private String relative(File file) {
        return file.equals(root) ? "" : file.getPath().substring(root.getPath().length() + 1);
    }

    private RouteHandler adminOnly(RouteHandler handler) {
        return (request, path) -> {
            if (!acs.isAdmin(request.authenticatedUserId)) return HttpResponse.text(403, "Admin access required");
            if (!hasAllFilesAccess(ctx)) {
                HttpResponse response = HttpResponse.json("{\"error\":\"ALL_FILES_ACCESS_REQUIRED\",\"message\":\"Turn on device storage access in WiShare settings on the phone.\"}");
                response.status = 403;
                return response;
            }
            try {
                return handler.handle(request, path);
            } catch (SecurityException e) {
                return HttpResponse.text(403, "That location is outside shared storage.");
            } catch (FileNotFoundException e) {
                return HttpResponse.text(404, "This item is no longer available.");
            }
        };
    }

    private File directory(String path) throws IOException {
        File dir = resolve(path);
        if (!dir.isDirectory()) throw new FileNotFoundException();
        return dir;
    }

    private static void log(HttpRequest request, String message) {
        ServerRuntime.getInstance().log("ADMIN", message, request.remoteIp);
    }

    public RouteHandler listHandler() {
        return adminOnly((request, path) -> {
            File dir = directory(request.queryParam("path"));
            File[] children = dir.listFiles();
            List<File> sorted = new ArrayList<>(Arrays.asList(children == null ? new File[0] : children));
            sorted.sort(Comparator.comparing((File f) -> !f.isDirectory()).thenComparing(File::getName, String.CASE_INSENSITIVE_ORDER));
            JSONArray files = new JSONArray();
            for (File file : sorted) {
                boolean isFolder = file.isDirectory();
                files.put(new JSONObject()
                        .put("path", relative(file)).put("name", file.getName()).put("isFolder", isFolder)
                        .put("size", isFolder ? 0 : file.length())
                        .put("mime", isFolder ? SafStorageGateway.MIME_FOLDER : SafStorageGateway.getMimeFromExtension(file.getName()))
                        .put("updatedAt", file.lastModified()).put("canDownload", true).put("canUpload", true));
            }
            JSONArray breadcrumbs = new JSONArray().put(crumb("", "Device storage"));
            StringBuilder walked = new StringBuilder();
            for (String segment : relative(dir).split("/")) {
                if (segment.isEmpty()) continue;
                walked.append(walked.length() == 0 ? "" : "/").append(segment);
                breadcrumbs.put(crumb(walked.toString(), segment));
            }
            return HttpResponse.json(new JSONObject().put("currentFolder", breadcrumbs.get(breadcrumbs.length() - 1))
                    .put("breadcrumbs", breadcrumbs).put("files", files).toString());
        });
    }

    private static JSONObject crumb(String path, String name) throws JSONException {
        return new JSONObject().put("path", path).put("name", name);
    }

    public RouteHandler downloadHandler(boolean inline) {
        return adminOnly((request, path) -> {
            File file = resolve(request.queryParam("path"));
            if (!file.isFile()) throw new FileNotFoundException();
            SafStorageGateway.StreamResult result = SafStorageGateway.toStreamResult(new FileInputStream(file), file.getName(),
                    SafStorageGateway.getMimeFromExtension(file.getName()), file.length(), request.header("range"));
            if (!inline && result.isFromStart()) {
                ServerRuntime.getInstance().recordDownload(ctx, result.length);
                ServerRuntime.getInstance().log("DOWNLOAD", file.getName() + " (device storage)", request.remoteIp);
            }
            return HttpResponse.file(result, inline);
        });
    }

    public RouteHandler uploadHandler() {
        return adminOnly((request, path) -> {
            String name = HttpRequest.safeFileName(request.queryParam("filename"));
            if (name == null) return HttpResponse.text(400, "Invalid file name");
            File dir = directory(request.queryParam("path"));
            int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
            File file = new File(dir, name);
            for (int i = 1; !file.createNewFile(); i++) file = new File(dir, name.substring(0, dot) + " (" + i + ")" + name.substring(dot));

            long written = 0;
            try (OutputStream out = new FileOutputStream(file)) {
                byte[] buffer = new byte[ServerConfig.BUFFER_SIZE];
                for (int n; (n = request.bodyStream.read(buffer)) != -1; written += n) out.write(buffer, 0, n);
            } finally {
                if (written != request.contentLength) file.delete();
            }
            if (written != request.contentLength) return HttpResponse.text(400, "Upload was interrupted");
            log(request, "Uploaded " + file.getName() + " to device storage");
            return HttpResponse.json(new JSONObject().put("ok", true).put("bytes", written).put("name", file.getName()).toString());
        });
    }

    public RouteHandler mkdirHandler() {
        return adminOnly((request, path) -> {
            JSONObject body = request.readJson(MAX_NAME_BODY);
            String name = HttpRequest.safeFileName(body.optString("name"));
            if (name == null) return HttpResponse.text(400, "Invalid folder name");
            File folder = new File(directory(body.optString("path")), name);
            if (folder.exists()) return HttpResponse.text(409, "A folder with that name already exists.");
            if (!folder.mkdir()) return HttpResponse.text(500, "This folder could not be created.");
            log(request, "Created folder " + name);
            return HttpResponse.json("{\"ok\":true}");
        });
    }

    public RouteHandler renameHandler() {
        return adminOnly((request, path) -> {
            JSONObject body = request.readJson(MAX_NAME_BODY);
            String name = HttpRequest.safeFileName(body.optString("name"));
            File source = resolve(body.optString("path"));
            if (name == null || source.equals(root)) return HttpResponse.text(400, "Invalid name");
            if (!source.exists()) throw new FileNotFoundException();
            File target = new File(source.getParentFile(), name);
            if (target.exists()) return HttpResponse.text(409, "Something with that name already exists.");
            if (!source.renameTo(target)) return HttpResponse.text(500, "This item could not be renamed.");
            acs.itemRenamed(ITEM_KEY_PREFIX + relative(source), ITEM_KEY_PREFIX + relative(target));
            log(request, "Renamed " + source.getName() + " to " + name);
            return HttpResponse.json("{\"ok\":true}");
        });
    }

    public RouteHandler deleteHandler() {
        return adminOnly((request, path) -> {
            // Resolve every path before deleting any, so one bad path cannot leave the job half done.
            List<File> targets = resolveAll(request.readJson(MAX_LIST_BODY).optJSONArray("paths"));
            if (targets.isEmpty()) return HttpResponse.text(400, "Nothing selected");
            int deleted = 0;
            for (File target : targets) if (deleteRecursive(target)) deleted++;
            log(request, "Deleted " + deleted + " item" + (deleted == 1 ? "" : "s") + " from device storage");
            if (deleted < targets.size()) return HttpResponse.text(500, "Only " + deleted + " of " + targets.size() + " items could be deleted.");
            return HttpResponse.json("{\"ok\":true,\"deleted\":" + deleted + "}");
        });
    }

    private List<File> resolveAll(JSONArray paths) throws IOException {
        List<File> files = new ArrayList<>();
        for (int i = 0; paths != null && i < paths.length(); i++) {
            File file = resolve(paths.optString(i));
            if (file.equals(root)) throw new SecurityException("Refusing to act on the storage root");
            if (file.exists()) files.add(file);
        }
        return files;
    }

    private static boolean deleteRecursive(File file) throws IOException {
        // A symlinked folder is unlinked, never followed.
        File[] children = file.getCanonicalFile().equals(file.getAbsoluteFile()) ? file.listFiles() : null;
        if (children != null) for (File child : children) deleteRecursive(child);
        return file.delete();
    }

    public RouteHandler downloadZipHandler() {
        return adminOnly((request, path) -> {
            List<File> files = resolveAll(request.readJson(MAX_LIST_BODY).optJSONArray("paths"));
            if (files.isEmpty()) return HttpResponse.text(400, "Nothing selected");
            ServerRuntime.getInstance().log("DOWNLOAD", "ZIP of " + files.size() + " from device storage", request.remoteIp);
            return ZipResponder.respond(ctx, "WiShare-device-files.zip", zip -> {
                for (File file : files) addToZip(zip, file, file.getName());
            });
        });
    }

    private void addToZip(ZipResponder zip, File file, String name) throws IOException {
        File[] children = file.listFiles();
        if (children == null) {
            if (file.canRead()) zip.add(name, new FileInputStream(file));
            return;
        }
        for (File child : children) addToZip(zip, child, name + "/" + child.getName());
    }
}

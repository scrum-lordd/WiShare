package com.localshare.server;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Streams a ZIP while it is being written, so large selections never sit in memory. */
public final class ZipResponder {
    private final ZipOutputStream zip;
    private final Set<String> names = new HashSet<>();
    private final byte[] buffer = new byte[ServerConfig.BUFFER_SIZE];
    private long bytes;

    public interface Source {
        void writeTo(ZipResponder zip) throws IOException;
    }

    private ZipResponder(ZipOutputStream zip) {
        this.zip = zip;
    }

    public static HttpResponse respond(Context context, String fileName, Source source) throws IOException {
        PipedInputStream in = new PipedInputStream(ServerConfig.BUFFER_SIZE * 2);
        PipedOutputStream out = new PipedOutputStream(in);
        new Thread(() -> {
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                ZipResponder responder = new ZipResponder(zip);
                source.writeTo(responder);
                ServerRuntime.getInstance().recordDownload(context, responder.bytes);
            } catch (IOException | RuntimeException e) {
                // Nothing else catches errors on this thread, so a failing storage provider would close the app.
                Log.w("ZipResponder", "ZIP download ended early", e);
            }
        }, "zip-stream").start();
        return HttpResponse.zip(in, fileName);
    }

    /** Adds one file and closes its stream. Repeated names get a numbered suffix. */
    public void add(String name, InputStream file) throws IOException {
        try (InputStream in = file) {
            int dot = name.lastIndexOf('.') > name.lastIndexOf('/') + 1 ? name.lastIndexOf('.') : name.length();
            String unique = name;
            for (int i = 1; !names.add(unique); i++) unique = name.substring(0, dot) + " (" + i + ")" + name.substring(dot);
            zip.putNextEntry(new ZipEntry(unique));
            for (int n; (n = in.read(buffer)) != -1; bytes += n) zip.write(buffer, 0, n);
            zip.closeEntry();
        }
    }
}

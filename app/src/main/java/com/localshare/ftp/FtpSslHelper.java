package com.localshare.ftp;

import android.util.Log;

import com.localshare.server.ServerConfig;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Builds an in-memory, self-signed certificate for FTP over TLS. Clients will show a trust warning. */
public final class FtpSslHelper {
    private static final byte[] SHA256_WITH_RSA_OID = {48, 13, 6, 9, 42, -122, 72, -122, -9, 13, 1, 1, 11, 5, 0};
    private static final byte[] COMMON_NAME_OID = {6, 3, 85, 4, 3};
    private static final byte[] X509_V3 = {-96, 3, 2, 1, 2};
    private static final int TAG_INTEGER = 2;
    private static final int TAG_BIT_STRING = 3;
    private static final int TAG_UTF8 = 12;
    private static final int TAG_UTC_TIME = 23;
    private static final int TAG_SEQUENCE = 48;
    private static final int TAG_SET = 49;
    private static final long TEN_YEARS_MS = 315360000000L;
    private static SSLContext cached;

    private FtpSslHelper() {}

    public static synchronized SSLContext getSslContext() {
        if (cached != null) return cached;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keys = generator.generateKeyPair();
            // The key store never leaves memory, so its password protects nothing.
            char[] password = new char[0];
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            store.setKeyEntry("wishare", keys.getPrivate(), password, new Certificate[]{selfSign(keys, "WiShare FTPS Server")});
            KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(store, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(factory.getKeyManagers(), null, null);
            cached = context;
            return context;
        } catch (Exception e) {
            Log.e("FtpSslHelper", "Could not create the TLS certificate", e);
            return null;
        }
    }

    private static Certificate selfSign(KeyPair keys, String commonName) throws Exception {
        long now = System.currentTimeMillis();
        byte[] serial = der(TAG_INTEGER, BigInteger.valueOf(now).toByteArray());
        byte[] name = der(TAG_SEQUENCE, der(TAG_SET, der(TAG_SEQUENCE, COMMON_NAME_OID, der(TAG_UTF8, commonName.getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = der(TAG_SEQUENCE, utcTime(now - ServerConfig.SESSION_TTL_MS), utcTime(now + TEN_YEARS_MS));
        byte[] body = der(TAG_SEQUENCE, X509_V3, serial, SHA256_WITH_RSA_OID, name, validity, name, keys.getPublic().getEncoded());
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(keys.getPrivate());
        signature.update(body);
        byte[] certificate = der(TAG_SEQUENCE, body, SHA256_WITH_RSA_OID, der(TAG_BIT_STRING, new byte[]{0}, signature.sign()));
        return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(certificate));
    }

    private static byte[] utcTime(long time) throws IOException {
        SimpleDateFormat format = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return der(TAG_UTC_TIME, format.format(new Date(time)).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] der(int tag, byte[]... parts) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] part : parts) content.write(part);
        int length = content.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (length < 128) {
            out.write(length);
        } else if (length < 256) {
            out.write(0x81);
            out.write(length);
        } else {
            out.write(0x82);
            out.write(length >> 8);
            out.write(length);
        }
        content.writeTo(out);
        return out.toByteArray();
    }
}

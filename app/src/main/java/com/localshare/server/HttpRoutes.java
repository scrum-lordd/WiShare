package com.localshare.server;

import android.content.Context;

import com.localshare.domain.service.AccessControlService;
import com.localshare.domain.service.AuthService;
import com.localshare.persistence.AccessRequestDao;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SessionDao;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.TransferLogDao;
import com.localshare.persistence.UserDao;
import com.localshare.server.controller.AccessRequestController;
import com.localshare.server.controller.AdminFileSystemController;
import com.localshare.server.controller.AuthController;
import com.localshare.server.controller.FileBrowserController;
import com.localshare.server.controller.FileTransferController;
import com.localshare.server.controller.StaticController;
import com.localshare.server.controller.StreamTokenController;
import com.localshare.server.middleware.AuthMiddleware;
import com.localshare.server.middleware.BodyLimitMiddleware;
import com.localshare.server.middleware.RateLimitMiddleware;
import com.localshare.server.middleware.SecurityHeadersMiddleware;
import com.localshare.storage.SafStorageGateway;

import java.io.IOException;
import java.util.Arrays;

/** Wires the routes and middleware together. Kept apart from the service so tests can start the same server. */
public final class HttpRoutes {
    private static final String ID = "([A-Za-z0-9_-]+)";

    private HttpRoutes() {}

    public static LocalHttpServer createServer(Context context, DbHelper db, int port) throws IOException {
        UserDao users = new UserDao(db);
        AccessRequestDao requests = new AccessRequestDao(db);
        AuthService auth = new AuthService(users, new SessionDao(db));
        AccessControlService acs = new AccessControlService(db);
        SafStorageGateway gateway = new SafStorageGateway(context, db);
        Router router = new Router();

        StaticController pages = new StaticController(context);
        router.add("GET", "/", pages.page("index.html"));
        router.add("GET", "/login", pages.page("login.html"));
        router.add("GET", "/register", pages.page("register.html"));
        router.add("GET", "/static/(.+)", pages.assets());

        AuthController accounts = new AuthController(auth, users, requests, context);
        router.add("POST", "/api/register", accounts.registerHandler());
        router.add("POST", "/api/login", accounts.loginHandler());
        router.add("GET", "/api/me", accounts.meHandler());
        router.add("POST", "/api/logout", accounts.logoutHandler());
        router.add("POST", "/api/request-access", new AccessRequestController(requests, users, context).requestAccessHandler());

        FileBrowserController browser = new FileBrowserController(new SharedResourceDao(db), acs, gateway);
        router.add("GET", "/api/files", browser.listHandler());
        router.add("GET", "/api/files/" + ID + "/meta", browser.metadataHandler());

        FileTransferController transfer = new FileTransferController(context, new TransferLogDao(db), acs, gateway);
        router.add("GET", "/api/download/" + ID, transfer.downloadHandler());
        router.add("GET", "/api/view/" + ID, transfer.viewHandler());
        router.add("POST", "/api/upload/" + ID, transfer.uploadHandler());
        router.add("POST", "/api/files/" + ID + "/rename", transfer.renameHandler());
        router.add("POST", "/api/files/" + ID + "/delete", transfer.deleteHandler());
        router.add("POST", "/api/folders/" + ID + "/mkdir", transfer.mkdirHandler());
        router.add("POST", "/api/download-zip", transfer.downloadZipHandler());

        StreamTokenController streams = new StreamTokenController(acs, gateway);
        router.add("POST", "/api/stream-token/" + ID, streams.createTokenHandler());
        router.add("GET", "/api/stream/" + ID, streams.streamHandler());

        AdminFileSystemController device = new AdminFileSystemController(context, acs);
        router.add("GET", "/api/admin/fs/list", device.listHandler());
        router.add("GET", "/api/admin/fs/download", device.downloadHandler(false));
        router.add("GET", "/api/admin/fs/view", device.downloadHandler(true));
        router.add("POST", "/api/admin/fs/upload", device.uploadHandler());
        router.add("POST", "/api/admin/fs/mkdir", device.mkdirHandler());
        router.add("POST", "/api/admin/fs/rename", device.renameHandler());
        router.add("POST", "/api/admin/fs/delete", device.deleteHandler());
        router.add("POST", "/api/admin/fs/download-zip", device.downloadZipHandler());

        return new LocalHttpServer(port, router, Arrays.asList(new SecurityHeadersMiddleware(), new BodyLimitMiddleware(),
                new RateLimitMiddleware(), new AuthMiddleware(auth)));
    }
}

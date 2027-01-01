<div align="center">

<img src="https://capsule-render.vercel.app/api?type=waving&color=0:0A1736,50:2563EB,100:06B6D4&height=230&section=header&text=WiShare&fontSize=72&fontColor=ffffff&animation=fadeIn&fontAlignY=38&desc=Share%20Files.%20Manage%20Freely.%20Stay%20in%20Control.&descAlignY=60&descSize=20" alt="WiShare banner" width="100%"/>

<a href="https://git.io/typing-svg"><img src="https://readme-typing-svg.demolab.com?font=Fira+Code&weight=600&size=22&pause=1200&color=06B6D4&center=true&vCenter=true&width=760&lines=Turn+your+Android+phone+into+a+personal+file+server;HTTP+%2B+FTP+sharing+with+QR+codes;Owner-approved+access+%E2%80%94+a+link+is+never+enough;Dashboard%2C+logs+%26+user+management+built+in" alt="Typing animation"/></a>

<br/>

![Platform](https://img.shields.io/badge/Platform-Android-06B6D4?style=for-the-badge&logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Java-2563EB?style=for-the-badge&logo=openjdk&logoColor=white)
![Database](https://img.shields.io/badge/SQLite-0A1736?style=for-the-badge&logo=sqlite&logoColor=06B6D4)
![Protocols](https://img.shields.io/badge/HTTP_%2B_FTP-38BDF8?style=for-the-badge&logo=files&logoColor=white)
![Status](https://img.shields.io/badge/Status-Active_Development-10B981?style=for-the-badge)
![University](https://img.shields.io/badge/Graphic_Era-Deemed_University-2563EB?style=for-the-badge)

<h3>📱 Your phone. Your server. Your rules.</h3>

[**About**](#-about) · [**Features**](#-features) · [**How it works**](#-how-it-works) · [**Architecture**](#-architecture) · [**Screenshots**](#-screenshots) · [**Get started**](#-getting-started) · [**Roadmap**](#-roadmap) · [**Team**](#-team)

</div>

---

## 🌐 About

**WiShare** is an Android application, written in **Java**, that turns an Android phone into a **personal file server**. Share files and folders over **HTTP** and **FTP**, let other devices connect from a web browser through a **link or QR code**, and stay in charge of exactly who can access what.

The files **never leave your device**. They are served directly from Android storage, with no upload to a third-party cloud. Visitors must **log in** and **request access**, and the owner **approves, rejects or revokes** each request.

> 💡 **The idea behind WiShare:** *having a sharing link should not automatically mean having access to the files.*

WiShare is more than a file-transfer tool. It combines **file sharing, access control, administration, monitoring and user management** in one app.

---

## ✨ Features

<table>
<tr>
<td width="50%" valign="top">

### 🔗 Sharing
- 📡 **HTTP file sharing** from an embedded server on the phone
- 📤 **FTP support** for compatible FTP clients
- 🗂️ Select **files and folders** (Android Storage Access Framework)
- 🔲 **QR code** and sharing URL, so no typing IP addresses
- 💻 Browser interface for visitors, with no app needed on their device
- 🖼️ **Previews** for images, video, audio, PDF and text
- 📦 Download several files as one ZIP

</td>
<td width="50%" valign="top">

### 🔐 Access control
- 🔑 Visitor **login and registration**
- 📨 **Access requests** from visitors, with a notification on the phone
- ✅ Owner **approve / reject** workflow
- ↩️ **Revoke** permissions at any time
- 🛡️ Permissions checked **on the server side**, denied unless granted, for HTTP and FTP alike
- 🎚️ Access levels per person and item: none, view and download, or upload too

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 📁 Admin and file management
- ➕ Create folders, upload files
- 👀 Browse files and folders, view details
- ✏️ Rename files and folders
- 🗑️ Delete files and folders
- Works within Android's storage permissions

</td>
<td width="50%" valign="top">

### 📊 Monitoring and users
- 📈 **Server dashboard**: Active Devices, Server Load, Serving Rate, Total Requests
- 📅 **Downloads Per Day** chart
- 🧾 **Activity Logs** for logins, transfers, requests and server events
- 👥 **User Manager**: Device Info, Download Stats, Recent Transfers
- 🚫 Account actions: **Revoke Approval · Block User · Delete User**

</td>
</tr>
</table>

---

## 🆚 Why WiShare?

| | Typical link-only sharing | **WiShare** |
|---|---|---|
| **Access** | Anyone with the link | ✅ Owner approves each request |
| **Identity** | Often anonymous | ✅ Login before requesting access |
| **Hosting** | Often cloud upload | ✅ Directly from your phone |
| **Transfer** | Usually one method | ✅ HTTP **and** FTP |
| **Management** | Separate tools | ✅ Built-in admin file manager |
| **Monitoring** | Often limited | ✅ Dashboard, logs and user manager |

> **WiShare is not just about transferring files. It is about managing, monitoring, and controlling the entire sharing experience.**

---

## 🔄 How it works

```mermaid
flowchart LR
    A["📱 Owner selects<br/>files / folders"] --> B["▶️ Start HTTP /<br/>FTP server"]
    B --> C["🔗 Link + 🔲 QR code"]
    C --> D["💻 Visitor opens<br/>the link"]
    D --> E["🔑 Login /<br/>Register"]
    E --> F["📨 Request<br/>access"]
    F --> G{"👤 Owner<br/>decision"}
    G -- Approve --> H["⬇️ Download<br/>allowed"]
    G -- Reject --> I["⛔ Access<br/>denied"]
    H -. Revoke later .-> I

    classDef blue fill:#2563EB,stroke:#0A1736,color:#fff;
    classDef cyan fill:#06B6D4,stroke:#0A1736,color:#fff;
    classDef navy fill:#0A1736,stroke:#06B6D4,color:#fff;
    class A,B,C blue;
    class D,E,F cyan;
    class G navy;
```

1. **Select** the files or folders you want to share.
2. **Start** the server and share the link or QR code.
3. The **visitor** opens it in a browser, logs in and requests access.
4. You **approve or reject** the request in the app.
5. Approved users can access **only** what you allowed, until you revoke it.

---

## 🏗️ Architecture

```mermaid
flowchart TB
    subgraph CL["🌍 Clients on the local network"]
        BR["💻 Web browser"]
        FC["📤 FTP client"]
    end

    subgraph APP["📱 WiShare Android app (Java)"]
        HTTP["Embedded HTTP server"]
        FTP["FTP server"]
        AUTH["🔐 Authentication &<br/>access control"]
        ADMIN["📁 Admin file<br/>management"]
        LOGS["📊 Analytics &<br/>logging"]
    end

    DB[("🗄️ SQLite<br/>users · requests · logs")]
    FS[("💾 Android storage<br/>the actual files")]

    BR -- "Wi-Fi / LAN" --> HTTP
    FC -- "Wi-Fi / LAN" --> FTP
    HTTP --> AUTH
    FTP --> AUTH
    AUTH --> ADMIN
    AUTH --> DB
    ADMIN --> FS
    HTTP --> FS
    LOGS --> DB

    classDef client fill:#06B6D4,stroke:#0A1736,color:#fff;
    classDef app fill:#2563EB,stroke:#0A1736,color:#fff;
    classDef store fill:#0A1736,stroke:#06B6D4,color:#fff;
    class BR,FC client;
    class HTTP,FTP,AUTH,ADMIN,LOGS app;
    class DB,FS store;
```

- **SQLite** stores application data: users, shares, file metadata, access requests, permissions, transfer history, statistics and logs.
- **Android storage** holds the **actual files**. The database keeps references and metadata, not large file blobs.
- There is **no cloud backend or remote database**.

---

## 🖼️ Screenshots

> These show version 1.0.0. The interface has been redesigned since.

<div align="center">

| 🏠 Home | 📊 Metrics | 📁 File Manager |
|:---:|:---:|:---:|
| <img src="https://i.ibb.co/DHdFsvtx/HOME.jpg" width="200"/> | <img src="https://i.ibb.co/dsqFB6mf/Metrics.jpg" width="200"/> | <img src="https://i.ibb.co/ycdLF4bD/File-manager.jpg" width="200"/> |

| 🔲 QR Sharing | 📨 Logs | 👥 User Manager |
|:---:|:---:|:---:|
| <img src="https://i.ibb.co/gZpzHnzF/qr-code.jpg" width="200"/> | <img src="https://i.ibb.co/8LBhnh6S/user-details.jpg" width="200"/> | <img src="https://i.ibb.co/0RsxhsyX/user-manager.jpg" width="200"/> |

</div>

---

## 🧰 Tech stack

<div align="center">

<img src="https://skillicons.dev/icons?i=java,androidstudio,sqlite,html,css,js,git,github&theme=dark" alt="Tech stack icons"/>

</div>

| Layer | Technology |
|---|---|
| 📱 **App** | Java · Android Studio |
| 🗄️ **Database** | SQLite (local) |
| 🌐 **Servers** | Embedded HTTP server · FTP server |
| 🔲 **Quick sharing** | QR code generation |
| 💻 **Browser interface** | HTML · CSS · JavaScript |
| 📂 **File access** | Android Storage Access Framework |

---

## 🔒 Security principles

WiShare is built around these principles:

- 🔐 Authentication **before** protected access, and a share URL alone is never enough
- 🧂 Passwords are stored only as salted PBKDF2 hashes, **never in plain text**. Databases from older versions are cleaned on first start
- 🚫 **Default deny**: without an explicit permission there is no access, and revoking applies to files inside a folder too. "No access" is remembered if you share the item again or approve the person again
- 🎲 Random, unpredictable sharing identifiers
- ⏱️ Session expiry, sign-in attempts limited per device and per account across HTTP and FTP, access revocation and user blocking
- 🧭 Protection against file and directory traversal, and validation of uploaded files
- 👥 Separation between **owner, admin and visitor** permissions
- 🧾 Accurate activity logging

> ⚠️ **Note:** HTTP traffic is **not encrypted**, and neither is FTP by default. Anyone on the same network could read passwords and files in transit. Use WiShare on **trusted local networks** and choose a password you don't use elsewhere.
>
> FTP can optionally require explicit TLS (FTPS). The certificate is self-signed, so FTP clients show a warning and cannot prove they reached the right phone.

---

## 🚀 Getting started

### Install the app

1. Open the [**Releases**](../../releases) page of this repository.
2. Download the latest **signed release APK**.
3. Allow **"Install unknown apps"** for your browser or file manager when Android asks.
4. If Google Play Protect shows a warning for an app from outside the Play Store, choose **More details → Install anyway** (or **Scan app**).

### Build from source

**Requirements:** JDK 17 or newer, and the Android SDK with platform 34 (Android Studio installs both). The app runs on Android 8.0 and later.

```bash
git clone https://github.com/scrum-lordd/WiShare.git
cd WiShare
./gradlew assembleDebug        # Windows: gradlew.bat assembleDebug
```

If Gradle can't find the SDK, open the folder once in Android Studio or set `ANDROID_HOME`. The APK is written to `app/build/outputs/apk/debug/`.

Run the security and migration tests on an emulator or a spare device. **They delete WiShare's users and shares on it:**

```bash
./gradlew connectedDebugAndroidTest
```

> To build a release APK: **Build → Generate Signed App Bundle / APK → APK → release**. Never commit the keystore.
>
> **Updates must be signed with the same key as version 1.0.0.** Android refuses an update signed with any other key, and uninstalling first deletes WiShare's accounts, shares and permissions. The certificate's SHA-256 fingerprint must be:
>
> `dad6cb2bfe9d72eb5f7e457bf0b82ebef2f98a8fce8a36496907780d4ffd0a39`
>
> Check it before publishing with `apksigner verify --print-certs <file>.apk`. If that key is lost, existing installations cannot be updated.

### Using WiShare

1. Open WiShare and **choose the files or folders** to share.
2. **Start the server** (HTTP and/or FTP).
3. Show the **QR code** or share the **link**, for example `http://<phone-ip>:<port>`.
4. Make sure the visitor's device is on the **same network**.
5. Review incoming **access requests** and approve or reject them.
6. Watch the **dashboard and activity log**, and manage users from **Settings**.

---

## 🗺️ Roadmap

**✅ Implemented**

- [x] Android application (Java) with local SQLite database, light and dark theme
- [x] HTTP file-sharing server and browser interface
- [x] FTP server (download only)
- [x] File and folder selection, QR code and link
- [x] Visitor accounts, access requests, approval and revocation
- [x] Notifications for access requests, with approve and reject actions
- [x] Image, video, audio, PDF and text previews
- [x] Admin account with file create / upload / rename / delete
- [x] Dashboard, downloads-per-day chart, activity log and user management

**🟡 Partly implemented**

- [ ] FTPS: works, with a self-signed certificate that changes when the app restarts
- [ ] Video playback: depends on the formats the visitor's browser supports; other files open in VLC through a temporary link

**🔭 Planned**

- [ ] Real-time chat between visitors and owner
- [ ] More advanced analytics
- [ ] Encrypted HTTP (HTTPS)

---

## 👨‍💻 Team

<div align="center">

<table>
<tr>
<td align="center" width="25%">
<a href="https://github.com/PankajKumarYdv">
<img src="https://github.com/PankajKumarYdv.png?size=120" width="100" style="border-radius:50%" alt="Pankaj Kumar"/><br/>
<b>Pankaj Kumar</b>
</a><br/>
<a href="https://github.com/PankajKumarYdv"><img src="https://img.shields.io/badge/GitHub-PankajKumarYdv-0A1736?style=flat-square&logo=github"/></a>
</td>
<td align="center" width="25%">
<a href="https://github.com/priyanshukur">
<img src="https://github.com/priyanshukur.png?size=120" width="100" style="border-radius:50%" alt="Priyanshu Kumar"/><br/>
<b>Priyanshu Kumar</b>
</a><br/>
<a href="https://github.com/priyanshukur"><img src="https://img.shields.io/badge/GitHub-priyanshukur-0A1736?style=flat-square&logo=github"/></a>
</td>
<td align="center" width="25%">
<a href="https://github.com/priyaabharti">
<img src="https://github.com/priyaabharti.png?size=120" width="100" style="border-radius:50%" alt="Priya Bharti"/><br/>
<b>Priya Bharti</b>
</a><br/>
<a href="https://github.com/priyaabharti"><img src="https://img.shields.io/badge/GitHub-priyaabharti-0A1736?style=flat-square&logo=github"/></a>
</td>
<td align="center" width="25%">
<a href="https://github.com/SauravPandey56">
<img src="https://github.com/SauravPandey56.png?size=120" width="100" style="border-radius:50%" alt="Saurav Pandey"/><br/>
<b>Saurav Pandey</b>
</a><br/>
<a href="https://github.com/SauravPandey56"><img src="https://img.shields.io/badge/GitHub-SauravPandey56-0A1736?style=flat-square&logo=github"/></a>
</td>
</tr>
</table>

🎓 Developed as a project at **Graphic Era Deemed To Be University**.

</div>

---

## 🤝 Contributing

Suggestions and bug reports are welcome. Open an **issue** to discuss a change, or send a **pull request**.

## 📄 License

This repository does not include a license yet, so no permission to reuse the code has been given. Contact the team if you want to use it.

---

<div align="center">

⭐ **If you like WiShare, give the repository a star and follow the team!** ⭐

[Made with ❤️ in India](https://madewithloveinindia.org/)

<img src="https://capsule-render.vercel.app/api?type=waving&color=0:06B6D4,50:2563EB,100:0A1736&height=120&section=footer" alt="footer" width="100%"/>

</div>

# My Media Server · Windows V1.2
A local media server for Windows 10/11, matching the Android TV browser experience. No accounts or subscription.

## Start on Windows
If Java 17 or newer is already installed, extract this ZIP and double-click Start-MyMediaServer.bat.
Otherwise build the portable Windows app with bundled Java:
1. Create a new GitHub repository, e.g. my-media-server-windows.
2. Upload the contents of the project folder, including the hidden .github/workflows/windows.yml file.
3. Actions → Build Windows portable server → Run workflow.
4. Download the artifact MyMediaServer-Windows-V1.2-portable. Extract all files together; double-click MyMediaServer.exe. It is an unsigned personal utility; no installer or paid dependency required. Do not run unknown modified copies.
5. Choose your home network adapter (usually Wi-Fi or Ethernet), add folders (internal/external drives), then Start server.
6. If Windows Firewall prompts, allow on **Private networks only**. Don't enable public access or port forwarding.
7. On your TV, look for My Media Server (Windows) in Connected Devices, or open the displayed HTTP address in the TV browser.

Keep the app running (minimise rather than close) and keep the PC awake while streaming. If desired create a shortcut to the portable EXE or batch file in the Windows Startup folder (Win+R, shell:startup); tick Start sharing when app opens. For security the app asks before starting local sharing.

## Features
- DLNA/UPnP discovery, categories plus Folders, HTTP seek/ranges, original files.
- TV browser: large thumbnail grid, folder filter, search, A–Z, recently opened history on that browser, full-screen media player, PDFs.
- Windows file thumbnails for common photos; for videos or music add a same-name JPG next to the file (e.g. Holiday.mp4 and Holiday.jpg). No automatic online artwork scraping, embedded video thumbnail extractor or transcoding.
- Optional exact duplicate hiding (SHA-256 on same-sized files); never deletes originals. Automatic rescan every five minutes if enabled. Large folders may take time, especially duplicates.
- Shared folder preferences persist across launches; current library is rebuilt each start.
- TV codecs and menu support vary. The DLNA root has Videos/Music/Photos/Folders; PDFs are available in the browser, not directly in DLNA. The Windows and Android servers are separate libraries on the same network; they do not sync.
- Only trusted networks: anyone on selected subnet can read selected media over HTTP. No authentication, remote access, or cloud transfer. Firewall private only.

## Verification
Java source compiled and protocol plus file index/thumbnail/duplicate tests run in development. Native Windows packaging, real TV compatibility, and actual GUI launch on Windows remain to be tested. GitHub Actions compiles and tests again then builds a portable app-image, not an MSI installer.

## V1.1 discovery repair
IPv4-only SSDP multicast sockets now explicitly bind/join the selected network adapter, show actual errors, and retry UDP 1900 if it is busy. Separate multicast announcements are sent even if the listener cannot bind. The status displays SSDP reply and announcement counters (sent announcements do not prove TV receipt).

If the browser works on your phone but Samsung cannot see the server:
1. Close V1 completely; run V1.1. Keep the same network selection and folders.
2. Check that the Windows network profile is Private (only on your trusted home network).
3. Windows Security → Firewall & network protection → Allow an app through firewall: allow MyMediaServer (or Java for the batch launcher) on Private only. Do not disable the firewall.
4. Open Connected Devices on Samsung, wait 15–30 seconds, then exit/reopen the menu. If needed restart TV.
5. If it still fails, note the SSDP counters and detailed error (hover over the diagnostics). Zero replies can mean the TV has not sent a compatible search, or multicast/UDP 1900 is blocked. A guest network, AP isolation, VPN or router multicast restrictions may interfere. No need to disable security services.

The browser server remains usable regardless of SSDP state. Windows and Samsung discovery still need real-device confirmation.

## V1.2: Custom server name
Stop the server, type your preferred name (e.g. Michelle) in Server name, click Save name, then Start server. The new name appears in the window, TV browser, and DLNA device description. Your name is remembered across launches, and your existing folder settings, UUID, and streaming port are unchanged. Some TVs cache device names; reopen Connected Devices or restart the TV if the old name persists. V1.1 discovery code is retained. Upgrade by closing the old app and running this one from the extracted folder or rebuilding the portable EXE.

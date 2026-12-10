package ssmp.sync;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.SaveTransferState;
import ssmp.protocol.TcpFrameQueue;
import ssmp.protocol.TlsChannel;

public final class SaveSyncCli {
    private static final int WINDOW_SIZE = 4;
    private static final String DEFAULT_TARGET_SLOT = "save_ssmp_coop";
    private static final String FRIEND_REQ_FILE = "ssmp_friend_req.json";
    private static final String FRIEND_REQ_FILE_DATA = "ssmp_friend_req.json.data";
    private static final String STATUS_FILE = "ssmp_sync_status.json";
    private static final String STATUS_FILE_DATA = "ssmp_sync_status.json.data";
    private static final String META_FILE = "ssmp_same_save_meta.json";
    private static final String META_FILE_DATA = "ssmp_same_save_meta.json.data";
    private static final String CLIENT_PREFS_FILE = "ssmp_client_prefs.json";
    private static final String CLIENT_PREFS_FILE_DATA = "ssmp_client_prefs.json.data";
    private static final String LOCK_FILE = "ssmp_sync_daemon.lock";
    private static final String DAEMON_LOG_FILE = "ssmp_sync_daemon.log";
    private static final long MAX_DAEMON_LOG_BYTES = 1024L * 1024L;
    private static final int MAX_DESCRIPTOR_BYTES = 2 * 1024 * 1024;
    private static final long MAX_CAMPAIGN_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 10;
    private static final long TRANSFER_TIMEOUT_MS = 180_000L;
    private static final int MAX_SIGNAL_RETRIES = 3;
    private static final DateTimeFormatter LOG_TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> WIN_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    public static final class Options {
        public String action = "";
        public Path savesDir;
        public Path configPath;
        public String host = "127.0.0.1";
        public int port = 25565;
        public String sha256 = "";
        public String playerName = "";
        public String targetSlot = DEFAULT_TARGET_SLOT;
        public long parentPid = -1L;
        public long parentStartEpochMs = -1L;
        public boolean startupPull = false;
        public boolean force = false;
        public long pollMs = 500L;
        public boolean cliHostSet = false;
        public boolean cliPortSet = false;
        public boolean cliShaSet = false;
        public boolean cliPlayerSet = false;
        public String accessToken = "";
        public boolean cliTokenSet = false;
    }

    public static final class SyncResult {
        public byte status;
        public int saveId;
        public int totalBytes;
        public String fingerprint = "";
        public String seedString = "";
        public String hostName = "";
        public Path savePath;
        public String message = "";
    }

    private SaveSyncCli() {}

    public static void main(String[] args) {
        try {
            Options opts = parseArgs(args);
            if ("download".equalsIgnoreCase(opts.action)) {
                SyncResult res = executeDownload(opts);
                if (res.status == SaveTransferState.STATUS_NO_SAVE) {
                    System.out.println("[SS-MP] 服务端当前暂无共享战役存档。");
                } else if (res.status == SaveTransferState.STATUS_UP_TO_DATE) {
                    System.out.println("[SS-MP] 本地联机档已是最新版本（无需重复下载），fp=" + res.fingerprint);
                } else {
                    System.out.println("[SS-MP] 下载并写入成功: " + res.savePath + " (发起=" + res.hostName + ", seed=" + res.seedString + ")");
                }
            } else if ("info".equalsIgnoreCase(opts.action)) {
                SyncResult res = executeInfo(opts);
                if (res.status == SaveTransferState.STATUS_NO_SAVE) {
                    System.out.println("[SS-MP] 服务端状态：暂无共享存档。");
                } else {
                    System.out.println("[SS-MP] 服务端共享存档：来源=" + res.hostName
                            + " | seed=" + res.seedString
                            + " | 大小=" + res.totalBytes + " bytes | fp=" + res.fingerprint);
                }
            } else if ("watch-friend".equalsIgnoreCase(opts.action) || "watch-auto".equalsIgnoreCase(opts.action)) {
                AtomicBoolean stopFlag = new AtomicBoolean(false);
                Runtime.getRuntime().addShutdownHook(new Thread(() -> stopFlag.set(true)));
                runWatchFriend(opts, stopFlag);
            } else {
                printUsage();
                System.exit(2);
            }
        } catch (Exception ex) {
            System.err.println("[SS-MP ERROR] " + ex.getMessage());
            System.exit(1);
        }
    }

    private static void printUsage() {
        System.out.println("Usage: SaveSyncCli <download|info|watch-friend> [options]");
        System.out.println("  --saves-dir <path>    Starsector saves directory");
        System.out.println("  --config <path>       ss_mp_client.json path");
        System.out.println("  --host <host>         Server host/IP");
        System.out.println("  --port <port>         Server TCP port");
        System.out.println("  --sha256 <hex>        Server TLS SHA-256 fingerprint");
        System.out.println("  --token <text>        Optional room access token");
        System.out.println("  --player <name>       Player display name");
        System.out.println("  --target-slot <name>  Target slot name (default: save_ssmp_coop)");
        System.out.println("  --force               Force full download even if local fingerprint matches");
        System.out.println("  --parent-pid <pid>    Exit automatically when parent process ends");
        System.out.println("  --startup-pull        Pull latest shared save once on watch-friend startup");
        System.out.println("  --poll-ms <ms>        Daemon poll interval in ms (default: 500)");
    }

    public static Options parseArgs(String[] args) throws IOException {
        Options o = new Options();
        if (args == null || args.length == 0) {
            return o;
        }
        o.action = args[0].trim();
        String hostOverride = null;
        Integer portOverride = null;
        String shaOverride = null;
        String playerOverride = null;
        String tokenOverride = null;

        for (int i = 1; i < args.length; i++) {
            String key = args[i];
            if ("--startup-pull".equals(key)) {
                o.startupPull = true;
                continue;
            }
            if ("--force".equals(key)) {
                o.force = true;
                continue;
            }
            if (i + 1 >= args.length) break;
            String val = args[++i];
            switch (key) {
                case "--saves-dir":
                    o.savesDir = Paths.get(val);
                    break;
                case "--config":
                    o.configPath = Paths.get(val);
                    break;
                case "--host":
                    hostOverride = val.trim();
                    break;
                case "--port":
                    portOverride = Integer.parseInt(val.trim());
                    break;
                case "--sha256":
                    shaOverride = val.trim();
                    break;
                case "--token":
                    tokenOverride = val.trim();
                    break;
                case "--player":
                    playerOverride = val.trim();
                    break;
                case "--target-slot":
                    if (!val.trim().isEmpty()) o.targetSlot = validateSlotName(val.trim(), "--target-slot");
                    break;
                case "--parent-pid":
                    o.parentPid = Long.parseLong(val.trim());
                    break;
                case "--poll-ms":
                    o.pollMs = Math.max(100L, Long.parseLong(val.trim()));
                    break;
                default:
                    break;
            }
        }

        o.targetSlot = validateSlotName(o.targetSlot, "--target-slot");
        if (o.parentPid > 0L) {
            o.parentStartEpochMs = ProcessHandle.of(o.parentPid)
                    .flatMap(p -> p.info().startInstant())
                    .map(Instant::toEpochMilli)
                    .orElse(-1L);
        }

        if (o.configPath != null && Files.isRegularFile(o.configPath)) {
            applyConfigJson(o, o.configPath, false);
        }
        if (o.savesDir != null) {
            Path prefs = resolveExistingCommonFile(o.savesDir.resolve("common"), CLIENT_PREFS_FILE_DATA, CLIENT_PREFS_FILE);
            if (prefs != null && Files.isRegularFile(prefs)) {
                try {
                    applyConfigJson(o, prefs, false);
                } catch (IOException ignored) {
                }
            }
        }
        if (hostOverride != null && !hostOverride.isEmpty()) {
            o.host = hostOverride;
            o.cliHostSet = true;
        }
        if (portOverride != null && portOverride > 0 && portOverride <= 65535) {
            o.port = portOverride;
            o.cliPortSet = true;
        }
        if (shaOverride != null) {
            o.sha256 = shaOverride;
            o.cliShaSet = true;
        }
        if (playerOverride != null && !playerOverride.isEmpty()) {
            o.playerName = playerOverride;
            o.cliPlayerSet = true;
        }
        if (tokenOverride != null) {
            o.accessToken = tokenOverride;
            o.cliTokenSet = true;
        }
        return o;
    }

    public static SyncResult executeInfo(Options opts) throws IOException {
        try (SyncSession net = new SyncSession(opts.host, opts.port, opts.sha256, opts.accessToken)) {
            net.connect();
            SaveTransferState.SaveSyncMsg req = new SaveTransferState.SaveSyncMsg();
            req.kind = SaveTransferState.KIND_QUERY_INFO;
            net.send(req);
            SaveTransferState.SaveSyncMsg meta = net.awaitKind(SaveTransferState.KIND_DOWNLOAD_META, 15_000L);
            SyncResult res = new SyncResult();
            res.status = meta.status;
            res.saveId = meta.saveId;
            res.totalBytes = meta.totalBytes;
            res.fingerprint = meta.fingerprint;
            res.seedString = meta.seedString;
            res.hostName = meta.hostName;
            res.message = meta.message;
            return res;
        }
    }

    public static SyncResult executeDownload(Options opts) throws IOException {
        if (opts.savesDir == null) {
            throw new IOException("Missing --saves-dir");
        }
        String slot = validateSlotName(opts.targetSlot, "--target-slot");
        Files.createDirectories(opts.savesDir);
        Path targetDir = opts.savesDir.resolve(slot).normalize();
        if (!targetDir.getParent().equals(opts.savesDir.toAbsolutePath().normalize())
                && !targetDir.getParent().equals(opts.savesDir.normalize())) {
            throw new IOException("Invalid target save slot path: " + slot);
        }
        Path commonDir = opts.savesDir.resolve("common");
        Files.createDirectories(commonDir);

        try (SlotLock ignoredLock = acquireSlotLock(commonDir.resolve("ssmp_slot_" + slot + ".lock"))) {
            Path existingMetaFile = resolveExistingCommonFile(commonDir, META_FILE_DATA, META_FILE);
            Path metaFile = commonDir.resolve(META_FILE_DATA);

            String knownFp = "";
            boolean hasValidCampaign = Files.isRegularFile(targetDir.resolve("descriptor.xml"))
                    && (Files.isRegularFile(targetDir.resolve("campaign.xml"))
                    || Files.isRegularFile(targetDir.resolve("campaign.xml.gz")));
            if (!opts.force && existingMetaFile != null && Files.isRegularFile(existingMetaFile) && hasValidCampaign) {
                String metaJson = Files.readString(existingMetaFile, StandardCharsets.UTF_8);
                String metaSlot = extractJsonString(metaJson, "slotName");
                if (metaSlot.isEmpty() || slot.equals(metaSlot)) {
                    knownFp = extractJsonString(metaJson, "fingerprint");
                }
            }

            byte[] zipBytes;
            SaveTransferState.SaveSyncMsg meta;
            try (SyncSession net = new SyncSession(opts.host, opts.port, opts.sha256, opts.accessToken)) {
                net.connect();
                SaveTransferState.SaveSyncMsg req = new SaveTransferState.SaveSyncMsg();
                req.kind = SaveTransferState.KIND_DOWNLOAD_REQ;
                req.fingerprint = knownFp;
                net.send(req);

                meta = net.awaitKind(SaveTransferState.KIND_DOWNLOAD_META, 15_000L);
                if (meta.status == SaveTransferState.STATUS_NO_SAVE || meta.status == SaveTransferState.STATUS_UP_TO_DATE) {
                    net.flushAndDisconnect();
                    SyncResult res = new SyncResult();
                    res.status = meta.status;
                    res.saveId = meta.saveId;
                    res.totalBytes = meta.totalBytes;
                    res.fingerprint = meta.fingerprint;
                    res.seedString = meta.seedString;
                    res.hostName = meta.hostName;
                    res.savePath = targetDir;
                    res.message = meta.message;
                    return res;
                }
                int expectedChunks = (meta.totalBytes + SaveTransferState.CHUNK_SIZE - 1) / SaveTransferState.CHUNK_SIZE;
                if (meta.status != SaveTransferState.STATUS_OK
                        || meta.totalBytes <= 0
                        || meta.totalBytes > SaveTransferState.MAX_SAVE_BYTES
                        || meta.totalChunks <= 0
                        || meta.totalChunks != expectedChunks) {
                    throw new IOException("Download rejected: invalid metadata (" + meta.message + ")");
                }

                byte[][] parts = new byte[meta.totalChunks][];
                int nextReq = 0;
                int received = 0;
                int inFlight = 0;
                long transferDeadline = System.currentTimeMillis() + TRANSFER_TIMEOUT_MS;
                while (received < meta.totalChunks) {
                    long remaining = transferDeadline - System.currentTimeMillis();
                    if (remaining <= 0L) {
                        throw new IOException("Download timed out after " + (TRANSFER_TIMEOUT_MS / 1000L) + "s");
                    }
                    while (nextReq < meta.totalChunks && inFlight < WINDOW_SIZE) {
                        SaveTransferState.SaveSyncMsg creq = new SaveTransferState.SaveSyncMsg();
                        creq.kind = SaveTransferState.KIND_DOWNLOAD_CHUNK_REQ;
                        creq.saveId = meta.saveId;
                        creq.chunkIndex = nextReq;
                        net.send(creq);
                        nextReq++;
                        inFlight++;
                    }
                    SaveTransferState.SaveSyncMsg msg = net.awaitAny(new byte[] {
                            SaveTransferState.KIND_DOWNLOAD_CHUNK, SaveTransferState.KIND_DOWNLOAD_META
                    }, Math.min(30_000L, remaining));
                    if (msg.kind == SaveTransferState.KIND_DOWNLOAD_META) {
                        throw new IOException("Server error during download: " + msg.message);
                    }
                    if (msg.saveId != meta.saveId || msg.data == null) continue;
                    if (msg.chunkIndex >= 0 && msg.chunkIndex < meta.totalChunks && parts[msg.chunkIndex] == null) {
                        parts[msg.chunkIndex] = msg.data;
                        received++;
                        inFlight = Math.max(0, inFlight - 1);
                    }
                }
                net.flushAndDisconnect();

                ByteArrayOutputStream assembled = new ByteArrayOutputStream(meta.totalBytes);
                for (int i = 0; i < meta.totalChunks; i++) {
                    if (parts[i] == null) throw new IOException("Missing save chunk " + i);
                    assembled.write(parts[i]);
                }
                zipBytes = assembled.toByteArray();
            }

            if (zipBytes.length != meta.totalBytes) {
                throw new IOException("Downloaded save size mismatch: expected " + meta.totalBytes + ", got " + zipBytes.length);
            }
            String actualFp = sha256Short(zipBytes);
            if (meta.fingerprint != null && !meta.fingerprint.isEmpty() && !meta.fingerprint.equals(actualFp)) {
                throw new IOException("Downloaded save checksum mismatch");
            }
            String storedFp = (meta.fingerprint != null && !meta.fingerprint.isEmpty()) ? meta.fingerprint : actualFp;

            Path tmpDir = opts.savesDir.resolve(slot + ".tmp");
            Path bakDir = opts.savesDir.resolve(slot + ".bak");
            deleteDirectoryQuietly(tmpDir);
            deleteDirectoryQuietly(bakDir);
            Files.createDirectories(tmpDir);

            try {
                try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
                    ZipEntry entry;
                    int entryCount = 0;
                    while ((entry = zis.getNextEntry()) != null) {
                        entryCount++;
                        if (entryCount > MAX_ZIP_ENTRIES) {
                            throw new IOException("Too many zip entries in shared save");
                        }
                        if (entry.isDirectory()) {
                            throw new IOException("Unexpected directory entry in shared save: " + entry.getName());
                        }
                        String name = entry.getName();
                        if (!"descriptor.xml".equals(name) && !"campaign.xml".equals(name) && !"campaign.xml.gz".equals(name)) {
                            throw new IOException("Unsafe zip entry in shared save: " + name);
                        }
                        Path out = tmpDir.resolve(name).normalize();
                        if (!out.getParent().equals(tmpDir.normalize())) {
                            throw new IOException("Invalid zip target path: " + name);
                        }
                        if ("descriptor.xml".equals(name)) {
                            byte[] rawDesc = readBoundedBytes(zis, MAX_DESCRIPTOR_BYTES, name);
                            String xml = rewriteDescriptorXml(new String(rawDesc, StandardCharsets.UTF_8), meta.hostName);
                            Files.writeString(out, xml, StandardCharsets.UTF_8);
                        } else {
                            copyBounded(zis, out, MAX_CAMPAIGN_BYTES, name);
                        }
                        zis.closeEntry();
                    }
                }

                if (!Files.isRegularFile(tmpDir.resolve("descriptor.xml"))
                        || (!Files.isRegularFile(tmpDir.resolve("campaign.xml"))
                        && !Files.isRegularFile(tmpDir.resolve("campaign.xml.gz")))) {
                    throw new IOException("Downloaded archive incomplete (missing descriptor or campaign xml)");
                }
                boolean movedOld = false;
                if (Files.exists(targetDir)) {
                    moveDirectoryWithRetry(targetDir, bakDir);
                    movedOld = true;
                }
                try {
                    moveDirectoryWithRetry(tmpDir, targetDir);
                } catch (IOException moveEx) {
                    if (movedOld && Files.exists(bakDir) && !Files.exists(targetDir)) {
                        try {
                            moveDirectoryWithRetry(bakDir, targetDir);
                        } catch (IOException rollbackEx) {
                            moveEx.addSuppressed(rollbackEx);
                        }
                    }
                    throw moveEx;
                }
                deleteDirectoryQuietly(bakDir);
            } catch (IOException ex) {
                deleteDirectoryQuietly(tmpDir);
                throw ex;
            }

            String metaJson = "{\n"
                    + "  \"fingerprint\": \"" + escapeJson(storedFp) + "\",\n"
                    + "  \"seedString\": \"" + escapeJson(meta.seedString) + "\",\n"
                    + "  \"hostName\": \"" + escapeJson(meta.hostName) + "\",\n"
                    + "  \"slotName\": \"" + escapeJson(slot) + "\",\n"
                    + "  \"syncedAtMs\": " + System.currentTimeMillis() + "\n"
                    + "}\n";
            Files.writeString(metaFile, metaJson, StandardCharsets.UTF_8);

            SyncResult res = new SyncResult();
            res.status = SaveTransferState.STATUS_OK;
            res.saveId = meta.saveId;
            res.totalBytes = zipBytes.length;
            res.fingerprint = storedFp;
            res.seedString = meta.seedString;
            res.hostName = meta.hostName;
            res.savePath = targetDir;
            return res;
        }
    }

    public static void runWatchFriend(Options opts, AtomicBoolean stopFlag) throws IOException {
        if (opts.savesDir == null) throw new IOException("Missing --saves-dir");
        Path commonDir = opts.savesDir.resolve("common");
        Files.createDirectories(commonDir);

        try (SlotLock lock = tryAcquireDaemonLock(commonDir)) {
            if (lock == null) return;
            appendDaemonLog(commonDir, "daemon started (targetSlot=" + opts.targetSlot + ", startupPull=" + opts.startupPull + ")");

            long lastHandledReqId = readStaleRequestId(commonDir, FRIEND_REQ_FILE_DATA, FRIEND_REQ_FILE);
            long retryReqId = 0L;
            int retryCount = 0;
            String curState = "idle";
            int curBytes = 0;
            String curFp = "";
            String curSeed = "";
            String curHost = "";
            String curMsg = "";

            if (opts.startupPull && !stopFlag.get() && isParentAlive(opts)) {
                try {
                    reloadConfigIfPresent(opts);
                    SyncResult res = executeDownload(opts);
                    curState = mapResultState(res.status);
                    curBytes = res.totalBytes;
                    curFp = res.fingerprint;
                    curSeed = res.seedString;
                    curHost = res.hostName;
                    curMsg = res.message != null ? res.message : "";
                    appendDaemonLog(commonDir, "startupPull state=" + curState + " bytes=" + curBytes + " fp=" + curFp);
                } catch (Exception ex) {
                    curState = "error";
                    curMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    appendDaemonLog(commonDir, "startupPull error: " + curMsg);
                }
            }

            long lastHeartbeat = 0L;

            while (!stopFlag.get() && isParentAlive(opts)) {
                long now = System.currentTimeMillis();
                if (now - lastHeartbeat >= 5_000L) {
                    writeStatusFile(commonDir, "friend", curState, lastHandledReqId, curBytes, curFp, curSeed, curHost, curMsg);
                    lastHeartbeat = now;
                }
                PendingRequest req = readPendingRequest(commonDir, FRIEND_REQ_FILE_DATA, FRIEND_REQ_FILE);
                if (req.requestId > lastHandledReqId) {
                    if (req.requestId != retryReqId) {
                        retryReqId = req.requestId;
                        retryCount = 0;
                    }
                    boolean prevForce = opts.force;
                    try {
                        opts.force = prevForce || req.force;
                        reloadConfigIfPresent(opts);
                        SyncResult res = executeDownload(opts);
                        lastHandledReqId = req.requestId;
                        retryCount = 0;
                        curState = mapResultState(res.status);
                        curBytes = res.totalBytes;
                        curFp = res.fingerprint;
                        curSeed = res.seedString;
                        curHost = res.hostName;
                        curMsg = res.message != null ? res.message : "";
                        appendDaemonLog(commonDir, "req=" + req.requestId + " force=" + req.force + " state=" + curState + " bytes=" + curBytes + " fp=" + curFp);
                    } catch (Exception ex) {
                        retryCount++;
                        String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                        if (retryCount >= MAX_SIGNAL_RETRIES) {
                            lastHandledReqId = req.requestId;
                            retryCount = 0;
                            curState = "error";
                            curMsg = errMsg;
                            appendDaemonLog(commonDir, "req=" + req.requestId + " failed: " + errMsg);
                        } else {
                            curState = "retrying";
                            curMsg = "retry " + retryCount + "/" + MAX_SIGNAL_RETRIES + ": " + errMsg;
                            appendDaemonLog(commonDir, "req=" + req.requestId + " " + curMsg);
                        }
                    } finally {
                        opts.force = prevForce;
                    }
                    writeStatusFile(commonDir, "friend", curState, lastHandledReqId, curBytes, curFp, curSeed, curHost, curMsg);
                    lastHeartbeat = System.currentTimeMillis();
                }
                sleepQuietly(opts.pollMs);
            }
            appendDaemonLog(commonDir, "daemon stopped");
        }
    }

    private static String mapResultState(byte status) {
        if (status == SaveTransferState.STATUS_OK) return "ok";
        if (status == SaveTransferState.STATUS_UP_TO_DATE) return "up_to_date";
        if (status == SaveTransferState.STATUS_NO_SAVE) return "no_save";
        return "error";
    }

    private static void reloadConfigIfPresent(Options opts) {
        if (opts.configPath != null && Files.isRegularFile(opts.configPath)) {
            try {
                applyConfigJson(opts, opts.configPath, true);
            } catch (IOException ignored) {
            }
        }
        if (opts.savesDir != null) {
            Path prefs = resolveExistingCommonFile(opts.savesDir.resolve("common"), CLIENT_PREFS_FILE_DATA, CLIENT_PREFS_FILE);
            if (prefs != null && Files.isRegularFile(prefs)) {
                try {
                    applyConfigJson(opts, prefs, true);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void applyConfigJson(Options opts, Path file, boolean respectCliFlags) throws IOException {
        String json = Files.readString(file, StandardCharsets.UTF_8);
        String cfgHost = extractJsonString(json, "serverHost");
        int cfgPort = extractJsonInt(json, "serverPort", -1);
        String cfgSha = extractJsonString(json, "serverCertificateSha256");
        String cfgPlayer = extractJsonString(json, "playerName");
        String cfgToken = extractJsonString(json, "accessToken");
        if ((!respectCliFlags || !opts.cliHostSet) && !cfgHost.isEmpty()) opts.host = cfgHost;
        if ((!respectCliFlags || !opts.cliPortSet) && cfgPort > 0 && cfgPort <= 65535) opts.port = cfgPort;
        if ((!respectCliFlags || !opts.cliShaSet) && json.contains("\"serverCertificateSha256\"")) opts.sha256 = cfgSha;
        if ((!respectCliFlags || !opts.cliPlayerSet) && !cfgPlayer.isEmpty()) opts.playerName = cfgPlayer;
        if ((!respectCliFlags || !opts.cliTokenSet) && json.contains("\"accessToken\"")) opts.accessToken = cfgToken;
    }

    private static Path resolveExistingCommonFile(Path commonDir, String dataName, String legacyName) {
        if (commonDir == null) return null;
        Path dataFile = commonDir.resolve(dataName);
        Path legacyFile = commonDir.resolve(legacyName);
        boolean hasData = Files.isRegularFile(dataFile);
        boolean hasLegacy = Files.isRegularFile(legacyFile);
        if (hasData && hasLegacy) {
            try {
                return Files.getLastModifiedTime(dataFile).compareTo(Files.getLastModifiedTime(legacyFile)) >= 0
                        ? dataFile : legacyFile;
            } catch (IOException ignored) {
                return dataFile;
            }
        }
        if (hasData) return dataFile;
        if (hasLegacy) return legacyFile;
        return dataFile;
    }

    private static long readStaleRequestId(Path commonDir, String dataName, String legacyName) {
        Path file = resolveExistingCommonFile(commonDir, dataName, legacyName);
        try {
            if (file == null || !Files.isRegularFile(file)) return 0L;
            String json = Files.readString(file, StandardCharsets.UTF_8);
            long reqId = extractJsonLong(json, "requestId", -1L);
            if (reqId <= 0L) reqId = extractJsonLong(json, "requestedAtMs", 0L);
            long ts = extractJsonLong(json, "requestedAtMs", 0L);
            if (ts > 0L && System.currentTimeMillis() - ts > 15_000L) {
                return Math.max(0L, reqId);
            }
        } catch (IOException ignored) {
        }
        return 0L;
    }

    private static final class PendingRequest {
        long requestId;
        boolean force;
    }

    private static PendingRequest readPendingRequest(Path commonDir, String dataName, String legacyName) {
        PendingRequest pr = new PendingRequest();
        Path file = resolveExistingCommonFile(commonDir, dataName, legacyName);
        try {
            if (file == null || !Files.isRegularFile(file)) return pr;
            String json = Files.readString(file, StandardCharsets.UTF_8);
            long reqId = extractJsonLong(json, "requestId", -1L);
            if (reqId <= 0L) reqId = extractJsonLong(json, "requestedAtMs", 0L);
            pr.requestId = Math.max(0L, reqId);
            pr.force = extractJsonBoolean(json, "force", false);
        } catch (IOException ignored) {
        }
        return pr;
    }

    private static void writeStatusFile(
            Path commonDir, String role, String state, long requestId,
            int totalBytes, String fp, String seed, String hostName, String message) {
        long now = System.currentTimeMillis();
        String json = "{\n"
                + "  \"role\": \"" + escapeJson(role) + "\",\n"
                + "  \"state\": \"" + escapeJson(state) + "\",\n"
                + "  \"requestId\": " + requestId + ",\n"
                + "  \"totalBytes\": " + totalBytes + ",\n"
                + "  \"fingerprint\": \"" + escapeJson(fp) + "\",\n"
                + "  \"seedString\": \"" + escapeJson(seed) + "\",\n"
                + "  \"hostName\": \"" + escapeJson(hostName) + "\",\n"
                + "  \"message\": \"" + escapeJson(message) + "\",\n"
                + "  \"updatedAtMs\": " + now + ",\n"
                + "  \"heartbeatAtMs\": " + now + "\n"
                + "}\n";
        Path target = commonDir.resolve(STATUS_FILE_DATA);
        Path tmp = commonDir.resolve(STATUS_FILE_DATA + ".tmp");
        try {
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try {
                Files.writeString(target, json, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        }
    }

    private static void appendDaemonLog(Path commonDir, String line) {
        try {
            Path logFile = commonDir.resolve(DAEMON_LOG_FILE);
            if (Files.isRegularFile(logFile) && Files.size(logFile) > MAX_DAEMON_LOG_BYTES) {
                Path oldFile = commonDir.resolve(DAEMON_LOG_FILE + ".1");
                Files.move(logFile, oldFile, StandardCopyOption.REPLACE_EXISTING);
            }
            String entry = "[" + LocalDateTime.now().format(LOG_TS_FMT) + "] " + line + System.lineSeparator();
            Files.writeString(logFile, entry, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }

    private static boolean isParentAlive(Options opts) {
        if (opts.parentPid <= 0L) return true;
        Optional<ProcessHandle> ph = ProcessHandle.of(opts.parentPid);
        if (ph.isEmpty() || !ph.get().isAlive()) return false;
        if (opts.parentStartEpochMs > 0L) {
            Optional<Instant> start = ph.get().info().startInstant();
            if (start.isPresent() && Math.abs(start.get().toEpochMilli() - opts.parentStartEpochMs) > 1000L) {
                return false;
            }
        }
        return true;
    }

    private static String validateSlotName(String name, String paramName) throws IOException {
        if (name == null || name.trim().isEmpty()) {
            throw new IOException("Empty " + paramName);
        }
        String trimmed = name.trim();
        if (".".equals(trimmed) || "..".equals(trimmed)
                || trimmed.contains("..") || trimmed.endsWith(".") || trimmed.endsWith(" ")) {
            throw new IOException("Unsafe " + paramName + ": " + trimmed);
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == '/' || c == '\\' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                throw new IOException("Unsafe " + paramName + ": " + trimmed);
            }
        }
        int dot = trimmed.indexOf('.');
        String base = (dot >= 0 ? trimmed.substring(0, dot) : trimmed).toUpperCase(Locale.ROOT);
        if (WIN_RESERVED_NAMES.contains(base)) {
            throw new IOException("Reserved Windows filename in " + paramName + ": " + trimmed);
        }
        return trimmed;
    }

    private static void moveDirectoryWithRetry(Path src, Path dst) throws IOException {
        IOException last = null;
        long[] waits = {100L, 200L, 400L, 800L, 1200L};
        for (int attempt = 0; attempt <= waits.length; attempt++) {
            try {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException ex) {
                last = ex;
                if (attempt < waits.length) {
                    sleepQuietly(waits[attempt]);
                }
            }
        }
        throw last;
    }

    private static byte[] readBoundedBytes(InputStream in, int maxBytes, String entryName) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(65536, maxBytes));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n == 0) continue;
            total += n;
            if (total > maxBytes) {
                throw new IOException("Zip entry exceeds limit (" + maxBytes + " bytes): " + entryName);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void copyBounded(InputStream in, Path dest, long maxBytes, String entryName) throws IOException {
        byte[] buf = new byte[16384];
        long total = 0L;
        try (OutputStream out = Files.newOutputStream(dest, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) continue;
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Zip entry exceeds limit (" + maxBytes + " bytes): " + entryName);
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static final class SlotLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;

        SlotLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            try {
                if (lock != null && lock.isValid()) lock.release();
            } catch (IOException ignored) {
            }
            try {
                if (channel != null) channel.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static SlotLock tryAcquireDaemonLock(Path commonDir) throws IOException {
        Path lockFile = commonDir.resolve(LOCK_FILE);
        FileChannel ch = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock fl = ch.tryLock();
            if (fl == null) {
                ch.close();
                return null;
            }
            return new SlotLock(ch, fl);
        } catch (OverlappingFileLockException ex) {
            ch.close();
            return null;
        } catch (IOException ex) {
            ch.close();
            throw ex;
        }
    }

    private static SlotLock acquireSlotLock(Path lockFile) throws IOException {
        FileChannel ch = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        long deadline = System.currentTimeMillis() + 30_000L;
        while (true) {
            try {
                FileLock fl = ch.lock();
                return new SlotLock(ch, fl);
            } catch (OverlappingFileLockException ex) {
                if (System.currentTimeMillis() > deadline) {
                    ch.close();
                    throw new IOException("Timed out waiting for slot lock: " + lockFile.getFileName());
                }
                sleepQuietly(50L);
            } catch (IOException ex) {
                ch.close();
                throw ex;
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(Math.max(50L, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String rewriteDescriptorXml(String xml, String hostName) {
        String safeHost = (hostName != null && !hostName.isEmpty()) ? hostName : "Host";
        String escaped = escapeXml("[SSMP联机] " + safeHost);
        String out = Pattern.compile("<characterName>.*?</characterName>", Pattern.DOTALL)
                .matcher(xml)
                .replaceFirst(Matcher.quoteReplacement("<characterName>" + escaped + "</characterName>"));
        out = out.replace("<autosave>true</autosave>", "<autosave>false</autosave>");
        return out;
    }

    private static String escapeXml(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (!(cp == 0x9 || cp == 0xA || cp == 0xD
                    || (cp >= 0x20 && cp <= 0xD7FF)
                    || (cp >= 0xE000 && cp <= 0xFFFD)
                    || (cp >= 0x10000 && cp <= 0x10FFFF))) {
                continue;
            }
            if (cp == '&') sb.append("&amp;");
            else if (cp == '<') sb.append("&lt;");
            else if (cp == '>') sb.append("&gt;");
            else sb.appendCodePoint(cp);
        }
        return sb.toString();
    }

    private static String extractJsonString(String json, String key) {
        if (json == null || key == null) return "";
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        if (m.find()) {
            return unescapeJsonString(m.group(1));
        }
        return "";
    }

    private static String unescapeJsonString(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('\\') < 0) return raw == null ? "" : raw;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 >= raw.length()) {
                sb.append(c);
                continue;
            }
            char next = raw.charAt(++i);
            switch (next) {
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'u':
                    if (i + 4 < raw.length()) {
                        try {
                            sb.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (NumberFormatException ignored) {
                            sb.append("\\u");
                        }
                    } else {
                        sb.append("\\u");
                    }
                    break;
                default:
                    sb.append(next);
                    break;
            }
        }
        return sb.toString();
    }

    private static int extractJsonInt(String json, String key, int fallback) {
        if (json == null || key == null) return fallback;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*([0-9]+)").matcher(json);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static long extractJsonLong(String json, String key, long fallback) {
        if (json == null || key == null) return fallback;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?[0-9]+)").matcher(json);
        if (m.find()) {
            try {
                return Long.parseLong(m.group(1));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static boolean extractJsonBoolean(String json, String key, boolean fallback) {
        if (json == null || key == null) return fallback;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(true|false)").matcher(json);
        if (m.find()) {
            return "true".equals(m.group(1));
        }
        return fallback;
    }

    private static String escapeJson(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c == '\b') sb.append("\\b");
            else if (c == '\f') sb.append("\\f");
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String sha256Short(byte[] data) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (Exception ex) {
            throw new IOException("SHA-256 unavailable", ex);
        }
    }

    private static void deleteDirectoryQuietly(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            List<Path> all = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : all) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static final class SyncSession implements AutoCloseable {
        private final String host;
        private final int port;
        private final String sha256;
        private final String accessToken;
        private Selector selector;
        private SocketChannel channel;
        private TlsChannel tls;
        private ByteChannel transport;
        private SelectionKey key;
        private final TcpFrameQueue outbound = new TcpFrameQueue();
        private final ByteBuffer readBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE + 2);
        private final ByteBuffer sendScratch = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);
        private final ArrayDeque<SaveTransferState.SaveSyncMsg> inbox = new ArrayDeque<>();
        private boolean joined = false;
        private String rejectReason = "";

        SyncSession(String host, int port, String sha256, String accessToken) {
            this.host = (host != null && !host.isEmpty()) ? host.trim() : "127.0.0.1";
            this.port = port > 0 ? port : 25565;
            this.sha256 = sha256 != null ? sha256.trim() : "";
            this.accessToken = accessToken != null ? accessToken.trim() : "";
        }

        void connect() throws IOException {
            selector = Selector.open();
            channel = SocketChannel.open();
            channel.configureBlocking(false);
            channel.setOption(StandardSocketOptions.TCP_NODELAY, Boolean.TRUE);
            channel.setOption(StandardSocketOptions.SO_KEEPALIVE, Boolean.TRUE);
            channel.connect(new InetSocketAddress(host, port));
            key = channel.register(selector, SelectionKey.OP_CONNECT);
            long deadline = System.currentTimeMillis() + 8_000L;
            while (!channel.finishConnect()) {
                if (System.currentTimeMillis() > deadline) throw new IOException("Connect timed out: " + host + ":" + port);
                selector.select(50L);
                selector.selectedKeys().clear();
            }

            boolean local = sha256.isEmpty()
                    && ((InetSocketAddress) channel.getRemoteAddress()).getAddress().isLoopbackAddress()
                    && (host.equalsIgnoreCase("localhost") || host.matches("[0-9.]+") || host.indexOf(':') >= 0);
            if (!local) {
                tls = new TlsChannel(channel, buildSslEngine(host, port, sha256));
                transport = tls;
            } else {
                transport = channel;
            }

            ByteBuffer join = ByteBuffer.allocate(320);
            NetProtocol.encodeJoinReq(join, "__ssmp_sync__", 0L, accessToken);
            outbound.add(join.flip());

            long joinDeadline = System.currentTimeMillis() + 10_000L;
            while (!joined) {
                if (!rejectReason.isEmpty()) throw new IOException("服务端拒绝连接：" + rejectReason);
                if (System.currentTimeMillis() > joinDeadline) throw new IOException("Join ack timeout");
                stepIo(50L);
            }
        }

        void send(SaveTransferState.SaveSyncMsg msg) throws IOException {
            sendScratch.clear();
            NetProtocol.encodeSaveSync(sendScratch, NetProtocol.PKT_C2S_SAVE_SYNC, msg);
            sendScratch.flip();
            ByteBuffer frame = ByteBuffer.allocate(sendScratch.remaining());
            frame.put(sendScratch).flip();
            outbound.add(frame);
        }

        SaveTransferState.SaveSyncMsg awaitKind(byte expectedKind, long timeoutMs) throws IOException {
            return awaitAny(new byte[] { expectedKind }, timeoutMs);
        }

        SaveTransferState.SaveSyncMsg awaitAny(byte[] kinds, long timeoutMs) throws IOException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                while (!inbox.isEmpty()) {
                    SaveTransferState.SaveSyncMsg m = inbox.removeFirst();
                    for (byte k : kinds) {
                        if (m.kind == k) return m;
                    }
                }
                if (System.currentTimeMillis() > deadline) {
                    throw new IOException("Timed out waiting for save sync response");
                }
                stepIo(25L);
            }
        }

        void flushAndDisconnect() throws IOException {
            long drainDeadline = System.currentTimeMillis() + 3_000L;
            while ((!outbound.isEmpty() || (tls != null && tls.wantsWrite())) && System.currentTimeMillis() < drainDeadline) {
                stepIo(15L);
            }
            ByteBuffer disc = ByteBuffer.allocate(16);
            NetProtocol.encodeSimple(disc, NetProtocol.PKT_C2S_DISCONNECT);
            outbound.add(disc.flip());
            long closeDeadline = System.currentTimeMillis() + 500L;
            while ((!outbound.isEmpty() || (tls != null && tls.wantsWrite())) && System.currentTimeMillis() < closeDeadline) {
                try {
                    if (tls != null) tls.pump();
                    outbound.flush(transport);
                    if (outbound.isEmpty() && (tls == null || !tls.wantsWrite())) {
                        break;
                    }
                    stepIo(10L);
                } catch (IOException ignored) {
                    break;
                }
            }
        }

        private void stepIo(long selectMs) throws IOException {
            if (tls != null) tls.pump();
            outbound.flush(transport);
            int read = transport.read(readBuf);
            if (read < 0) throw new IOException("Connection closed by server");
            if (read > 0) {
                readBuf.flip();
                while (readBuf.remaining() >= 2) {
                    int len = readBuf.getShort(readBuf.position()) & 0xFFFF;
                    if (len < 4 || len > NetProtocol.MAX_PACKET_SIZE) throw new IOException("Invalid frame size: " + len);
                    if (readBuf.remaining() < len + 2) break;
                    readBuf.position(readBuf.position() + 2);
                    ByteBuffer payload = readBuf.slice();
                    payload.limit(len);
                    readBuf.position(readBuf.position() + len);
                    handleIncoming(payload);
                }
                readBuf.compact();
            }
            int ops = SelectionKey.OP_READ;
            if ((!outbound.isEmpty() && (tls == null || tls.readyToWrite())) || (tls != null && tls.wantsWrite())) {
                ops |= SelectionKey.OP_WRITE;
            }
            key.interestOps(ops);
            if (tls != null && tls.bufferedInput()) return;
            selector.select(selectMs);
            selector.selectedKeys().clear();
        }

        private void handleIncoming(ByteBuffer payload) {
            byte pkt = NetProtocol.readHeader(payload);
            if (pkt == NetProtocol.PKT_S2C_JOIN_ACK) {
                NetProtocol.decodeJoinAck(payload);
                joined = true;
            } else if (pkt == NetProtocol.PKT_S2C_JOIN_REJECT) {
                String r = NetProtocol.decodeJoinReject(payload);
                rejectReason = (r != null && !r.isEmpty()) ? r : "房间口令错误或无法接入";
            } else if (pkt == NetProtocol.PKT_S2C_SAVE_SYNC) {
                inbox.addLast(NetProtocol.decodeSaveSync(payload));
            }
        }

        @Override
        public void close() {
            if (channel != null) {
                try { channel.close(); } catch (IOException ignored) {}
            }
            if (selector != null) {
                try { selector.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static SSLEngine buildSslEngine(String host, int port, String fingerprint) throws IOException {
        try {
            SSLContext context;
            if (fingerprint == null || fingerprint.isBlank()) {
                context = SSLContext.getDefault();
            } else {
                byte[] expected = HexFormat.of().parseHex(fingerprint.replace(":", "").trim());
                if (expected.length != 32) throw new IOException("Expected a 32-byte SHA-256 certificate fingerprint");
                X509TrustManager pin = new X509TrustManager() {
                    public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                        if (chain == null || chain.length == 0) throw new CertificateException("Missing TLS certificate");
                        chain[0].checkValidity();
                        try {
                            if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()))) {
                                throw new CertificateException("Server certificate fingerprint mismatch");
                            }
                        } catch (java.security.NoSuchAlgorithmException ex) {
                            throw new CertificateException(ex);
                        }
                    }

                    public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                        throw new CertificateException("Client certificates unsupported");
                    }

                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                };
                context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[] { pin }, new SecureRandom());
            }
            SSLEngine engine = context.createSSLEngine(host, port);
            engine.setUseClientMode(true);
            SSLParameters params = engine.getSSLParameters();
            params.setProtocols(new String[] { "TLSv1.3" });
            if (fingerprint == null || fingerprint.isBlank()) {
                params.setEndpointIdentificationAlgorithm("HTTPS");
            }
            engine.setSSLParameters(params);
            return engine;
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IOException("TLS setup failed: " + ex.getMessage(), ex);
        }
    }
}

package ssmp.server.campaign;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import ssmp.combat.MemberCodec;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.RoomState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.TcpFrameQueue;
import ssmp.server.ServerConfig;

public final class BattleWorkerManager {
    public static final class WorkerEvent {
        public static final int TYPE_READY = 1;
        public static final int TYPE_RESULT = 2;

        public final int type;
        public final int encounterId;
        public final int port;
        public final ShadowCampaignState.BattleResultData result;

        WorkerEvent(int type, int encounterId, int port, ShadowCampaignState.BattleResultData result) {
            this.type = type;
            this.encounterId = encounterId;
            this.port = port;
            this.result = result;
        }
    }

    private static final class WorkerSlot {
        final int workerId;
        int port;
        volatile Process process;
        Thread logThread;
        volatile boolean processReady = false;
        long startedAtMs = 0L;

        SocketChannel ctrlCh;
        final TcpFrameQueue outbound = new TcpFrameQueue();
        final ByteBuffer readBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE + 2);
        boolean ctrlConnecting = false;
        boolean ctrlJoined = false;
        boolean ctrlRegistered = false;
        int workerBattleEpoch = 0;
        byte workerRoomPhase = -1;
        long lastPingSentMs = 0L;
        long lastPongMs = 0L;
        long nextCtrlConnectMs = 0L;
        int ctrlConnectFailures = 0;

        int assignedEncounterId = 0;
        int queuedInitiatorPlayerId = 0;
        String queuedInitiatorName = "";
        String queuedTitle = "";
        byte[] queuedCompressedBundle = null;
        boolean encounterDispatched = false;
        boolean encounterReadySent = false;
        long dispatchDeadlineMs = 0L;
        final Set<String> participantNames = new HashSet<>();

        WorkerSlot(int workerId) {
            this.workerId = workerId;
        }
    }

    private static final long DISPATCH_TIMEOUT_MS = 45_000L;
    private static final long CTRL_PING_INTERVAL_MS = 2_000L;
    private static final long CTRL_PONG_TIMEOUT_MS = 15_000L;
    private static final long CTRL_RECONNECT_BACKOFF_MS = 500L;
    private static final int CTRL_MAX_FAILURES = 10;

    private final ServerConfig config;
    private final List<WorkerSlot> workers = new CopyOnWriteArrayList<>();
    private final ByteBuffer sendBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);
    private boolean shutdownHookAdded = false;
    private volatile boolean shuttingDown = false;

    public BattleWorkerManager(ServerConfig config) {
        this.config = config;
    }

    public int dispatchEncounter(
            int encounterId,
            int initiatorPlayerId,
            String initiatorName,
            String title,
            CampaignBattleBundle bundle) {
        if (shuttingDown || config == null || config.campaignMaxBattleWorkers <= 0
                || encounterId <= 0 || bundle == null) {
            return 0;
        }
        byte[] compressed;
        try {
            MemberCodec.validateVanillaBundle(bundle);
            compressed = bundle.toCompressedBytes();
        } catch (Exception ex) {
            System.err.println("[ss-server] Worker bundle validation failed for encounter #" + encounterId + ": " + ex.getMessage());
            return 0;
        }

        WorkerSlot chosen = null;
        for (WorkerSlot slot : workers) {
            if (slot.assignedEncounterId == 0 && slot.process != null && slot.process.isAlive()
                    && slot.ctrlRegistered && slot.workerRoomPhase == RoomState.WAITING) {
                chosen = slot;
                break;
            }
        }
        if (chosen == null) {
            for (WorkerSlot slot : workers) {
                if (slot.assignedEncounterId == 0 && (slot.process == null || !slot.process.isAlive())) {
                    if (spawnWorker(slot)) {
                        chosen = slot;
                        break;
                    }
                }
            }
        }
        if (chosen == null && workers.size() < config.campaignMaxBattleWorkers) {
            WorkerSlot slot = new WorkerSlot(workers.size() + 1);
            if (spawnWorker(slot)) {
                workers.add(slot);
                chosen = slot;
            }
        }
        if (chosen == null) {
            for (WorkerSlot slot : workers) {
                if (slot.assignedEncounterId == 0 && slot.process != null && slot.process.isAlive() && slot.ctrlRegistered) {
                    chosen = slot;
                    break;
                }
            }
        }
        if (chosen == null) {
            for (WorkerSlot slot : workers) {
                if (slot.assignedEncounterId == 0 && slot.process != null && slot.process.isAlive()) {
                    chosen = slot;
                    break;
                }
            }
        }
        if (chosen == null) {
            return 0;
        }

        chosen.assignedEncounterId = encounterId;
        chosen.queuedInitiatorPlayerId = initiatorPlayerId;
        chosen.queuedInitiatorName = initiatorName != null ? initiatorName : "";
        chosen.queuedTitle = title != null ? title : "";
        chosen.queuedCompressedBundle = compressed;
        chosen.encounterDispatched = false;
        chosen.encounterReadySent = false;
        chosen.dispatchDeadlineMs = System.currentTimeMillis() + DISPATCH_TIMEOUT_MS;
        chosen.participantNames.clear();
        if (!chosen.queuedInitiatorName.isEmpty()) {
            chosen.participantNames.add(chosen.queuedInitiatorName.toLowerCase());
        }
        return chosen.port;
    }

    public List<WorkerEvent> tick() {
        List<WorkerEvent> events = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (WorkerSlot slot : workers) {
            if (slot.process == null) continue;

            if (!slot.process.isAlive()) {
                int lostEncId = slot.assignedEncounterId;
                closeControlChannel(slot);
                slot.process = null;
                slot.processReady = false;
                if (lostEncId > 0) {
                    clearSlotEncounter(slot);
                    events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, lostEncId, slot.port, makeAbortedResult(lostEncId)));
                }
                continue;
            }

            if (!slot.processReady) {
                if (slot.assignedEncounterId > 0 && now > slot.dispatchDeadlineMs) {
                    int timedOutEnc = slot.assignedEncounterId;
                    clearSlotEncounter(slot);
                    restartWorker(slot);
                    events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, timedOutEnc, slot.port, makeAbortedResult(timedOutEnc)));
                }
                continue;
            }

            if (slot.ctrlCh == null) {
                if (slot.assignedEncounterId > 0 && now > slot.dispatchDeadlineMs) {
                    int timedOutEnc = slot.assignedEncounterId;
                    clearSlotEncounter(slot);
                    restartWorker(slot);
                    events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, timedOutEnc, slot.port, makeAbortedResult(timedOutEnc)));
                    continue;
                }
                if (now >= slot.nextCtrlConnectMs) {
                    tryOpenControlChannel(slot, now);
                }
                continue;
            }

            try {
                if (slot.ctrlConnecting) {
                    if (!slot.ctrlCh.finishConnect()) {
                        if (slot.assignedEncounterId > 0 && now > slot.dispatchDeadlineMs) {
                            int timedOutEnc = slot.assignedEncounterId;
                            clearSlotEncounter(slot);
                            restartWorker(slot);
                            events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, timedOutEnc, slot.port, makeAbortedResult(timedOutEnc)));
                        }
                        continue;
                    }
                    slot.ctrlConnecting = false;
                    slot.ctrlConnectFailures = 0;
                    slot.lastPongMs = now;
                    sendBuf.clear();
                    NetProtocol.encodeJoinReq(sendBuf, "__ssmp_camp__:__worker_ctrl__", 0L, "");
                    sendBuf.flip();
                    slot.outbound.add(sendBuf.duplicate());
                }

                if (slot.ctrlJoined) {
                    if (now - slot.lastPongMs > CTRL_PONG_TIMEOUT_MS) {
                        throw new IOException("Worker control pong timeout");
                    }
                    if (now - slot.lastPingSentMs >= CTRL_PING_INTERVAL_MS) {
                        slot.lastPingSentMs = now;
                        sendBuf.clear();
                        NetProtocol.encodePingPong(sendBuf, NetProtocol.PKT_C2S_PING, System.nanoTime());
                        sendBuf.flip();
                        slot.outbound.add(sendBuf.duplicate());
                    }
                }

                if (slot.assignedEncounterId > 0
                        && !slot.encounterDispatched
                        && slot.ctrlRegistered
                        && slot.workerBattleEpoch > 0
                        && slot.workerRoomPhase == RoomState.WAITING
                        && slot.queuedCompressedBundle != null) {
                    dispatchQueuedBundle(slot);
                }

                slot.outbound.flush(slot.ctrlCh);

                int r = slot.ctrlCh.read(slot.readBuf);
                if (r < 0) {
                    throw new IOException("Worker control channel closed");
                }
                if (r > 0) {
                    slot.readBuf.flip();
                    while (slot.readBuf.remaining() >= 2) {
                        slot.readBuf.mark();
                        int pktLen = slot.readBuf.getShort() & 0xFFFF;
                        if (pktLen <= 0 || pktLen > NetProtocol.MAX_PACKET_SIZE) {
                            throw new IOException("Invalid packet length from worker");
                        }
                        if (slot.readBuf.remaining() < pktLen) {
                            slot.readBuf.reset();
                            break;
                        }
                        int oldLimit = slot.readBuf.limit();
                        slot.readBuf.limit(slot.readBuf.position() + pktLen);
                        ByteBuffer slice = slot.readBuf.slice();
                        slot.readBuf.position(slot.readBuf.limit());
                        slot.readBuf.limit(oldLimit);
                        handleWorkerPacket(slot, slice, events, now);
                    }
                    slot.readBuf.compact();
                }

                if (slot.assignedEncounterId > 0 && !slot.encounterReadySent && now > slot.dispatchDeadlineMs) {
                    int timedOutEnc = slot.assignedEncounterId;
                    abortEncounter(timedOutEnc);
                    restartWorker(slot);
                    events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, timedOutEnc, slot.port, makeAbortedResult(timedOutEnc)));
                }
            } catch (IOException | RuntimeException e) {
                System.err.println("[ss-server] Worker #" + slot.workerId + " control error: " + e.getMessage());
                int lostEncId = slot.assignedEncounterId;
                closeControlChannel(slot);
                if (lostEncId > 0) {
                    clearSlotEncounter(slot);
                    restartWorker(slot);
                    events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, lostEncId, slot.port, makeAbortedResult(lostEncId)));
                }
            }
        }
        return events;
    }

    public boolean abortEncounter(int encounterId) {
        if (encounterId <= 0) return false;
        for (WorkerSlot slot : workers) {
            if (slot.assignedEncounterId == encounterId) {
                if (slot.ctrlCh != null && slot.ctrlCh.isOpen() && slot.ctrlRegistered) {
                    try {
                        ShadowCampaignState.ShadowCmd abortCmd = new ShadowCampaignState.ShadowCmd();
                        abortCmd.cmdType = ShadowCampaignState.CMD_ABORT_DETACHED_BATTLE;
                        abortCmd.locationSeq = encounterId;
                        sendBuf.clear();
                        NetProtocol.encodeShadowCmd(sendBuf, NetProtocol.PKT_C2S_SHADOW_CMD, abortCmd);
                        sendBuf.flip();
                        slot.outbound.add(sendBuf.duplicate());
                        slot.outbound.flush(slot.ctrlCh);
                    } catch (IOException ignored) {}
                }
                clearSlotEncounter(slot);
                return true;
            }
        }
        return false;
    }

    public void recordParticipant(int encounterId, String cleanPlayerName) {
        if (encounterId <= 0 || cleanPlayerName == null || cleanPlayerName.trim().isEmpty()) return;
        String key = cleanPlayerName.trim().toLowerCase();
        for (WorkerSlot slot : workers) {
            if (slot.assignedEncounterId == encounterId) {
                slot.participantNames.add(key);
                return;
            }
        }
    }

    public boolean hasAssignedEncounter(int encounterId) {
        if (encounterId <= 0) return false;
        for (WorkerSlot slot : workers) {
            if (slot.assignedEncounterId == encounterId) return true;
        }
        return false;
    }

    public int resolvePortForEncounter(int encounterId) {
        if (encounterId <= 0) return 0;
        for (WorkerSlot slot : workers) {
            if (slot.assignedEncounterId == encounterId && slot.process != null && slot.process.isAlive()) {
                return slot.port;
            }
        }
        return 0;
    }

    public int resolvePortForInitiator(String cleanPlayerName) {
        if (cleanPlayerName == null || cleanPlayerName.trim().isEmpty()) return 0;
        String key = cleanPlayerName.trim().toLowerCase();
        for (WorkerSlot slot : workers) {
            if (slot.assignedEncounterId > 0
                    && slot.process != null && slot.process.isAlive()
                    && (key.equals(slot.queuedInitiatorName.toLowerCase()) || slot.participantNames.contains(key))) {
                return slot.port;
            }
        }
        return 0;
    }

    public String getStatusSummary() {
        int alive = 0;
        int busy = 0;
        for (WorkerSlot slot : workers) {
            if (slot.process != null && slot.process.isAlive()) {
                alive++;
                if (slot.assignedEncounterId > 0) busy++;
            }
        }
        return "workers=" + alive + "/" + (config != null ? config.campaignMaxBattleWorkers : 0) + " busy=" + busy;
    }

    public void shutdownAll() {
        shuttingDown = true;
        for (WorkerSlot slot : workers) {
            closeControlChannel(slot);
            if (slot.process != null) {
                try {
                    if (slot.process.isAlive()) {
                        slot.process.destroy();
                        if (!slot.process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                            slot.process.destroyForcibly();
                        }
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    try { slot.process.destroyForcibly(); } catch (Throwable ignored) {}
                } catch (Throwable ignored) {
                    try { slot.process.destroyForcibly(); } catch (Throwable ignored2) {}
                }
                slot.process = null;
            }
            slot.processReady = false;
            clearSlotEncounter(slot);
        }
    }

    private void handleWorkerPacket(WorkerSlot slot, ByteBuffer buf, List<WorkerEvent> events, long now) throws IOException {
        byte pktType = NetProtocol.readHeader(buf);
        switch (pktType) {
            case NetProtocol.PKT_S2C_PONG: {
                NetProtocol.decodePingPong(buf);
                slot.lastPongMs = now;
                break;
            }
            case NetProtocol.PKT_S2C_JOIN_ACK: {
                NetProtocol.JoinAck ack = NetProtocol.decodeJoinAck(buf);
                slot.ctrlJoined = true;
                slot.lastPongMs = now;
                slot.workerBattleEpoch = ack.battleEpoch;
                if (!slot.ctrlRegistered) {
                    ShadowCampaignState.ShadowCmd reg = new ShadowCampaignState.ShadowCmd();
                    reg.cmdType = ShadowCampaignState.CMD_REGISTER_HOST;
                    sendBuf.clear();
                    NetProtocol.encodeShadowCmd(sendBuf, NetProtocol.PKT_C2S_SHADOW_CMD, reg);
                    sendBuf.flip();
                    slot.outbound.add(sendBuf.duplicate());
                    slot.ctrlRegistered = true;
                }
                break;
            }
            case NetProtocol.PKT_S2C_ROOM: {
                RoomState room = NetProtocol.decodeRoom(buf);
                slot.workerBattleEpoch = room.epoch;
                slot.workerRoomPhase = room.phase;
                if (slot.assignedEncounterId > 0
                        && !slot.encounterReadySent
                        && room.phase == RoomState.CAMPAIGN_CLAIM
                        && room.campaignBundleId == slot.assignedEncounterId * 100) {
                    slot.encounterReadySent = true;
                    events.add(new WorkerEvent(WorkerEvent.TYPE_READY, slot.assignedEncounterId, slot.port, null));
                }
                break;
            }
            case NetProtocol.PKT_S2C_SHADOW_BATTLE_RESULT: {
                ShadowCampaignState.BattleResultData res = NetProtocol.decodeShadowBattleResult(buf);
                int matchEncId = res.encounterId > 0 ? res.encounterId : slot.assignedEncounterId;
                if (matchEncId > 0 && slot.assignedEncounterId == matchEncId) {
                    res.encounterId = matchEncId;
                    clearSlotEncounter(slot);
                    events.add(new WorkerEvent(WorkerEvent.TYPE_RESULT, matchEncId, slot.port, res));
                }
                break;
            }
            default:
                break;
        }
    }

    private void dispatchQueuedBundle(WorkerSlot slot) throws IOException {
        ShadowCampaignState.ShadowCmd prep = new ShadowCampaignState.ShadowCmd();
        prep.cmdType = ShadowCampaignState.CMD_PREPARE_DETACHED_BATTLE;
        prep.locationSeq = slot.assignedEncounterId;
        prep.fromPlayerId = slot.queuedInitiatorPlayerId;
        prep.fromPlayerName = slot.queuedInitiatorName;
        prep.targetEntityId = slot.queuedTitle;
        sendBuf.clear();
        NetProtocol.encodeShadowCmd(sendBuf, NetProtocol.PKT_C2S_SHADOW_CMD, prep);
        sendBuf.flip();
        slot.outbound.add(sendBuf.duplicate());

        List<byte[]> chunks = CampaignBattleBundle.splitChunks(
                slot.queuedCompressedBundle, CampaignBattleBundle.DEFAULT_CHUNK_BYTES);
        short total = (short) chunks.size();
        int bundleId = slot.assignedEncounterId * 100;
        for (short i = 0; i < chunks.size(); i++) {
            sendBuf.clear();
            NetProtocol.encodeCampaignChunk(
                    sendBuf, NetProtocol.PKT_C2S_CAMPAIGN_CHUNK,
                    slot.workerBattleEpoch, bundleId, i, total, chunks.get(i));
            sendBuf.flip();
            slot.outbound.add(sendBuf.duplicate());
        }
        slot.encounterDispatched = true;
        System.out.println("[ss-server] Dispatched encounter #" + slot.assignedEncounterId
                + " (" + slot.queuedInitiatorName + ") to battle worker #" + slot.workerId + " on 127.0.0.1:" + slot.port);
    }

    private void tryOpenControlChannel(WorkerSlot slot, long now) {
        try {
            SocketChannel ch = SocketChannel.open();
            ch.configureBlocking(false);
            try {
                ch.setOption(StandardSocketOptions.TCP_NODELAY, Boolean.TRUE);
                ch.setOption(StandardSocketOptions.SO_KEEPALIVE, Boolean.TRUE);
            } catch (Throwable ignored) {}
            ch.connect(new InetSocketAddress("127.0.0.1", slot.port));
            slot.ctrlCh = ch;
            slot.ctrlConnecting = true;
            slot.ctrlJoined = false;
            slot.ctrlRegistered = false;
            slot.workerBattleEpoch = 0;
            slot.workerRoomPhase = -1;
            slot.lastPingSentMs = now;
            slot.lastPongMs = now;
            slot.readBuf.clear();
            slot.outbound.clear();
        } catch (IOException e) {
            closeControlChannel(slot);
            slot.ctrlConnectFailures++;
            slot.nextCtrlConnectMs = now + CTRL_RECONNECT_BACKOFF_MS;
            if (slot.ctrlConnectFailures >= CTRL_MAX_FAILURES) {
                System.err.println("[ss-server] Worker #" + slot.workerId + " repeated control connect failures, restarting worker.");
                restartWorker(slot);
            }
        }
    }

    private void closeControlChannel(WorkerSlot slot) {
        if (slot.ctrlCh != null) {
            try { slot.ctrlCh.close(); } catch (IOException ignored) {}
            slot.ctrlCh = null;
        }
        slot.ctrlConnecting = false;
        slot.ctrlJoined = false;
        slot.ctrlRegistered = false;
        slot.workerBattleEpoch = 0;
        slot.workerRoomPhase = -1;
        slot.readBuf.clear();
        slot.outbound.clear();
    }

    private void clearSlotEncounter(WorkerSlot slot) {
        slot.assignedEncounterId = 0;
        slot.queuedInitiatorPlayerId = 0;
        slot.queuedInitiatorName = "";
        slot.queuedTitle = "";
        slot.queuedCompressedBundle = null;
        slot.encounterDispatched = false;
        slot.encounterReadySent = false;
        slot.dispatchDeadlineMs = 0L;
        slot.participantNames.clear();
    }

    private void restartWorker(WorkerSlot slot) {
        closeControlChannel(slot);
        slot.ctrlConnectFailures = 0;
        slot.nextCtrlConnectMs = 0L;
        if (slot.process != null) {
            try { slot.process.destroyForcibly(); } catch (Throwable ignored) {}
            slot.process = null;
        }
        slot.processReady = false;
        spawnWorker(slot);
    }

    private boolean spawnWorker(WorkerSlot slot) {
        ensureShutdownHook();
        int port;
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = ss.getLocalPort();
        } catch (IOException e) {
            System.err.println("[ss-server] Failed to allocate loopback port for worker #" + slot.workerId + ": " + e.getMessage());
            return false;
        }

        try {
            Path logsBase = Paths.get(System.getProperty("com.fs.starfarer.settings.paths.logs", ".")).toAbsolutePath();
            Path workerDir = logsBase.resolve("workers").resolve("worker-" + slot.workerId);
            Files.createDirectories(workerDir);
            Path cfgFile = workerDir.resolve("worker.properties");
            Path logFile = workerDir.resolve("worker.log");

            float workerReset = Math.max(1.0f, Math.min(config.autoResetSeconds, 2.0f));
            String props = "server-ip=127.0.0.1\n"
                    + "server-port=" + port + "\n"
                    + "max-players=" + config.maxPlayers + "\n"
                    + "tick-rate=" + config.tickRate + "\n"
                    + "snapshot-rate=" + config.snapshotRate + "\n"
                    + "auto-reset-seconds=" + workerReset + "\n"
                    + "allow-ai-control-unpiloted=" + config.allowAiControlUnpiloted + "\n"
                    + "access-token=\n"
                    + "campaign-save=\n"
                    + "campaign-max-battle-workers=0\n";
            Files.writeString(cfgFile, props, StandardCharsets.UTF_8);

            boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
            Path javaExe = Paths.get(System.getProperty("java.home"), "bin", isWindows ? "java.exe" : "java");
            String defaultNative = isWindows ? "native\\windows" : "native/linux";
            String javaLibPath = System.getProperty("java.library.path", defaultNative);
            String savesPath = System.getProperty("com.fs.starfarer.settings.paths.saves", "../saves");
            String screenshotsPath = System.getProperty("com.fs.starfarer.settings.paths.screenshots", "../screenshots");
            String modsPath = System.getProperty("com.fs.starfarer.settings.paths.mods", "../mods");
            String classpath = System.getProperty("java.class.path");

            List<String> cmd = new ArrayList<>();
            cmd.add(javaExe.toString());
            cmd.add("-noverify");
            cmd.add("-XX:+UnlockDiagnosticVMOptions");
            cmd.add("-XX:-BytecodeVerificationLocal");
            cmd.add("-XX:-BytecodeVerificationRemote");
            cmd.add("-Xmx" + config.campaignWorkerMemoryMb + "m");
            cmd.add("-Xms256m");
            cmd.add("-Djava.library.path=" + javaLibPath);
            cmd.add("-Djava.util.Arrays.useLegacyMergeSort=true");
            cmd.add("--enable-preview");
            cmd.add("--add-opens=java.base/sun.nio.ch=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.nio=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.util=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.util.concurrent=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.lang.reflect=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.lang.ref=ALL-UNNAMED");
            cmd.add("--add-opens=java.base/java.text=ALL-UNNAMED");
            cmd.add("--add-opens=java.desktop/java.awt.font=ALL-UNNAMED");
            cmd.add("--add-opens=java.desktop/java.awt=ALL-UNNAMED");
            cmd.add("--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED");
            cmd.add("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED");
            cmd.add("--add-exports=java.base/sun.nio.ch=ALL-UNNAMED");
            cmd.add("-Dss.server.config=" + cfgFile.toString());
            cmd.add("-Dcom.fs.starfarer.settings.paths.logs=" + workerDir.toString());
            cmd.add("-Dcom.fs.starfarer.settings.paths.saves=" + savesPath);
            cmd.add("-Dcom.fs.starfarer.settings.paths.screenshots=" + screenshotsPath);
            cmd.add("-Dcom.fs.starfarer.settings.paths.mods=" + modsPath);
            cmd.add("-cp");
            cmd.add(classpath);
            cmd.add("ssmp.server.SsServerMain");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(new File(System.getProperty("user.dir", ".")));
            pb.redirectErrorStream(true);
            slot.port = port;
            slot.processReady = false;
            slot.startedAtMs = System.currentTimeMillis();
            slot.ctrlConnectFailures = 0;
            slot.nextCtrlConnectMs = 0L;
            slot.process = pb.start();
            final Process proc = slot.process;
            Thread pump = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                     BufferedWriter bw = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8,
                             StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        bw.write(line);
                        bw.newLine();
                        bw.flush();
                        if (line.contains("Starsector Authoritative Server (ss-server) READY!")) {
                            slot.processReady = true;
                        }
                    }
                } catch (Exception ignored) {}
            }, "ss-worker-" + slot.workerId + "-log");
            pump.setDaemon(true);
            pump.start();
            slot.logThread = pump;
            System.out.println("[ss-server] Spawned battle worker #" + slot.workerId + " on 127.0.0.1:" + port);
            return true;
        } catch (IOException e) {
            System.err.println("[ss-server] Failed to spawn battle worker #" + slot.workerId + ": " + e.getMessage());
            return false;
        }
    }

    private void ensureShutdownHook() {
        if (shutdownHookAdded) return;
        shutdownHookAdded = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (WorkerSlot slot : workers) {
                Process p = slot.process;
                if (p != null && p.isAlive()) {
                    try { p.destroyForcibly(); } catch (Throwable ignored) {}
                }
            }
        }, "ss-workers-cleanup"));
    }

    private static ShadowCampaignState.BattleResultData makeAbortedResult(int encounterId) {
        ShadowCampaignState.BattleResultData r = new ShadowCampaignState.BattleResultData();
        r.encounterId = encounterId;
        r.winnerSide = ShadowCampaignState.WINNER_ABORTED;
        r.combatTime = 0f;
        return r;
    }
}

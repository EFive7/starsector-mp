package ssmp.server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import ssmp.combat.MemberCodec;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.EconSyncState;
import ssmp.protocol.FactionRelState;
import ssmp.protocol.FleetRoster;
import ssmp.protocol.RoomState;
import ssmp.protocol.SameSaveState;
import ssmp.protocol.SaveTransferState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;
import ssmp.protocol.VanillaShips;
import ssmp.protocol.MirrorMath;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.TcpFrameQueue;
import ssmp.protocol.TacticalState;
import ssmp.protocol.WorldSnapshot;

public final class ServerNetworkManager {
    private static final long CLIENT_TIMEOUT_MS = 5_000L;


    public static final class ClientSession {
        public final SocketAddress address;
        public final String playerName;
        public final int playerId;
        public byte teamId;
        public long resumeToken;
        boolean secureSeat;
        long priorToken, priorUntil;
        public String[] fleet;
        public volatile int controlledShipId;
        public volatile int lastInputSeq;
        public volatile int appliedInputSeq;
        public volatile PlayerInputFrame latestInput;
        public final java.util.ArrayDeque<NetProtocol.FirePress> firePresses = new java.util.ArrayDeque<>();
        public final java.util.ArrayDeque<PlayerInputFrame.ActionPress> actions = new java.util.ArrayDeque<>();
        public int lastMotionTick;
        int appliedTacticalCount;
        public volatile byte pendingRequestedShipSlot = -1;
        public volatile int pendingCampaignShipId = -1;
        final CampaignBattleBundle.ChunkAssembler campaignAssembler = new CampaignBattleBundle.ChunkAssembler();
        boolean initialState;
        final java.util.ArrayDeque<WorldSnapshot.ArmorDelta> baselineArmor = new java.util.ArrayDeque<>();
        final java.util.ArrayDeque<com.fs.starfarer.api.combat.DamagingProjectileAPI> baselineShots = new java.util.ArrayDeque<>();
        public boolean positionResetPending;
        private int publishedShipId = Integer.MIN_VALUE;
        public volatile int setbackCooldownTicks = 0;
        public volatile boolean autopilotEnabled = false;
        public volatile long lastSeenMs;
        private long onlineOrder;
        public long lastControlNs;
        public boolean shadowOnly = false;
        public boolean utilityOnly = false;
        public long lastChatWindowMs = 0L;
        public int chatCountInWindow = 0;
        public volatile SocketChannel tcpChannel;

        public ClientSession(SocketAddress address, String playerName, int playerId, byte teamId, int controlledShipId, SocketChannel tcpChannel) {
            this.address = address;
            this.playerName = playerName;
            this.playerId = playerId;
            this.teamId = teamId;
            this.controlledShipId = controlledShipId;
            this.lastSeenMs = System.currentTimeMillis();
            this.tcpChannel = tcpChannel;
        }
    }

    private static final class TcpConn {
        final long acceptedMs = System.currentTimeMillis();
        final TcpFrameQueue outbound = new TcpFrameQueue();
        final SocketChannel ch;
        ssmp.protocol.TlsChannel tls;
        java.nio.channels.ByteChannel transport;
        final SocketAddress remoteAddr;
        final ByteBuffer readBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE + 2);
        SocketChannel workerChannel;
        final TcpFrameQueue workerOutbound = new TcpFrameQueue();
        final ByteBuffer workerReadBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE + 2);
        long workerConnectDeadlineMs = 0L;
        long lastProxyActivityMs = 0L;

        TcpConn(SocketChannel ch, SocketAddress remoteAddr, javax.net.ssl.SSLContext identity) throws IOException {
            this.ch = ch;
            this.remoteAddr = remoteAddr;
            if (!((InetSocketAddress) remoteAddr).getAddress().isLoopbackAddress()) startTls(identity);
        }

        private void startTls(javax.net.ssl.SSLContext identity) throws IOException {
            javax.net.ssl.SSLEngine engine = identity.createSSLEngine();
            engine.setUseClientMode(false);
            engine.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls = new ssmp.protocol.TlsChannel(ch, engine);
            transport = tls;
        }

        boolean selectTransport(javax.net.ssl.SSLContext identity) throws IOException {
            if (transport != null) return true;
            int bytes = ch.read(readBuf);
            if (bytes < 0) throw new IOException("Closed before join");
            if (bytes == 0) return false;
            if (readBuf.get(0) == 22) {
                startTls(identity);
                tls.acceptPrefix(readBuf.flip());
                readBuf.clear();
            } else transport = ch;
            return true;
        }
    }

    private byte roomPhase = RoomState.WAITING;
    private int hostId;
    private int campaignHostId;
    private int campaignBundleId;
    private CampaignBattleBundle activeCampaignBundle;
    private byte[] activeCampaignCompressed;
    private final Map<Integer, Integer> claimedShipByPlayer = new HashMap<>();
    private int shadowHostPlayerId = 0;
    private final Set<Integer> shadowSubscribers = new LinkedHashSet<>();
    private boolean detachedEncounterMode = false;
    private int detachedEncounterId = 0;
    private int detachedInitiatorShadowId = 0;
    private String detachedInitiatorName = "";
    private String detachedTitle = "";
    private long detachedWaitingSinceMs = 0L;
    private boolean detachedResultDispatched = false;
    private int pendingDetachedEncounterId = 0;
    private int pendingDetachedInitiatorId = 0;
    private String pendingDetachedInitiatorName = "";
    private String pendingDetachedTitle = "";
    private ShadowCampaignState.BattleResultData pendingBattleResultForHost = null;
    private int storedSaveId = 0;
    private byte[] storedSaveBytes = null;
    private String storedSaveFingerprint = "";
    private String storedSaveSeed = "";
    private String storedSaveHostName = "";
    private long nextOnlineOrder;
    private long nextReservationCleanup;
    private final java.security.SecureRandom random = new java.security.SecureRandom();
    private final Map<Long, ClientSession> reserved = new java.util.HashMap<>();
    private final ServerConfig config;
    private final AuthoritativeBattle battle;
    private LocalCampaignHost localCampaignHost;
    private javax.net.ssl.SSLContext tlsIdentity;
    private ServerSocketChannel tcpServer;
    private final List<TcpConn> tcpConns = new ArrayList<>();
    private final ByteBuffer sendBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);
    private final Map<SocketChannel, TcpConn> byChannel = new java.util.HashMap<>();
    private final Map<SocketAddress, ClientSession> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger nextPlayerId = new AtomicInteger(1);

    public ServerNetworkManager(ServerConfig config, AuthoritativeBattle battle) {
        this.config = config;
        this.battle = battle;
    }

    public void setLocalCampaignHost(LocalCampaignHost host) {
        this.localCampaignHost = host;
    }

    public boolean isLocalCampaignHostActive() {
        return localCampaignHost != null && localCampaignHost.isActive();
    }

    public byte getRoomPhase() {
        return roomPhase;
    }

    public void refreshAllSessionHeartbeats(long nowMs) {
        for (ClientSession s : sessions.values()) {
            s.lastSeenMs = nowMs;
        }
        for (TcpConn tc : tcpConns) {
            if (tc.workerChannel != null) {
                tc.lastProxyActivityMs = nowMs;
            }
        }
    }

    public void start() throws IOException {
        InetSocketAddress bindAddr = new InetSocketAddress(config.bindHost, config.port);
        tlsIdentity = ServerIdentity.load();
        tcpServer = ServerSocketChannel.open();
        tcpServer.configureBlocking(false);
        try {
            tcpServer.setOption(StandardSocketOptions.SO_REUSEADDR, Boolean.TRUE);
        } catch (Throwable ignored) {}
        tcpServer.bind(bindAddr);
        System.out.println("[ss-server] TCP server listening on " + config.bindHost + ":" + config.port + " (TCP_NODELAY=true)");
    }

    public void stop() {
        if (tcpServer != null) {
            try { tcpServer.close(); } catch (IOException ignored) {}
        }
        for (int i = 0; i < tcpConns.size(); i++) {
            closeWorkerChannel(tcpConns.get(i));
            try { tcpConns.get(i).ch.close(); } catch (IOException ignored) {}
        }
        tcpConns.clear();
        byChannel.clear();
    }

    public void pollIncoming() {
        if (tcpServer == null || !tcpServer.isOpen()) return;
        long now = System.currentTimeMillis();
        if (now >= nextReservationCleanup && !reserved.isEmpty()) {
            reserved.values().removeIf(seat -> now - seat.lastSeenMs > (roomPhase == RoomState.IN_BATTLE && seat.teamId >= 0 ? 600_000L : 60_000L));
            nextReservationCleanup = now + 1000L;
        }

        try {
            for (int accepted = 0; accepted < 16; accepted++) {
                SocketChannel sc = tcpServer.accept();
                if (sc == null) break;
                sc.configureBlocking(false);
                try {
                    sc.setOption(StandardSocketOptions.TCP_NODELAY, Boolean.TRUE);
                    sc.setOption(StandardSocketOptions.SO_KEEPALIVE, Boolean.TRUE);
                } catch (Throwable ignored) {}
                SocketAddress rem = sc.getRemoteAddress();
                if (rem != null && tcpConns.size() < config.maxPlayers * 3 + 16) {
                    TcpConn conn = new TcpConn(sc, rem, tlsIdentity);
                    tcpConns.add(conn);
                    byChannel.put(sc, conn);
                } else {
                    sc.close();
                }
            }
        } catch (IOException e) {
            System.err.println("[ss-server] TCP accept error: " + e.getMessage());
        }

        Iterator<TcpConn> tcpIt = tcpConns.iterator();
        while (tcpIt.hasNext()) {
            TcpConn tc = tcpIt.next();
            if (!tc.ch.isOpen()) {
                closeWorkerChannel(tc);
                byChannel.remove(tc.ch);
                tcpIt.remove();
                ClientSession removed = sessions.remove(tc.remoteAddr);
                if (removed != null) {
                    handleClientRemoval(removed, "disconnected");
                }
                continue;
            }
            boolean closed = false;
            try {
                if (tc.workerChannel != null) {
                    if (!pumpWorkerProxy(tc, now)) {
                        closed = true;
                    }
                } else {
                    if (!sessions.containsKey(tc.remoteAddr) && now - tc.acceptedMs > CLIENT_TIMEOUT_MS) throw new IOException("Join timeout");
                    boolean selected = tc.transport != null;
                    if (!tc.selectTransport(tlsIdentity)) continue;
                    int readLoops = 0;
                    boolean needInitial = (!selected && tc.tls == null);
                    while (!closed && tc.ch.isOpen() && tc.workerChannel == null && readLoops < 16) {
                        if (tc.tls != null) tc.tls.pump();
                        tc.outbound.flush(tc.transport);
                        int r;
                        if (needInitial) {
                            needInitial = false;
                            r = tc.readBuf.position();
                        } else {
                            r = tc.transport.read(tc.readBuf);
                        }
                        if (r < 0) {
                            closed = true;
                            break;
                        }
                        if (tc.readBuf.position() > 0) {
                            tc.readBuf.flip();
                            while (tc.readBuf.remaining() >= 2) {
                                tc.readBuf.mark();
                                int pktLen = tc.readBuf.getShort() & 0xFFFF;
                                if (pktLen <= 0 || pktLen > NetProtocol.MAX_PACKET_SIZE) {
                                    closed = true;
                                    break;
                                }
                                if (tc.readBuf.remaining() < pktLen) {
                                    tc.readBuf.reset();
                                    break;
                                }
                                int oldLimit = tc.readBuf.limit();
                                tc.readBuf.limit(tc.readBuf.position() + pktLen);
                                ByteBuffer slice = tc.readBuf.slice();
                                tc.readBuf.position(tc.readBuf.limit());
                                tc.readBuf.limit(oldLimit);
                                handlePacket(tc.remoteAddr, slice, now, tc.ch);
                                if (!tc.ch.isOpen()) { closed = true; break; }
                                if (tc.workerChannel != null) break;
                            }
                            tc.readBuf.compact();
                        }
                        if (closed || !tc.ch.isOpen() || tc.workerChannel != null) break;
                        if (tc.tls == null || !tc.tls.bufferedInput()) break;
                        readLoops++;
                    }
                    if (!closed && tc.ch.isOpen() && tc.workerChannel == null) {
                        if (tc.tls != null) tc.tls.pump();
                        tc.outbound.flush(tc.transport);
                    }
                }
            } catch (IOException | RuntimeException e) {
                closed = true;
            }
            if (closed) {
                closeWorkerChannel(tc);
                try { tc.ch.close(); } catch (IOException ignored) {}
                byChannel.remove(tc.ch);
                tcpIt.remove();
                ClientSession removed = sessions.remove(tc.remoteAddr);
                if (removed != null) {
                    handleClientRemoval(removed, "disconnected");
                }
            }
        }

        Iterator<Map.Entry<SocketAddress, ClientSession>> it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            ClientSession s = it.next().getValue();
            if (now - s.lastSeenMs > CLIENT_TIMEOUT_MS) {
                if (s.tcpChannel != null) {
                    try { s.tcpChannel.close(); } catch (IOException ignored) {}
                }
                it.remove();
                handleClientRemoval(s, "timed out");
            }
        }

        if (detachedEncounterMode && roomPhase == RoomState.CAMPAIGN_CLAIM
                && countNonShadowSessions() == 0
                && now - detachedWaitingSinceMs > 45_000L) {
            if (!detachedResultDispatched && detachedEncounterId > 0) {
                detachedResultDispatched = true;
                dispatchBattleResultToHost(makeAbortedResult(detachedEncounterId));
            }
            resetBattle();
        }
    }

    private void handleClientRemoval(ClientSession removed, String reason) {
        removed.campaignAssembler.reset();
        removed.baselineArmor.clear();
        removed.baselineShots.clear();
        if (removed.utilityOnly) {
            return;
        }
        System.out.println("[ss-server] Player " + reason + ": " + removed.playerName
                + " (" + removed.address + ", Team " + (removed.teamId < 0 ? "none" : removed.teamId == 0 ? "A" : "B")
                + ", ShipId=" + removed.controlledShipId + ")");
        removed.lastSeenMs = System.currentTimeMillis();
        if (roomPhase == RoomState.IN_BATTLE && !removed.shadowOnly && removed.teamId >= 0
                && reserved.size() < Math.max(8, config.maxPlayers * 2)) {
            reserved.put(removed.resumeToken, removed);
        }
        if (roomPhase == RoomState.IN_BATTLE && removed.teamId >= 0) {
            battle.onPlayerDisconnected(removed.controlledShipId, removed.teamId, removed.playerName, reason, sessions.size());
        }
        if (hostId == removed.playerId) {
            hostId = sessions.values().stream()
                    .filter(c -> !c.utilityOnly && !c.shadowOnly)
                    .min(java.util.Comparator.comparingLong(c -> c.onlineOrder))
                    .map(c -> c.playerId)
                    .orElseGet(() -> sessions.values().stream()
                            .filter(c -> !c.utilityOnly)
                            .min(java.util.Comparator.comparingLong(c -> c.onlineOrder))
                            .map(c -> c.playerId)
                            .orElse(0));
        }
        if (roomPhase == RoomState.CAMPAIGN_CLAIM && removed.playerId == campaignHostId) {
            if (detachedEncounterMode) {
                ClientSession fallbackHost = null;
                for (ClientSession s : sessions.values()) {
                    if (!s.shadowOnly) {
                        fallbackHost = s;
                        break;
                    }
                }
                if (fallbackHost != null) {
                    campaignHostId = fallbackHost.playerId;
                    hostId = fallbackHost.playerId;
                    broadcastRoom("");
                } else {
                    if (!detachedResultDispatched && detachedEncounterId > 0) {
                        detachedResultDispatched = true;
                        dispatchBattleResultToHost(makeAbortedResult(detachedEncounterId));
                    }
                    resetBattle();
                    broadcastRoom("特遣队独立战局已取消。");
                    return;
                }
            } else {
                resetBattle();
                broadcastRoom("房主已断开，战役合战已取消。");
                return;
            }
        }
        claimedShipByPlayer.remove(removed.playerId);
        if (removed.playerId == shadowHostPlayerId) {
            shadowHostPlayerId = 0;
            pendingDetachedEncounterId = 0;
        }
        if (shadowSubscribers.remove(removed.playerId) && isLocalCampaignHostActive()) {
            localCampaignHost.onSubscriberLeave(removed.playerId);
        }
        boolean waitingDetachedEntry = detachedEncounterMode && roomPhase == RoomState.CAMPAIGN_CLAIM;
        boolean noBattlePlayersLeft = countNonShadowSessions() == 0
                && (roomPhase == RoomState.IN_BATTLE
                || (roomPhase == RoomState.CAMPAIGN_CLAIM && !detachedEncounterMode));
        if ((sessions.isEmpty() && !waitingDetachedEntry)
                || noBattlePlayersLeft
                || (roomPhase == RoomState.SELECTING && !roomState("").bothTeamsPresent())) {
            resetBattle();
        } else {
            if (roomPhase == RoomState.SELECTING && deployIfReady()) return;
            broadcastRoom("");
        }
    }

    private void sendTcpPacket(SocketChannel tcpCh, ByteBuffer payload) throws IOException {
        TcpConn conn = byChannel.get(tcpCh);
        if (conn != null && tcpCh.isOpen()) conn.outbound.add(payload);
    }

    private static void closeWorkerChannel(TcpConn tc) {
        if (tc != null && tc.workerChannel != null) {
            try { tc.workerChannel.close(); } catch (IOException ignored) {}
            tc.workerChannel = null;
        }
    }

    private void attachWorkerProxy(
            TcpConn tc, int targetPort, int requestedEncounterId, String cleanName, long resumeToken) throws IOException {
        try {
            SocketChannel wch = SocketChannel.open();
            wch.configureBlocking(false);
            try {
                wch.setOption(StandardSocketOptions.TCP_NODELAY, Boolean.TRUE);
                wch.setOption(StandardSocketOptions.SO_KEEPALIVE, Boolean.TRUE);
            } catch (Throwable ignored) {}
            wch.connect(new InetSocketAddress("127.0.0.1", targetPort));
            sendBuf.clear();
            NetProtocol.encodeJoinReq(sendBuf, cleanName, resumeToken, "");
            sendBuf.flip();
            tc.workerOutbound.add(sendBuf.duplicate());
            tc.workerChannel = wch;
            long now = System.currentTimeMillis();
            tc.workerConnectDeadlineMs = now + 5_000L;
            tc.lastProxyActivityMs = now;
            if (isLocalCampaignHostActive() && requestedEncounterId > 0) {
                localCampaignHost.onBattleParticipantProxy(requestedEncounterId, cleanName);
            }
            System.out.println("[ss-server] Proxying battle client " + cleanName + " (" + tc.remoteAddr + ") -> 127.0.0.1:" + targetPort);
        } catch (IOException e) {
            sendJoinRejectAndFlush(tc, "独立战斗分服连接失败");
            throw e;
        }
    }

    private boolean pumpWorkerProxy(TcpConn tc, long now) throws IOException {
        if (tc.tls != null) tc.tls.pump();
        tc.outbound.flush(tc.transport);
        SocketChannel wch = tc.workerChannel;
        if (wch == null || !wch.isOpen()) return false;
        if (wch.isConnectionPending()) {
            if (now > tc.workerConnectDeadlineMs) return false;
            if (!wch.finishConnect()) return true;
            tc.lastProxyActivityMs = now;
        }
        int clientLoops = 0;
        while (tc.workerOutbound.pendingFrames() < 256
                && tc.workerOutbound.pendingBytes() < 2 * 1024 * 1024
                && clientLoops < 16) {
            if (tc.tls != null) tc.tls.pump();
            int cr = tc.transport.read(tc.readBuf);
            if (cr < 0) return false;
            if (cr > 0) tc.lastProxyActivityMs = now;
            if (tc.readBuf.position() > 0) {
                tc.readBuf.flip();
                while (tc.readBuf.remaining() >= 2) {
                    tc.readBuf.mark();
                    int pktLen = tc.readBuf.getShort() & 0xFFFF;
                    if (pktLen <= 0 || pktLen > NetProtocol.MAX_PACKET_SIZE) {
                        return false;
                    }
                    if (tc.readBuf.remaining() < pktLen) {
                        tc.readBuf.reset();
                        break;
                    }
                    int oldLimit = tc.readBuf.limit();
                    tc.readBuf.limit(tc.readBuf.position() + pktLen);
                    ByteBuffer slice = tc.readBuf.slice();
                    tc.readBuf.position(tc.readBuf.limit());
                    tc.readBuf.limit(oldLimit);
                    tc.workerOutbound.add(slice);
                }
                tc.readBuf.compact();
            }
            if (tc.tls == null || !tc.tls.bufferedInput()) break;
            clientLoops++;
        }
        tc.workerOutbound.flush(wch);
        if (tc.outbound.pendingFrames() < 256 && tc.outbound.pendingBytes() < 2 * 1024 * 1024) {
            int wr = wch.read(tc.workerReadBuf);
            if (wr < 0) return false;
            if (wr > 0) tc.lastProxyActivityMs = now;
            if (tc.workerReadBuf.position() > 0) {
                tc.workerReadBuf.flip();
                while (tc.workerReadBuf.remaining() >= 2) {
                    tc.workerReadBuf.mark();
                    int pktLen = tc.workerReadBuf.getShort() & 0xFFFF;
                    if (pktLen <= 0 || pktLen > NetProtocol.MAX_PACKET_SIZE) {
                        return false;
                    }
                    if (tc.workerReadBuf.remaining() < pktLen) {
                        tc.workerReadBuf.reset();
                        break;
                    }
                    int oldLimit = tc.workerReadBuf.limit();
                    tc.workerReadBuf.limit(tc.workerReadBuf.position() + pktLen);
                    ByteBuffer slice = tc.workerReadBuf.slice();
                    tc.workerReadBuf.position(tc.workerReadBuf.limit());
                    tc.workerReadBuf.limit(oldLimit);
                    tc.outbound.add(slice);
                }
                tc.workerReadBuf.compact();
                tc.outbound.flush(tc.transport);
                if (tc.tls != null) tc.tls.pump();
            }
        }
        return now - tc.lastProxyActivityMs <= 60_000L;
    }

    private void handlePacket(SocketAddress from, ByteBuffer buf, long now, SocketChannel tcpCh) throws IOException {
        byte pktType = NetProtocol.readHeader(buf);
        if (pktType < 0) throw new IOException("Invalid protocol header");

        switch (pktType) {
            case NetProtocol.PKT_C2S_JOIN_REQ: {
                NetProtocol.JoinReq req = NetProtocol.decodeJoinReq(buf);
                ClientSession session = sessions.get(from);
                if (session == null) {
                    TcpConn tc = byChannel.get(tcpCh);
                    if (config.accessToken != null && !config.accessToken.isEmpty()) {
                        String expected = config.accessToken.trim();
                        String actual = req.accessToken != null ? req.accessToken.trim() : "";
                        boolean tokenOk = MessageDigest.isEqual(
                                expected.getBytes(StandardCharsets.UTF_8),
                                actual.getBytes(StandardCharsets.UTF_8));
                        if (!tokenOk) {
                            System.out.println("[ss-server] Rejected join from " + from + ": invalid access-token");
                            sendJoinRejectAndFlush(tc, "房间口令错误，连接被拒绝");
                            throw new IOException("Invalid access token");
                        }
                    }
                    String joinName = req.playerName != null ? req.playerName.trim() : "";
                    boolean hasEncPrefix = joinName.startsWith("__ssmp_enc__:");
                    int requestedEncounterId = 0;
                    if (hasEncPrefix) {
                        String rest = joinName.substring("__ssmp_enc__:".length());
                        int colon = rest.indexOf(':');
                        if (colon > 0) {
                            try {
                                requestedEncounterId = Integer.parseInt(rest.substring(0, colon).trim());
                            } catch (NumberFormatException ignored) {}
                            joinName = rest.substring(colon + 1).trim();
                        } else {
                            joinName = rest.trim();
                        }
                    }
                    boolean joinUtility = "__ssmp_sync__".equals(joinName);
                    boolean joinShadow = joinName.startsWith("__ssmp_camp__:");
                    if (tc != null && !joinUtility && !joinShadow && isLocalCampaignHostActive()) {
                        int workerPort = localCampaignHost.resolveBattleWorkerPort(requestedEncounterId, joinName);
                        if (workerPort > 0) {
                            attachWorkerProxy(tc, workerPort, requestedEncounterId, joinName, req.resumeToken);
                            break;
                        }
                        if (hasEncPrefix && requestedEncounterId > 0
                                && (!detachedEncounterMode || detachedEncounterId != requestedEncounterId)) {
                            sendJoinRejectAndFlush(tc, "目标战局已结束或不可用");
                            throw new IOException("Target encounter unavailable");
                        }
                    }
                    boolean secure = tc != null && tc.tls != null;
                    ClientSession returning = reserved.get(req.resumeToken);
                    if (returning != null && returning.secureSeat && !secure) throw new IOException("TLS required for this seat");
                    if (returning != null) reserved.remove(req.resumeToken);
                    if (returning == null && req.resumeToken != 0L) {
                        var reservations = reserved.values().iterator();
                        while (reservations.hasNext()) {
                            ClientSession seat = reservations.next();
                            if (seat.priorToken == req.resumeToken && now < seat.priorUntil) {
                                if (seat.secureSeat && !secure) throw new IOException("TLS required for this seat");
                                returning = seat;
                                reservations.remove();
                                break;
                            }
                        }
                    }
                    long onlineOrder = ++nextOnlineOrder;
                    if (req.resumeToken != 0L && returning == null) {
                        for (ClientSession online : sessions.values()) {
                            if (online.resumeToken == req.resumeToken || (online.priorToken == req.resumeToken && now < online.priorUntil)) {
                                if (online.secureSeat && !secure) throw new IOException("TLS required for this seat");
                                returning = online;
                                onlineOrder = online.onlineOrder;
                                sessions.remove(online.address);
                                online.tcpChannel.close();
                                break;
                            }
                        }
                    }
                    String rawName = joinName;
                    boolean isUtility = joinUtility;
                    boolean isCampaignShadow = joinShadow;
                    if (isCampaignShadow) {
                        rawName = rawName.substring("__ssmp_camp__:".length()).trim();
                    }
                    if (returning == null && isCampaignShadow && !rawName.isEmpty() && !"__worker_ctrl__".equals(rawName)) {
                        for (ClientSession online : sessions.values()) {
                            if (online.shadowOnly && !online.utilityOnly && online.playerName.equalsIgnoreCase(rawName)) {
                                sendJoinRejectAndFlush(tc, "同名玩家已在线，请勿重复登录");
                                throw new IOException("Duplicate campaign player login");
                            }
                        }
                    }
                    int occupiedShadow = 0;
                    int occupiedCombat = 0;
                    int utilityCount = 0;
                    for (ClientSession online : sessions.values()) {
                        if (online.utilityOnly) utilityCount++;
                        else if (online.shadowOnly) occupiedShadow++;
                        else occupiedCombat++;
                    }
                    if (isUtility && utilityCount >= 4) {
                        sendJoinRejectAndFlush(tc, "同步连接数已达上限，请稍后再试");
                        throw new IOException("Too many sync connections");
                    }
                    if (roomPhase == RoomState.IN_BATTLE) {
                        for (ClientSession seat : reserved.values()) {
                            if (!seat.utilityOnly && !seat.shadowOnly && seat.teamId >= 0 && now - seat.lastSeenMs <= 600_000L) {
                                occupiedCombat++;
                            }
                        }
                    }
                    if (!isUtility && ((isCampaignShadow && !"__worker_ctrl__".equals(rawName) && occupiedShadow >= config.maxPlayers)
                            || (!isCampaignShadow && occupiedCombat >= config.maxPlayers))) {
                        if (returning != null) reserved.put(returning.resumeToken, returning);
                        sendJoinRejectAndFlush(tc, "服务器人数已满");
                        throw new IOException("Server full");
                    }
                    int id = returning == null ? nextPlayerId.getAndIncrement() : returning.playerId;
                    String name = returning == null ? rawName : returning.playerName;
                    session = new ClientSession(from, name.isEmpty() ? "Pilot " + id : name, id,
                            returning == null ? (byte) -1 : returning.teamId, -1, tcpCh);
                    if (isUtility) {
                        session.utilityOnly = true;
                        session.shadowOnly = true;
                    } else if (isCampaignShadow) {
                        session.shadowOnly = true;
                        session.teamId = -1;
                        session.controlledShipId = -1;
                    }
                    do { session.resumeToken = random.nextLong(); } while (session.resumeToken == 0 || reserved.containsKey(session.resumeToken));
                    session.secureSeat = secure;
                    session.onlineOrder = onlineOrder;
                    if (returning != null && !session.shadowOnly) {
                        session.priorToken = req.resumeToken;
                        session.priorUntil = now + 10_000L;
                        session.fleet = returning.fleet;
                        Set<Integer> occupiedShips = new HashSet<>();
                        for (ClientSession online : sessions.values()) {
                            if (!online.shadowOnly && online.controlledShipId > 0) {
                                occupiedShips.add(online.controlledShipId);
                            }
                        }
                        session.controlledShipId = battle.resumeOwnedShip(id, returning.controlledShipId, occupiedShips);
                    }
                    sessions.put(from, session);
                    if (!isUtility) {
                        ClientSession curHost = findSessionByPlayerId(hostId);
                        if (hostId == 0 || curHost == null || (!session.shadowOnly && curHost.shadowOnly)) {
                            hostId = id;
                        }
                    }
                    if (!session.shadowOnly && roomPhase == RoomState.CAMPAIGN_CLAIM && activeCampaignBundle != null) {
                        session.teamId = 0;
                        boolean isDetachedLeader = detachedEncounterMode && (campaignHostId == 0
                                || (detachedInitiatorName != null && !detachedInitiatorName.isEmpty()
                                && detachedInitiatorName.equalsIgnoreCase(session.playerName)));
                        if (isDetachedLeader) {
                            campaignHostId = session.playerId;
                            hostId = session.playerId;
                            autoClaimShipFor(session.playerId, true);
                        } else {
                            autoClaimShipFor(session.playerId, false);
                        }
                        if (isLocalCampaignHostActive() && detachedEncounterMode && detachedEncounterId > 0) {
                            localCampaignHost.onBattleParticipantProxy(detachedEncounterId, session.playerName);
                        }
                    }
                    if (!session.shadowOnly && roomPhase == RoomState.IN_BATTLE && battle.getRoster().campaignMode && session.teamId < 0) {
                        session.teamId = 0;
                        Set<Integer> used = new HashSet<>();
                        for (ClientSession other : sessions.values()) {
                            if (!other.shadowOnly && other.controlledShipId > 0) {
                                used.add(other.controlledShipId);
                            }
                        }
                        int freeShipId = battle.findAvailableCampaignShip(used, session.playerName);
                        if (freeShipId > 0) {
                            session.controlledShipId = freeShipId;
                            session.positionResetPending = true;
                        }
                    }
                    if (!session.shadowOnly && roomPhase == RoomState.IN_BATTLE) {
                        battle.prepareBaseline(session);
                        battle.onPlayerJoined(session.controlledShipId, session.teamId, session.playerName);
                    }
                    if (!isUtility) {
                        System.out.println("[ss-server] Joined room: " + session.playerName + " (#" + id + ")");
                    }
                } else {
                    session.tcpChannel = tcpCh;
                }
                session.lastSeenMs = now;
                if (!session.shadowOnly && (roomPhase == RoomState.CAMPAIGN_CLAIM || (roomPhase == RoomState.IN_BATTLE && battle.getRoster().campaignMode))
                        && activeCampaignCompressed != null) {
                    sendCampaignBundleTo(session, battle.getBattleEpoch(), campaignBundleId, activeCampaignCompressed);
                }
                sendJoinAck(session);
                if (!session.utilityOnly) {
                    broadcastRoom("");
                }
                break;
            }
            case NetProtocol.PKT_C2S_ROOM: {
                ClientSession c = sessions.get(from);
                if (c == null) throw new IOException("Join required");
                c.lastSeenMs = now;
                handleRoomAction(c, buf);
                break;
            }
            case NetProtocol.PKT_C2S_INPUT: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                session.priorToken = 0L;
                PlayerInputFrame frame = NetProtocol.decodeInput(buf);
                if (roomPhase != RoomState.IN_BATTLE || session.teamId < 0 || frame.battleEpoch != battle.getBattleEpoch()) return;
                if (frame.seq - session.lastInputSeq > 0) {
                    boolean mirror = (session.teamId == 1);
                    if (mirror) {
                        frame.mouseX = MirrorMath.mapX(frame.mouseX, true);
                        frame.mouseY = MirrorMath.mapY(frame.mouseY, true);
                        if (frame.has(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS)) {
                            frame.clientX = MirrorMath.mapX(frame.clientX, true);
                            frame.clientY = MirrorMath.mapY(frame.clientY, true);
                            frame.clientVx = MirrorMath.mapX(frame.clientVx, true);
                            frame.clientVy = MirrorMath.mapY(frame.clientVy, true);
                            frame.clientFacing = MirrorMath.mapAngle(frame.clientFacing, true);
                        }
                    }
                    if (frame.clientShipId == session.controlledShipId && frame.clientShipId > 0) {
                        PlayerInputFrame previous = session.latestInput;
                        if (!frame.has(PlayerInputFrame.CMD_HAS_AIM) && previous != null
                                && previous.clientShipId == frame.clientShipId && previous.has(PlayerInputFrame.CMD_HAS_AIM)) {
                            frame.mouseX = previous.mouseX;
                            frame.mouseY = previous.mouseY;
                            frame.set(PlayerInputFrame.CMD_HAS_AIM, true);
                        }
                        if (frame.action != null) {
                            if (session.actions.size() >= 128) throw new IOException("Control backlog exceeded");
                            session.actions.addLast(frame.action.mirrored(mirror));
                        }
                        if (frame.has(PlayerInputFrame.CMD_AUTOPILOT_ON) || frame.has(PlayerInputFrame.CMD_HOLD_FIRE)) {
                            session.firePresses.clear();
                        } else {
                            if (session.firePresses.size() + frame.firePresses.size() > 128) throw new IOException("Fire input backlog exceeded");
                            for (NetProtocol.FirePress press : frame.firePresses) {
                                press.x = MirrorMath.mapX(press.x, mirror);
                                press.y = MirrorMath.mapY(press.y, mirror);
                                session.firePresses.addLast(press);
                            }
                        }
                        session.lastControlNs = System.nanoTime();
                        session.latestInput = frame;
                    }
                    if (frame.requestedShipSlot >= 0 && frame.requestedShipSlot <= 2) {
                        session.pendingRequestedShipSlot = frame.requestedShipSlot;
                    }
                    session.lastInputSeq = frame.seq;
                }
                break;
            }
            case NetProtocol.PKT_C2S_TACTICAL_SYNC: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                NetProtocol.TacticalPacket pkt = NetProtocol.decodeTacticalPacket(buf);
                if (roomPhase == RoomState.IN_BATTLE && session.teamId >= 0 && pkt.battleEpoch == battle.getBattleEpoch() && pkt.state != null) {
                    TacticalState canonical = (session.teamId == 1) ? pkt.state.copyMirrored(true) : pkt.state;
                    battle.applyTeamTacticalState(session.teamId, canonical, session.playerName);
                    session.appliedTacticalCount++;
                }
                break;
            }
            case NetProtocol.PKT_C2S_PING: {
                long clientNanos = NetProtocol.decodePingPong(buf);
                ClientSession session = sessions.get(from);
                if (session != null) { session.lastSeenMs = now; session.priorToken = 0L; }
                sendBuf.clear();
                NetProtocol.encodePingPong(sendBuf, NetProtocol.PKT_S2C_PONG, clientNanos);
                sendBuf.flip();
                sendTcpPacket(session != null ? session.tcpChannel : tcpCh, sendBuf);
                break;
            }
            case NetProtocol.PKT_C2S_DISCONNECT: {
                if (buf.hasRemaining()) throw new IOException("Invalid disconnect");
                tcpCh.close();
                ClientSession removed = sessions.remove(from);
                if (removed != null) {
                    handleClientRemoval(removed, "disconnected");
                }
                break;
            }
            case NetProtocol.PKT_C2S_RESET_REQ: {
                int epoch = buf.getInt();
                if (buf.hasRemaining()) throw new IOException("Invalid reset");
                ClientSession session = sessions.get(from);
                if (session != null && !session.shadowOnly && !session.utilityOnly
                        && (session.playerId == hostId || session.playerId == campaignHostId)
                        && roomPhase != RoomState.WAITING && epoch == battle.getBattleEpoch()) {
                    session.lastSeenMs = now;
                    System.out.println("[ss-server] Battle reset requested by " + session.playerName);
                    resetBattle();
                }
                break;
            }
            case NetProtocol.PKT_C2S_CAMPAIGN_CHUNK: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                NetProtocol.CampaignChunk chunk = NetProtocol.decodeCampaignChunk(buf);
                if (chunk.epoch != battle.getBattleEpoch() || session.utilityOnly) break;
                if (session.playerId != shadowHostPlayerId || pendingDetachedEncounterId <= 0 || detachedEncounterMode) {
                    break;
                }
                if (roomPhase != RoomState.WAITING) {
                    break;
                }
                byte[] assembled = session.campaignAssembler.offer(chunk.epoch, chunk.bundleId, chunk.partIndex, chunk.totalParts, chunk.data);
                if (assembled != null) {
                    CampaignBattleBundle bundle = CampaignBattleBundle.fromCompressedBytes(assembled);
                    MemberCodec.validateVanillaBundle(bundle);
                    activeCampaignBundle = bundle;
                    activeCampaignCompressed = assembled;
                    campaignBundleId = chunk.bundleId;

                    detachedEncounterMode = true;
                    detachedEncounterId = pendingDetachedEncounterId;
                    detachedInitiatorShadowId = pendingDetachedInitiatorId;
                    detachedInitiatorName = pendingDetachedInitiatorName;
                    detachedTitle = pendingDetachedTitle;
                    detachedWaitingSinceMs = now;
                    detachedResultDispatched = false;
                    pendingDetachedEncounterId = 0;
                    pendingDetachedInitiatorId = 0;
                    pendingDetachedInitiatorName = "";
                    pendingDetachedTitle = "";
                    campaignHostId = 0;
                    roomPhase = RoomState.CAMPAIGN_CLAIM;
                    claimedShipByPlayer.clear();
                    List<ClientSession> players = getClientsSnapshot();
                    players.sort(java.util.Comparator.comparingInt(a -> a.playerId));
                    if (detachedInitiatorName != null && !detachedInitiatorName.isEmpty()) {
                        for (ClientSession p : players) {
                            if (!p.shadowOnly && detachedInitiatorName.equalsIgnoreCase(p.playerName)) {
                                campaignHostId = p.playerId;
                                hostId = p.playerId;
                                break;
                            }
                        }
                    }
                    for (ClientSession p : players) {
                        if (p.shadowOnly) continue;
                        p.fleet = null;
                        p.teamId = 0;
                        if (campaignHostId == 0) {
                            campaignHostId = p.playerId;
                            hostId = p.playerId;
                        }
                        autoClaimShipFor(p.playerId, p.playerId == campaignHostId);
                        sendCampaignBundleTo(p, battle.getBattleEpoch(), campaignBundleId, activeCampaignCompressed);
                    }
                    for (Integer subId : shadowSubscribers) {
                        ClientSession sub = findSessionByPlayerId(subId);
                        if (sub != null) {
                            ShadowCampaignState.ShadowCmd invite = new ShadowCampaignState.ShadowCmd();
                            invite.cmdType = ShadowCampaignState.CMD_BATTLE_INVITE;
                            invite.paramByte = (byte) (subId == detachedInitiatorShadowId ? 1 : 2);
                            invite.locationSeq = detachedEncounterId;
                            invite.targetEntityId = detachedTitle;
                            sendShadowCmdTo(sub, invite);
                        }
                    }
                    broadcastRoom("特遣队独立拦截战局已就绪，请认领战舰。");
                }
                break;
            }
            case NetProtocol.PKT_C2S_CAMPAIGN_SWITCH_SHIP: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                NetProtocol.CampaignSwitchShip req = NetProtocol.decodeCampaignSwitchShip(buf);
                if (roomPhase == RoomState.IN_BATTLE && battle.getRoster().campaignMode
                        && req.epoch == battle.getBattleEpoch() && session.teamId == 0 && req.targetShipId > 0) {
                    session.pendingCampaignShipId = req.targetShipId;
                }
                break;
            }
            case NetProtocol.PKT_C2S_SHADOW_CMD: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                ShadowCampaignState.ShadowCmd cmd = NetProtocol.decodeShadowCmd(buf);
                if (!session.utilityOnly) {
                    handleShadowCmd(session, cmd);
                }
                break;
            }
            case NetProtocol.PKT_C2S_SHADOW_MARKET_TX: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                ShadowMarketState.MarketTx tx = NetProtocol.decodeShadowMarketTx(buf);
                if (session.utilityOnly || !shadowSubscribers.contains(session.playerId)) break;
                tx.fromPlayerId = session.playerId;
                tx.fromPlayerName = session.playerName;
                if (isLocalCampaignHostActive()) {
                    localCampaignHost.onMarketTx(session.playerId, session.playerName, tx);
                }
                break;
            }
            case NetProtocol.PKT_C2S_SAVE_SYNC: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                SaveTransferState.SaveSyncMsg msg = NetProtocol.decodeSaveSync(buf);
                handleSaveSync(session, msg);
                break;
            }
            case NetProtocol.PKT_C2S_COOP_POSE: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                SameSaveState.CoopPoseData pose = NetProtocol.decodeCoopPose(buf);
                if (session.utilityOnly || !shadowSubscribers.contains(session.playerId)) break;
                if (isLocalCampaignHostActive()) {
                    pose.fromPlayerId = session.playerId;
                    pose.fromPlayerName = session.playerName;
                    localCampaignHost.onCoopPose(session.playerId, session.playerName, pose);
                }
                break;
            }
            case NetProtocol.PKT_C2S_COOP_ROSTER: {
                ClientSession session = sessions.get(from);
                if (session == null) throw new IOException("Join required");
                session.lastSeenMs = now;
                SameSaveState.CoopRosterData data = NetProtocol.decodeCoopRoster(buf);
                if (isLocalCampaignHostActive()) {
                    if (session.utilityOnly || !shadowSubscribers.contains(session.playerId)) break;
                    data.targetPlayerId = session.playerId;
                    localCampaignHost.onCoopRoster(session.playerId, session.playerName, data);
                }
                break;
            }
            default:
                throw new IOException("Unknown client packet");
        }
    }

    private RoomState roomState(String message) {
        RoomState room = new RoomState();
        room.epoch = battle.getBattleEpoch();
        room.phase = roomPhase;
        room.hostId = hostId;
        room.campaignHostId = campaignHostId;
        room.campaignBundleId = campaignBundleId;
        room.message = message;
        if (roomPhase == RoomState.CAMPAIGN_CLAIM && activeCampaignBundle != null) {
            Map<Integer, Integer> playerByShip = new HashMap<>();
            for (Map.Entry<Integer, Integer> e : claimedShipByPlayer.entrySet()) {
                playerByShip.put(e.getValue(), e.getKey());
            }
            for (CampaignBattleBundle.MemberData md : activeCampaignBundle.members) {
                if (md.teamId != 0) continue;
                RoomState.ClaimableShip cs = new RoomState.ClaimableShip();
                cs.shipId = md.shipId;
                cs.shipName = md.shipName;
                cs.hullId = md.variant != null ? md.variant.hullId : "";
                Integer owner = playerByShip.get(md.shipId);
                cs.claimedByPlayerId = owner == null ? 0 : owner;
                cs.flagship = md.flagship;
                room.claimableShips.add(cs);
            }
        }
        List<ClientSession> players = getClientsSnapshot();
        players.sort(java.util.Comparator.comparingInt(c -> c.playerId));
        for (ClientSession c : players) {
            if (c.utilityOnly || c.shadowOnly) continue;
            RoomState.Member member = new RoomState.Member();
            member.id = c.playerId;
            member.name = c.playerName;
            member.team = c.teamId;
            member.ready = c.fleet != null;
            room.members.add(member);
        }
        return room;
    }

    private void broadcastRoom(String message) {
        sendBuf.clear();
        try {
            NetProtocol.encodeRoom(sendBuf, roomState(message));
        } catch (java.nio.BufferOverflowException e) {
            return;
        }
        sendBuf.flip();
        for (ClientSession c : sessions.values()) {
            try { sendTcpPacket(c.tcpChannel, sendBuf.duplicate()); }
            catch (IOException e) { closeClient(c); }
        }
    }

    private void closeClient(ClientSession c) {
        try { c.tcpChannel.close(); } catch (IOException ignored) {}
    }

    private void handleRoomAction(ClientSession c, ByteBuffer buf) throws IOException {
        int epoch = buf.getInt();
        byte action = buf.get();
        String[] fleet = null;
        int targetShipId = 0;
        if (action == RoomState.CONFIRM) {
            fleet = new String[FleetRoster.SHIPS_PER_PLAYER];
            for (int i = 0; i < fleet.length; i++) {
                fleet[i] = NetProtocol.readString(buf);
                if (!VanillaShips.contains(fleet[i])) throw new IOException("Unknown stock variant");
            }
        } else if (action == RoomState.CLAIM_SHIP) {
            targetShipId = buf.getInt();
        }
        if (buf.hasRemaining()) throw new IOException("Trailing room data");
        if (c.utilityOnly || c.shadowOnly) return;
        if (epoch != battle.getBattleEpoch()) return;
        if (roomPhase == RoomState.IN_BATTLE && action == RoomState.SURRENDER) {
            battle.surrender(c.teamId, c.playerName);
            return;
        }
        if (roomPhase == RoomState.CAMPAIGN_CLAIM) {
            if (action == RoomState.CLAIM_SHIP) {
                if (targetShipId == 0) {
                    claimedShipByPlayer.remove(c.playerId);
                    c.teamId = -1;
                } else {
                    boolean validShip = false;
                    if (activeCampaignBundle != null) {
                        for (CampaignBattleBundle.MemberData md : activeCampaignBundle.members) {
                            if (md.teamId == 0 && md.shipId == targetShipId) {
                                validShip = true;
                                break;
                            }
                        }
                    }
                    if (!validShip) return;
                    for (Map.Entry<Integer, Integer> e : claimedShipByPlayer.entrySet()) {
                        if (e.getKey() != c.playerId && e.getValue() == targetShipId) return;
                    }
                    claimedShipByPlayer.put(c.playerId, targetShipId);
                    c.teamId = 0;
                }
                broadcastRoom("");
            } else if (action == RoomState.CAMPAIGN_LAUNCH && c.playerId == campaignHostId && activeCampaignBundle != null) {
                launchCampaignBattle();
            } else if (action == RoomState.CAMPAIGN_ABORT && c.playerId == campaignHostId) {
                if (detachedEncounterMode && !detachedResultDispatched && detachedEncounterId > 0) {
                    detachedResultDispatched = true;
                    dispatchBattleResultToHost(makeAbortedResult(detachedEncounterId));
                }
                resetBattle();
            }
            return;
        }
        if (roomPhase == RoomState.WAITING && (action == RoomState.JOIN_A || action == RoomState.JOIN_B)) {
            c.teamId = (byte) (action == RoomState.JOIN_A ? 0 : 1);
        } else if (roomPhase == RoomState.WAITING && action == RoomState.START && c.playerId == hostId && roomState("").bothTeamsPresent()) {
            roomPhase = RoomState.SELECTING;
        } else if (roomPhase == RoomState.SELECTING && action == RoomState.CONFIRM && c.teamId >= 0 && c.fleet == null) {
            c.fleet = fleet;
            if (deployIfReady()) return;
        } else return;
        broadcastRoom("");
    }

    private void autoClaimShipFor(int playerId, boolean preferFlagship) {
        if (activeCampaignBundle == null) return;
        Set<Integer> taken = new HashSet<>(claimedShipByPlayer.values());
        int fallbackPlayerShipId = 0;
        int fallbackAllyShipId = 0;
        for (CampaignBattleBundle.MemberData md : activeCampaignBundle.members) {
            if (md.teamId != 0 || taken.contains(md.shipId)) continue;
            if (preferFlagship && md.flagship && !md.ally) {
                claimedShipByPlayer.put(playerId, md.shipId);
                return;
            }
            if (!md.ally) {
                if (fallbackPlayerShipId == 0) fallbackPlayerShipId = md.shipId;
            } else {
                if (fallbackAllyShipId == 0) fallbackAllyShipId = md.shipId;
            }
        }
        int chosen = fallbackPlayerShipId > 0 ? fallbackPlayerShipId : fallbackAllyShipId;
        if (chosen > 0) claimedShipByPlayer.put(playerId, chosen);
    }

    private ClientSession findSessionByPlayerId(int playerId) {
        if (playerId <= 0) return null;
        for (ClientSession s : sessions.values()) {
            if (s.playerId == playerId) return s;
        }
        return null;
    }

    private void sendJoinRejectAndFlush(TcpConn tc, String reason) {
        if (tc == null || tc.transport == null) return;
        try {
            sendBuf.clear();
            NetProtocol.encodeJoinReject(sendBuf, reason);
            sendBuf.flip();
            byte[] frame = new byte[sendBuf.remaining()];
            sendBuf.get(frame);
            tc.outbound.add(ByteBuffer.wrap(frame));
            if (tc.tls != null) tc.tls.pump();
            tc.outbound.flush(tc.transport);
        } catch (Throwable ignored) {
        }
    }

    private void sendShadowCmdTo(ClientSession target, ShadowCampaignState.ShadowCmd cmd) {
        if (target == null || target.tcpChannel == null || cmd == null) return;
        sendBuf.clear();
        NetProtocol.encodeShadowCmd(sendBuf, NetProtocol.PKT_S2C_SHADOW_CMD, cmd);
        sendBuf.flip();
        try { sendTcpPacket(target.tcpChannel, sendBuf.duplicate()); }
        catch (IOException e) { closeClient(target); }
    }

    private int countNonShadowSessions() {
        int count = 0;
        for (ClientSession s : sessions.values()) {
            if (!s.shadowOnly) count++;
        }
        return count;
    }

    private static ShadowCampaignState.BattleResultData makeAbortedResult(int encounterId) {
        ShadowCampaignState.BattleResultData res = new ShadowCampaignState.BattleResultData();
        res.encounterId = encounterId;
        res.winnerSide = ShadowCampaignState.WINNER_ABORTED;
        res.combatTime = 0f;
        return res;
    }

    private void sendBattleResultTo(ClientSession target, ShadowCampaignState.BattleResultData res) {
        if (target == null || target.tcpChannel == null || res == null) return;
        sendBuf.clear();
        NetProtocol.encodeShadowBattleResult(sendBuf, NetProtocol.PKT_S2C_SHADOW_BATTLE_RESULT, res);
        sendBuf.flip();
        try { sendTcpPacket(target.tcpChannel, sendBuf.duplicate()); }
        catch (IOException e) { closeClient(target); }
    }

    private void dispatchBattleResultToHost(ShadowCampaignState.BattleResultData res) {
        if (res == null) return;
        if (isLocalCampaignHostActive()) {
            pendingBattleResultForHost = null;
            localCampaignHost.onBattleResult(res);
            return;
        }
        ClientSession host = findSessionByPlayerId(shadowHostPlayerId);
        if (host != null && host.tcpChannel != null) {
            pendingBattleResultForHost = null;
            sendBattleResultTo(host, res);
        } else {
            pendingBattleResultForHost = res;
        }
    }

    public void onBattleStateTick() {
        if (!detachedEncounterMode || detachedResultDispatched || roomPhase != RoomState.IN_BATTLE) return;
        byte st = battle.getBattleState();
        if (st == WorldSnapshot.STATE_TEAM_A_WIN
                || st == WorldSnapshot.STATE_TEAM_B_WIN
                || st == WorldSnapshot.STATE_DRAW) {
            detachedResultDispatched = true;
            ShadowCampaignState.BattleResultData res = battle.captureBattleResult(detachedEncounterId);
            dispatchBattleResultToHost(res);
        }
    }

    private void handleShadowCmd(ClientSession session, ShadowCampaignState.ShadowCmd cmd) {
        switch (cmd.cmdType) {
            case ShadowCampaignState.CMD_REGISTER_HOST: {
                if (session.utilityOnly) break;
                if (isLocalCampaignHostActive()) {
                    ShadowCampaignState.ShadowCmd notice = new ShadowCampaignState.ShadowCmd();
                    notice.cmdType = ShadowCampaignState.CMD_BATTLE_NOTICE;
                    notice.targetEntityId = "[SS-MP] 当前服务端已启用 v0.3 无头专用战役模式，请直接以客户端身份加入即可！";
                    sendShadowCmdTo(session, notice);
                    break;
                }
                boolean fromLoopback = (session.address instanceof InetSocketAddress)
                        && ((InetSocketAddress) session.address).getAddress().isLoopbackAddress();
                if (!fromLoopback || !"__worker_ctrl__".equals(session.playerName)) {
                    break;
                }
                if (shadowHostPlayerId != 0 && shadowHostPlayerId != session.playerId
                        && findSessionByPlayerId(shadowHostPlayerId) != null) {
                    break;
                }
                session.shadowOnly = true;
                session.teamId = -1;
                claimedShipByPlayer.remove(session.playerId);
                shadowHostPlayerId = session.playerId;
                shadowSubscribers.remove(session.playerId);
                if (pendingBattleResultForHost != null) {
                    ShadowCampaignState.BattleResultData cached = pendingBattleResultForHost;
                    pendingBattleResultForHost = null;
                    sendBattleResultTo(session, cached);
                }
                break;
            }
            case ShadowCampaignState.CMD_SUBSCRIBE_FRIEND: {
                if (session.playerId == shadowHostPlayerId) break;
                session.shadowOnly = true;
                session.teamId = -1;
                session.controlledShipId = -1;
                session.baselineArmor.clear();
                session.baselineShots.clear();
                claimedShipByPlayer.remove(session.playerId);
                boolean alreadyJoined = shadowSubscribers.contains(session.playerId);
                shadowSubscribers.add(session.playerId);
                if (!alreadyJoined && shadowSubscribers.size() > 1) {
                    ShadowCampaignState.ShadowCmd joinNote = new ShadowCampaignState.ShadowCmd();
                    joinNote.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
                    joinNote.fromPlayerId = session.playerId;
                    joinNote.fromPlayerName = "系统";
                    joinNote.paramByte = 2;
                    joinNote.targetEntityId = session.playerName + " 加入了战役联机（当前在线玩家 " + shadowSubscribers.size() + " 人）";
                    for (Integer subId : shadowSubscribers) {
                        if (subId == session.playerId) continue;
                        ClientSession sub = findSessionByPlayerId(subId);
                        if (sub != null) sendShadowCmdTo(sub, joinNote);
                    }
                }
                if (isLocalCampaignHostActive()) {
                    localCampaignHost.onSubscriberJoin(session.playerId, session.playerName);
                } else {
                    ShadowCampaignState.ShadowCmd offline = new ShadowCampaignState.ShadowCmd();
                    offline.cmdType = ShadowCampaignState.CMD_HOST_OFFLINE;
                    sendShadowCmdTo(session, offline);
                }
                if (roomPhase == RoomState.CAMPAIGN_CLAIM
                        || (roomPhase == RoomState.IN_BATTLE && battle.getRoster().campaignMode)) {
                    if (detachedEncounterMode) {
                        ShadowCampaignState.ShadowCmd invite = new ShadowCampaignState.ShadowCmd();
                        invite.cmdType = ShadowCampaignState.CMD_BATTLE_INVITE;
                        invite.paramByte = (byte) (session.playerId == detachedInitiatorShadowId ? 1 : 2);
                        invite.locationSeq = detachedEncounterId;
                        invite.targetEntityId = detachedTitle.isEmpty() ? "特遣队独立拦截战局" : detachedTitle;
                        sendShadowCmdTo(session, invite);
                    }
                    broadcastRoom("");
                }
                break;
            }
            case ShadowCampaignState.CMD_UNSUBSCRIBE_FRIEND: {
                if (shadowSubscribers.remove(session.playerId) && !shadowSubscribers.isEmpty()) {
                    ShadowCampaignState.ShadowCmd leaveNote = new ShadowCampaignState.ShadowCmd();
                    leaveNote.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
                    leaveNote.fromPlayerId = session.playerId;
                    leaveNote.fromPlayerName = "系统";
                    leaveNote.paramByte = 2;
                    leaveNote.targetEntityId = session.playerName + " 离开了战役联机（当前在线玩家 " + shadowSubscribers.size() + " 人）";
                    for (Integer subId : shadowSubscribers) {
                        ClientSession sub = findSessionByPlayerId(subId);
                        if (sub != null) sendShadowCmdTo(sub, leaveNote);
                    }
                }
                if (isLocalCampaignHostActive()) {
                    localCampaignHost.onSubscriberLeave(session.playerId);
                }
                break;
            }
            case ShadowCampaignState.CMD_PREPARE_DETACHED_BATTLE: {
                if (session.playerId != shadowHostPlayerId) break;
                if (roomPhase != RoomState.WAITING) {
                    sendBattleResultTo(session, makeAbortedResult(cmd.locationSeq));
                    break;
                }
                pendingDetachedEncounterId = cmd.locationSeq;
                pendingDetachedInitiatorId = cmd.fromPlayerId;
                pendingDetachedInitiatorName = cmd.fromPlayerName != null ? cmd.fromPlayerName : "";
                pendingDetachedTitle = cmd.targetEntityId != null ? cmd.targetEntityId : "";
                break;
            }
            case ShadowCampaignState.CMD_ABORT_DETACHED_BATTLE: {
                if (isLocalCampaignHostActive()) {
                    if (!session.utilityOnly && shadowSubscribers.contains(session.playerId)) {
                        cmd.fromPlayerId = session.playerId;
                        cmd.fromPlayerName = session.playerName;
                        localCampaignHost.onShadowCmd(session.playerId, session.playerName, cmd);
                    }
                    break;
                }
                if (session.playerId != shadowHostPlayerId
                        && (detachedInitiatorShadowId <= 0 || session.playerId != detachedInitiatorShadowId)) {
                    break;
                }
                if (cmd.locationSeq == 0 || cmd.locationSeq == pendingDetachedEncounterId) {
                    pendingDetachedEncounterId = 0;
                }
                if (detachedEncounterMode && (cmd.locationSeq == 0 || cmd.locationSeq == detachedEncounterId)) {
                    if (!detachedResultDispatched && detachedEncounterId > 0) {
                        detachedResultDispatched = true;
                        dispatchBattleResultToHost(makeAbortedResult(detachedEncounterId));
                    }
                    resetBattle();
                }
                break;
            }
            case ShadowCampaignState.CMD_CHAT_MESSAGE: {
                if (session.utilityOnly || !shadowSubscribers.contains(session.playerId)) break;
                long chatNow = System.currentTimeMillis();
                if (chatNow - session.lastChatWindowMs >= 3000L) {
                    session.lastChatWindowMs = chatNow;
                    session.chatCountInWindow = 0;
                }
                if (session.chatCountInWindow >= 6) break;
                session.chatCountInWindow++;
                String cleanMsg = sanitizeChatText(cmd.targetEntityId);
                if (cleanMsg.isEmpty()) break;
                if (isLocalCampaignHostActive() && cleanMsg.startsWith("/")) {
                    cmd.fromPlayerId = session.playerId;
                    cmd.fromPlayerName = session.playerName;
                    cmd.targetEntityId = cleanMsg;
                    localCampaignHost.onShadowCmd(session.playerId, session.playerName, cmd);
                    break;
                }
                cmd.fromPlayerId = session.playerId;
                cmd.fromPlayerName = session.playerName;
                cmd.paramByte = 0;
                cmd.targetEntityId = cleanMsg;
                for (Integer recId : shadowSubscribers) {
                    ClientSession rec = findSessionByPlayerId(recId);
                    if (rec != null) sendShadowCmdTo(rec, cmd);
                }
                break;
            }
            default: {
                if (session.utilityOnly || !shadowSubscribers.contains(session.playerId)) break;
                if (isLocalCampaignHostActive()) {
                    cmd.fromPlayerId = session.playerId;
                    cmd.fromPlayerName = session.playerName;
                    localCampaignHost.onShadowCmd(session.playerId, session.playerName, cmd);
                }
                break;
            }
        }
    }

    public List<Integer> getShadowSubscriberIds() {
        return new ArrayList<>(shadowSubscribers);
    }

    public boolean isCampaignBattleActive() {
        return roomPhase == RoomState.CAMPAIGN_CLAIM
                || (roomPhase == RoomState.IN_BATTLE && battle.getRoster().campaignMode);
    }

    public void sendLocalShadowCmd(int targetPlayerId, ShadowCampaignState.ShadowCmd cmd) {
        if (cmd == null) return;
        if (targetPlayerId > 0) {
            ClientSession target = findSessionByPlayerId(targetPlayerId);
            if (target != null) sendShadowCmdTo(target, cmd);
        } else {
            for (Integer subId : shadowSubscribers) {
                ClientSession sub = findSessionByPlayerId(subId);
                if (sub != null) sendShadowCmdTo(sub, cmd);
            }
        }
    }

    public void sendLocalShadowSystem(int targetPlayerId, ShadowCampaignState.ShadowSystemData data) {
        if (data == null || targetPlayerId <= 0) return;
        ClientSession target = findSessionByPlayerId(targetPlayerId);
        if (target == null || target.tcpChannel == null) return;
        sendBuf.clear();
        try {
            NetProtocol.encodeShadowSystem(sendBuf, NetProtocol.PKT_S2C_SHADOW_SYSTEM, data);
            sendBuf.flip();
            sendTcpPacket(target.tcpChannel, sendBuf.duplicate());
        } catch (RuntimeException ignored) {
        } catch (IOException e) {
            closeClient(target);
        }
    }

    public void sendLocalShadowTick(int targetPlayerId, ShadowCampaignState.ShadowTickData tick) {
        if (tick == null || targetPlayerId <= 0) return;
        ClientSession target = findSessionByPlayerId(targetPlayerId);
        if (target == null || target.tcpChannel == null) return;
        sendBuf.clear();
        try {
            NetProtocol.encodeShadowTick(sendBuf, NetProtocol.PKT_S2C_SHADOW_TICK, tick);
            sendBuf.flip();
            sendTcpPacket(target.tcpChannel, sendBuf.duplicate());
        } catch (RuntimeException ignored) {
        } catch (IOException e) {
            closeClient(target);
        }
    }

    public void sendLocalCoopRoster(int targetPlayerId, SameSaveState.CoopRosterData data) {
        if (data == null || targetPlayerId <= 0) return;
        ClientSession target = findSessionByPlayerId(targetPlayerId);
        if (target == null || target.tcpChannel == null) return;
        sendBuf.clear();
        try {
            NetProtocol.encodeCoopRoster(sendBuf, NetProtocol.PKT_S2C_COOP_ROSTER, data);
            sendBuf.flip();
            sendTcpPacket(target.tcpChannel, sendBuf.duplicate());
        } catch (RuntimeException ignored) {
        } catch (IOException e) {
            closeClient(target);
        }
    }

    public void sendLocalEconDelta(int targetPlayerId, EconSyncState.EconDeltaPacket delta) {
        if (delta == null) return;
        sendBuf.clear();
        try {
            NetProtocol.encodeEconDelta(sendBuf, NetProtocol.PKT_S2C_ECON_DELTA, delta);
            sendBuf.flip();
        } catch (RuntimeException e) {
            return;
        }
        if (targetPlayerId > 0) {
            if (!shadowSubscribers.contains(targetPlayerId)) return;
            ClientSession target = findSessionByPlayerId(targetPlayerId);
            if (target != null && target.tcpChannel != null) {
                try { sendTcpPacket(target.tcpChannel, sendBuf.duplicate()); }
                catch (IOException e) { closeClient(target); }
            }
        } else {
            for (Integer subId : shadowSubscribers) {
                ClientSession sub = findSessionByPlayerId(subId);
                if (sub != null && sub.tcpChannel != null) {
                    try { sendTcpPacket(sub.tcpChannel, sendBuf.duplicate()); }
                    catch (IOException e) { closeClient(sub); }
                }
            }
        }
    }

    public void sendLocalRelDelta(int targetPlayerId, FactionRelState.RelDeltaPacket rel) {
        if (rel == null) return;
        sendBuf.clear();
        try {
            NetProtocol.encodeRelDelta(sendBuf, NetProtocol.PKT_S2C_REL_DELTA, rel);
            sendBuf.flip();
        } catch (RuntimeException e) {
            return;
        }
        if (targetPlayerId > 0) {
            if (!shadowSubscribers.contains(targetPlayerId)) return;
            ClientSession target = findSessionByPlayerId(targetPlayerId);
            if (target != null && target.tcpChannel != null) {
                try { sendTcpPacket(target.tcpChannel, sendBuf.duplicate()); }
                catch (IOException e) { closeClient(target); }
            }
        } else {
            for (Integer subId : shadowSubscribers) {
                ClientSession sub = findSessionByPlayerId(subId);
                if (sub != null && sub.tcpChannel != null) {
                    try { sendTcpPacket(sub.tcpChannel, sendBuf.duplicate()); }
                    catch (IOException e) { closeClient(sub); }
                }
            }
        }
    }

    public int updateLocalStoredSaveSilent(byte[] zipBytes, String fingerprint, String seedString, String hostName) {
        if (zipBytes == null || zipBytes.length == 0 || zipBytes.length > SaveTransferState.MAX_SAVE_BYTES) {
            return 0;
        }
        storedSaveId++;
        storedSaveBytes = zipBytes;
        storedSaveFingerprint = fingerprint != null ? fingerprint : "";
        storedSaveSeed = seedString != null ? seedString : "";
        storedSaveHostName = hostName != null ? hostName : "";
        return storedSaveId;
    }

    public int publishLocalStoredSave(byte[] zipBytes, String fingerprint, String seedString, String hostName) {
        int saveId = updateLocalStoredSaveSilent(zipBytes, fingerprint, seedString, hostName);
        if (saveId <= 0) {
            return 0;
        }
        ShadowCampaignState.ShadowCmd saveReady = new ShadowCampaignState.ShadowCmd();
        saveReady.cmdType = ShadowCampaignState.CMD_SAVE_READY;
        saveReady.locationSeq = saveId;
        saveReady.x = Math.max(1f, zipBytes.length / 1024f);
        saveReady.fromPlayerId = 0;
        saveReady.fromPlayerName = storedSaveHostName;
        saveReady.targetEntityId = storedSaveFingerprint;
        sendLocalShadowCmd(0, saveReady);
        return saveId;
    }

    public boolean startLocalDetachedBattle(
            int encounterId, int initiatorPlayerId, String initiatorName,
            String title, CampaignBattleBundle bundle) {
        if (roomPhase != RoomState.WAITING || bundle == null || encounterId <= 0) return false;
        byte[] compressed;
        try {
            MemberCodec.validateVanillaBundle(bundle);
            compressed = bundle.toCompressedBytes();
        } catch (Exception ex) {
            System.err.println("[ss-server] startLocalDetachedBattle failed: " + ex.getMessage());
            return false;
        }
        detachedEncounterMode = true;
        detachedEncounterId = encounterId;
        detachedInitiatorShadowId = initiatorPlayerId;
        detachedInitiatorName = initiatorName != null ? initiatorName : "";
        detachedTitle = title != null ? title : "";
        detachedWaitingSinceMs = System.currentTimeMillis();
        detachedResultDispatched = false;
        pendingDetachedEncounterId = 0;
        pendingDetachedInitiatorId = 0;
        pendingDetachedInitiatorName = "";
        pendingDetachedTitle = "";
        campaignBundleId = encounterId * 100;
        activeCampaignBundle = bundle;
        activeCampaignCompressed = compressed;
        campaignHostId = 0;
        roomPhase = RoomState.CAMPAIGN_CLAIM;
        claimedShipByPlayer.clear();

        List<ClientSession> players = getClientsSnapshot();
        players.sort(java.util.Comparator.comparingInt(a -> a.playerId));
        if (detachedInitiatorName != null && !detachedInitiatorName.isEmpty()) {
            for (ClientSession p : players) {
                if (!p.shadowOnly && detachedInitiatorName.equalsIgnoreCase(p.playerName)) {
                    campaignHostId = p.playerId;
                    hostId = p.playerId;
                    break;
                }
            }
        }
        for (ClientSession p : players) {
            if (p.shadowOnly) continue;
            p.fleet = null;
            p.teamId = 0;
            if (campaignHostId == 0) {
                campaignHostId = p.playerId;
                hostId = p.playerId;
            }
            autoClaimShipFor(p.playerId, p.playerId == campaignHostId);
            sendCampaignBundleTo(p, battle.getBattleEpoch(), campaignBundleId, activeCampaignCompressed);
        }
        for (Integer subId : shadowSubscribers) {
            ClientSession sub = findSessionByPlayerId(subId);
            if (sub != null) {
                ShadowCampaignState.ShadowCmd invite = new ShadowCampaignState.ShadowCmd();
                invite.cmdType = ShadowCampaignState.CMD_BATTLE_INVITE;
                invite.paramByte = (byte) (subId == detachedInitiatorShadowId ? 1 : 2);
                invite.locationSeq = detachedEncounterId;
                invite.targetEntityId = detachedTitle;
                sendShadowCmdTo(sub, invite);
            }
        }
        broadcastRoom("无头战役独立战局已就绪，请认领战舰。");
        return true;
    }

    public void abortLocalDetachedBattle(int encounterId) {
        if (detachedEncounterMode && (encounterId == 0 || encounterId == detachedEncounterId)) {
            if (!detachedResultDispatched && detachedEncounterId > 0) {
                detachedResultDispatched = true;
                dispatchBattleResultToHost(makeAbortedResult(detachedEncounterId));
            }
            resetBattle();
        }
    }

    private void sendCampaignBundleTo(ClientSession target, int epoch, int bundleId, byte[] compressed) {
        if (target == null || target.tcpChannel == null || compressed == null) return;
        List<byte[]> chunks = CampaignBattleBundle.splitChunks(compressed, CampaignBattleBundle.DEFAULT_CHUNK_BYTES);
        short total = (short) chunks.size();
        for (short i = 0; i < chunks.size(); i++) {
            sendBuf.clear();
            NetProtocol.encodeCampaignChunk(sendBuf, NetProtocol.PKT_S2C_CAMPAIGN_CHUNK, epoch, bundleId, i, total, chunks.get(i));
            sendBuf.flip();
            try { sendTcpPacket(target.tcpChannel, sendBuf.duplicate()); }
            catch (IOException e) { closeClient(target); break; }
        }
    }

    private void launchCampaignBattle() {
        Map<Integer, Integer> ownerByShipId = new HashMap<>();
        for (Map.Entry<Integer, Integer> e : claimedShipByPlayer.entrySet()) {
            boolean online = false;
            for (ClientSession s : sessions.values()) {
                if (s.playerId == e.getKey() && s.teamId == 0) {
                    online = true;
                    break;
                }
            }
            if (online) ownerByShipId.put(e.getValue(), e.getKey());
        }
        FleetRoster roster = FleetRoster.fromCampaignBundle(campaignBundleId, activeCampaignBundle, ownerByShipId);
        try {
            battle.deployCampaign(roster);
        } catch (RuntimeException e) {
            e.printStackTrace(System.err);
            resetBattle();
            broadcastRoom("战役舰队部署失败，已回到房间。");
            return;
        }
        for (ClientSession seat : reserved.values()) {
            seat.teamId = -1;
            seat.fleet = null;
            seat.controlledShipId = -1;
        }
        roomPhase = RoomState.IN_BATTLE;
        refreshSessions();
        broadcastRoom("");
    }

    private boolean deployIfReady() {
        List<ClientSession> players = getClientsSnapshot();
        players.sort(java.util.Comparator.comparingInt(c -> c.playerId));
        int[] count = new int[2], placed = new int[2];
        for (ClientSession c : players) {
            if (c.teamId < 0) continue;
            if (c.fleet == null) return false;
            count[c.teamId] += FleetRoster.SHIPS_PER_PLAYER;
        }
        if (count[0] == 0 || count[1] == 0) return false;
        FleetRoster roster = new FleetRoster();
        for (ClientSession c : players) {
            if (c.teamId < 0) continue;
            roster.addPlayer(c.playerId, c.teamId, c.fleet, placed[c.teamId], count[c.teamId]);
            placed[c.teamId] += FleetRoster.SHIPS_PER_PLAYER;
        }
        try {
            battle.deploy(roster);
        } catch (RuntimeException e) {
            e.printStackTrace(System.err);
            resetBattle();
            broadcastRoom("舰队部署失败，请重新选船。");
            return true;
        }
        for (ClientSession seat : reserved.values()) {
            seat.teamId = -1;
            seat.fleet = null;
            seat.controlledShipId = -1;
        }
        roomPhase = RoomState.IN_BATTLE;
        refreshSessions();
        broadcastRoom("");
        return true;
    }

    public void abortBattle() {
        resetBattle();
        broadcastRoom("本局模拟异常，已回到房间。");
    }

    public void resetBattle() {
        battle.resetBattle();
        reassignPlayers();
    }

    public void reassignPlayers() {
        if (detachedEncounterMode && !detachedResultDispatched && detachedEncounterId > 0) {
            detachedResultDispatched = true;
            dispatchBattleResultToHost(makeAbortedResult(detachedEncounterId));
        }
        detachedEncounterMode = false;
        detachedEncounterId = 0;
        detachedInitiatorShadowId = 0;
        detachedInitiatorName = "";
        detachedTitle = "";
        detachedWaitingSinceMs = 0L;
        detachedResultDispatched = false;
        pendingDetachedEncounterId = 0;
        pendingDetachedInitiatorId = 0;
        pendingDetachedInitiatorName = "";
        pendingDetachedTitle = "";
        roomPhase = RoomState.WAITING;
        campaignHostId = 0;
        campaignBundleId = 0;
        activeCampaignBundle = null;
        activeCampaignCompressed = null;
        claimedShipByPlayer.clear();
        if (sessions.isEmpty()) reserved.clear();
        for (ClientSession seat : reserved.values()) {
            seat.fleet = null;
            seat.controlledShipId = -1;
        }
        for (ClientSession c : sessions.values()) {
            c.fleet = null;
            c.campaignAssembler.reset();
        }
        refreshSessions();
        broadcastRoom("");
    }

    private void refreshSessions() {
        Set<Integer> assigned = new HashSet<>();
        for (ClientSession c : sessions.values()) {
            if (c.teamId < 0) {
                c.controlledShipId = -1;
            } else {
                c.controlledShipId = battle.availableOwnedShip(c.playerId, assigned);
                if (c.controlledShipId > 0) assigned.add(c.controlledShipId);
            }
            c.pendingCampaignShipId = -1;
            c.lastSeenMs = System.currentTimeMillis();
            c.autopilotEnabled = false;
            c.latestInput = null;
            c.firePresses.clear();
            c.lastInputSeq = 0;
            c.appliedInputSeq = 0;
            c.actions.clear();
            c.appliedTacticalCount = 0;
            c.baselineArmor.clear();
            c.baselineShots.clear();
            c.initialState = false;
            c.lastMotionTick = 0;
            c.pendingRequestedShipSlot = -1;
            c.positionResetPending = c.controlledShipId > 0;
            c.setbackCooldownTicks = Math.max(1, config.tickRate / 4);
            try { sendJoinAck(c); } catch (IOException e) { closeClient(c); }
        }
    }

    private void sendJoinAck(ClientSession session) throws IOException {
        session.publishedShipId = Integer.MIN_VALUE;
        NetProtocol.JoinAck ack = new NetProtocol.JoinAck();
        ack.playerId = session.playerId;
        ack.teamId = session.teamId;
        ack.tickRate = config.tickRate;
        ack.snapshotRate = config.snapshotRate;
        ack.roster = battle.getRoster();
        ack.campaignMode = ack.roster.campaignMode;
        ack.campaignBundleId = ack.roster.campaignBundleId;
        ack.mapHalfWidth = ack.roster.mapHalfWidth;
        ack.mapHalfHeight = ack.roster.mapHalfHeight;
        ack.resumeToken = session.resumeToken;
        ack.controlledShipId = session.controlledShipId;
        ack.battleEpoch = battle.getBattleEpoch();
        sendBuf.clear();
        NetProtocol.encodeJoinAck(sendBuf, ack);
        sendBuf.flip();
        sendTcpPacket(session.tcpChannel, sendBuf);
    }

    public boolean needsControlSnapshot() {
        for (ClientSession c : sessions.values()) {
            if (c.shadowOnly) continue;
            if (c.publishedShipId != c.controlledShipId || c.positionResetPending) return true;
        }
        return false;
    }

    public void broadcastSnapshot(WorldSnapshot canonicalSnap) {
        if (tcpServer == null || !tcpServer.isOpen() || sessions.isEmpty()) return;
        List<WorldSnapshot> parts = canonicalSnap.splitForTransport();
        for (ClientSession c : sessions.values()) {
            if (c.shadowOnly) continue;
            try {
                canonicalSnap.lastProcessedInputSeq = c.appliedInputSeq;
                canonicalSnap.tacticalAck = c.appliedTacticalCount;
                canonicalSnap.forcePositionReset = !canonicalSnap.animationOnly && c.positionResetPending;
                TacticalState tac = canonicalSnap.animationOnly ? null : battle.getTeamTactical(c.teamId);
                canonicalSnap.initialState = c.initialState && !canonicalSnap.animationOnly;
                if (!canonicalSnap.animationOnly && (!c.baselineShots.isEmpty() || !c.baselineArmor.isEmpty())) {
                    WorldSnapshot seed = new WorldSnapshot();
                    seed.tick = canonicalSnap.tick;
                    seed.battleEpoch = canonicalSnap.battleEpoch;
                    seed.moreParts = true;
                    seed.missilesComplete = false;
                    battle.fillBaseline(c, seed);
                    for (WorldSnapshot part : seed.splitForTransport()) {
                        sendBuf.clear();
                        NetProtocol.encodeSnapshot(sendBuf, part, c.teamId, c.controlledShipId, null);
                        sendTcpPacket(c.tcpChannel, sendBuf.flip());
                    }
                }
                for (WorldSnapshot part : parts) {
                    sendBuf.clear();
                    NetProtocol.encodeSnapshot(sendBuf, part, c.teamId, c.controlledShipId, part.moreParts ? null : tac);
                    sendBuf.flip();
                    sendTcpPacket(c.tcpChannel, sendBuf);
                }
                if (!canonicalSnap.animationOnly) {
                    c.initialState = false;
                    c.publishedShipId = c.controlledShipId;
                    c.positionResetPending = false;
                }
            } catch (IOException e) {
                if (c.tcpChannel != null) {
                    try { c.tcpChannel.close(); } catch (IOException ignored) {}
                }
            }
        }
    }

    public List<ClientSession> getClientsSnapshot() {
        return new ArrayList<>(sessions.values());
    }

    public byte getTeamCount(int teamId) {
        int count = 0;
        for (ClientSession c : sessions.values()) {
            if (c.teamId == teamId) count++;
        }
        return (byte) count;
    }

    public String getPlayersSummary() {
        if (sessions.isEmpty()) return "No players connected.";
        StringBuilder sb = new StringBuilder();
        for (ClientSession c : sessions.values()) {
            sb.append(String.format("  - [id=%d] %s (%s) Team=%s ShipId=%d auto=%s lastSeq=%d appliedSeq=%d\n",
                    c.playerId, c.playerName, c.address,
                    c.teamId < 0 ? "Lobby/observer" : c.teamId == 0 ? "A" : "B", c.controlledShipId,
                    c.autopilotEnabled, c.lastInputSeq, c.appliedInputSeq));
        }
        return sb.toString();
    }

    private static String sanitizeChatText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || Character.isISOControl(c)) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    private void sendSaveSyncTo(ClientSession target, SaveTransferState.SaveSyncMsg msg) {
        if (target == null || target.tcpChannel == null || msg == null) return;
        sendBuf.clear();
        NetProtocol.encodeSaveSync(sendBuf, NetProtocol.PKT_S2C_SAVE_SYNC, msg);
        sendBuf.flip();
        try { sendTcpPacket(target.tcpChannel, sendBuf.duplicate()); }
        catch (IOException e) { closeClient(target); }
    }

    private void handleSaveSync(ClientSession session, SaveTransferState.SaveSyncMsg msg) {
        switch (msg.kind) {
            case SaveTransferState.KIND_QUERY_INFO:
            case SaveTransferState.KIND_DOWNLOAD_REQ: {
                SaveTransferState.SaveSyncMsg reply = new SaveTransferState.SaveSyncMsg();
                reply.kind = SaveTransferState.KIND_DOWNLOAD_META;
                if (storedSaveBytes == null || storedSaveBytes.length == 0) {
                    reply.status = SaveTransferState.STATUS_NO_SAVE;
                    reply.message = "No shared save on server";
                    sendSaveSyncTo(session, reply);
                    return;
                }
                int chunks = (storedSaveBytes.length + SaveTransferState.CHUNK_SIZE - 1) / SaveTransferState.CHUNK_SIZE;
                reply.saveId = storedSaveId;
                reply.totalBytes = storedSaveBytes.length;
                reply.totalChunks = chunks;
                reply.fingerprint = storedSaveFingerprint;
                reply.seedString = storedSaveSeed;
                reply.hostName = storedSaveHostName;
                if (msg.kind == SaveTransferState.KIND_DOWNLOAD_REQ
                        && msg.fingerprint != null && !msg.fingerprint.isEmpty()
                        && msg.fingerprint.equals(storedSaveFingerprint)) {
                    reply.status = SaveTransferState.STATUS_UP_TO_DATE;
                } else {
                    reply.status = SaveTransferState.STATUS_OK;
                }
                sendSaveSyncTo(session, reply);
                break;
            }
            case SaveTransferState.KIND_DOWNLOAD_CHUNK_REQ: {
                if (storedSaveBytes == null || storedSaveBytes.length == 0 || msg.saveId != storedSaveId) {
                    SaveTransferState.SaveSyncMsg err = new SaveTransferState.SaveSyncMsg();
                    err.kind = SaveTransferState.KIND_DOWNLOAD_META;
                    err.status = SaveTransferState.STATUS_ERROR;
                    err.message = "Requested save unavailable";
                    sendSaveSyncTo(session, err);
                    return;
                }
                int totalChunks = (storedSaveBytes.length + SaveTransferState.CHUNK_SIZE - 1) / SaveTransferState.CHUNK_SIZE;
                if (msg.chunkIndex < 0 || msg.chunkIndex >= totalChunks) {
                    SaveTransferState.SaveSyncMsg err = new SaveTransferState.SaveSyncMsg();
                    err.kind = SaveTransferState.KIND_DOWNLOAD_META;
                    err.status = SaveTransferState.STATUS_ERROR;
                    err.message = "Chunk index out of range";
                    sendSaveSyncTo(session, err);
                    return;
                }
                int start = msg.chunkIndex * SaveTransferState.CHUNK_SIZE;
                int len = Math.min(SaveTransferState.CHUNK_SIZE, storedSaveBytes.length - start);
                byte[] slice = new byte[len];
                System.arraycopy(storedSaveBytes, start, slice, 0, len);
                SaveTransferState.SaveSyncMsg chunkMsg = new SaveTransferState.SaveSyncMsg();
                chunkMsg.kind = SaveTransferState.KIND_DOWNLOAD_CHUNK;
                chunkMsg.status = SaveTransferState.STATUS_OK;
                chunkMsg.saveId = storedSaveId;
                chunkMsg.totalBytes = storedSaveBytes.length;
                chunkMsg.chunkIndex = msg.chunkIndex;
                chunkMsg.totalChunks = totalChunks;
                chunkMsg.data = slice;
                sendSaveSyncTo(session, chunkMsg);
                break;
            }
            default:
                break;
        }
    }
}

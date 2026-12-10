package ssmp.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.EconSyncState;
import ssmp.protocol.FactionRelState;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.RoomState;
import ssmp.protocol.SameSaveState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;
import ssmp.protocol.TcpFrameQueue;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.TacticalState;
import ssmp.protocol.WorldSnapshot;

public final class MpClientNetwork {
    private static final class ReceivedBundle {
        final int id;
        final CampaignBattleBundle bundle;

        ReceivedBundle(int id, CampaignBattleBundle bundle) {
            this.id = id;
            this.bundle = bundle;
        }
    }

    private final MpClientConfig config;
    private volatile RoomState room;
    private volatile long resumeToken;
    private final CampaignBattleBundle.ChunkAssembler campaignAssembler = new CampaignBattleBundle.ChunkAssembler();
    private volatile ReceivedBundle receivedCampaignBundle;
    private final ConcurrentLinkedQueue<ShadowCampaignState.ShadowSystemData> shadowSystemInbox = new ConcurrentLinkedQueue<>();
    private final AtomicReference<ShadowCampaignState.ShadowTickData> latestShadowTick = new AtomicReference<>(null);
    private final ConcurrentLinkedQueue<ShadowCampaignState.ShadowCmd> shadowCmdInbox = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<SameSaveState.CoopRosterData> coopRosterInbox = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<EconSyncState.EconDeltaPacket> econDeltaInbox = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<FactionRelState.RelDeltaPacket> relDeltaInbox = new ConcurrentLinkedQueue<>();
    private final ByteBuffer sendScratch = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);

    public ShadowCampaignState.ShadowSystemData pollShadowSystem() {
        return shadowSystemInbox.poll();
    }

    public ShadowCampaignState.ShadowTickData pollLatestShadowTick() {
        return latestShadowTick.getAndSet(null);
    }

    public ShadowCampaignState.ShadowCmd pollShadowCmd() {
        return shadowCmdInbox.poll();
    }

    public SameSaveState.CoopRosterData pollCoopRoster() {
        return coopRosterInbox.poll();
    }

    public EconSyncState.EconDeltaPacket pollEconDelta() {
        return econDeltaInbox.poll();
    }

    public FactionRelState.RelDeltaPacket pollRelDelta() {
        return relDeltaInbox.poll();
    }

    public void sendShadowCmd(ShadowCampaignState.ShadowCmd cmd) {
        if (!running.get() || joinAckRef.get() == null || cmd == null) return;
        ByteBuffer exact;
        synchronized (sendScratch) {
            sendScratch.clear();
            NetProtocol.encodeShadowCmd(sendScratch, NetProtocol.PKT_C2S_SHADOW_CMD, cmd);
            sendScratch.flip();
            exact = ByteBuffer.allocate(sendScratch.remaining());
            exact.put(sendScratch);
            exact.flip();
        }
        enqueue(controls, exact);
    }

    public void sendShadowMarketTx(ShadowMarketState.MarketTx tx) {
        if (!running.get() || joinAckRef.get() == null || tx == null) return;
        ByteBuffer exact;
        synchronized (sendScratch) {
            sendScratch.clear();
            NetProtocol.encodeShadowMarketTx(sendScratch, NetProtocol.PKT_C2S_SHADOW_MARKET_TX, tx);
            sendScratch.flip();
            exact = ByteBuffer.allocate(sendScratch.remaining());
            exact.put(sendScratch);
            exact.flip();
        }
        enqueue(controls, exact);
    }

    public void sendCoopPose(SameSaveState.CoopPoseData pose) {
        if (!running.get() || joinAckRef.get() == null || pose == null) return;
        ByteBuffer exact;
        synchronized (this) {
            if (controls.size() >= 64) return;
        }
        synchronized (sendScratch) {
            sendScratch.clear();
            NetProtocol.encodeCoopPose(sendScratch, NetProtocol.PKT_C2S_COOP_POSE, pose);
            sendScratch.flip();
            exact = ByteBuffer.allocate(sendScratch.remaining());
            exact.put(sendScratch);
            exact.flip();
        }
        enqueue(controls, exact);
    }

    public void sendCoopRoster(SameSaveState.CoopRosterData roster) {
        if (!running.get() || joinAckRef.get() == null || roster == null) return;
        ByteBuffer exact;
        synchronized (sendScratch) {
            sendScratch.clear();
            NetProtocol.encodeCoopRoster(sendScratch, NetProtocol.PKT_C2S_COOP_ROSTER, roster);
            sendScratch.flip();
            exact = ByteBuffer.allocate(sendScratch.remaining());
            exact.put(sendScratch);
            exact.flip();
        }
        enqueue(controls, exact);
    }

    public RoomState getRoom() { return room; }

    public CampaignBattleBundle getCampaignBundle(int bundleId) {
        ReceivedBundle rb = receivedCampaignBundle;
        return (rb != null && rb.id == bundleId) ? rb.bundle : null;
    }

    public void sendRoomAction(int epoch, byte action, String[] variants) {
        ByteBuffer packet = ByteBuffer.allocate(512);
        NetProtocol.encodeRoomAction(packet, epoch, action, variants);
        enqueue(controls, packet.flip());
    }

    public void sendClaimShip(int epoch, int shipId) {
        ByteBuffer packet = ByteBuffer.allocate(32);
        NetProtocol.encodeRoomAction(packet, epoch, RoomState.CLAIM_SHIP, shipId);
        enqueue(controls, packet.flip());
    }

    public void sendCampaignBundle(int epoch, int bundleId, CampaignBattleBundle bundle) throws IOException {
        byte[] raw = bundle.toCompressedBytes();
        List<byte[]> chunks = CampaignBattleBundle.splitChunks(raw, CampaignBattleBundle.DEFAULT_CHUNK_BYTES);
        short total = (short) chunks.size();
        for (short i = 0; i < chunks.size(); i++) {
            byte[] chunk = chunks.get(i);
            ByteBuffer packet = ByteBuffer.allocate(32 + chunk.length);
            NetProtocol.encodeCampaignChunk(packet, NetProtocol.PKT_C2S_CAMPAIGN_CHUNK, epoch, bundleId, i, total, chunk);
            enqueue(controls, packet.flip());
        }
    }

    public void sendCampaignSwitchShip(int epoch, int targetShipId) {
        if (!running.get() || joinAckRef.get() == null) return;
        ByteBuffer packet = ByteBuffer.allocate(32);
        NetProtocol.encodeCampaignSwitchShip(packet, epoch, targetShipId);
        enqueue(controls, packet.flip());
    }
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<NetProtocol.JoinAck> joinAckRef = new AtomicReference<NetProtocol.JoinAck>(null);
    private final AtomicReference<WorldSnapshot> latestSnapshotRef = new AtomicReference<WorldSnapshot>(null);
    private final ArrayDeque<WorldSnapshot> snapshotQueue = new ArrayDeque<>();
    private final ArrayDeque<WorldSnapshot> liveControls = new ArrayDeque<>();
    private CombatPlaybackClock playback = new CombatPlaybackClock();
    private boolean presentationAttached;
    private long lastPresentationDrainNs;
    private long receivedCombatEvents;
    private static final int BACKLOG_LIMIT = 256;

    synchronized void attachPresentation() { presentationAttached = true; }

    private synchronized boolean readPaused() {
        return presentationAttached && (snapshotQueue.size() >= BACKLOG_LIMIT || liveControls.size() >= BACKLOG_LIMIT);
    }

    synchronized long localTriggerEstimate(long sampleNs) { return playback.localTriggerEstimate(sampleNs); }

    synchronized int visibleTick() {
        NetProtocol.JoinAck ack = joinAckRef.get();
        return ack == null ? -1 : playback.visibleTick(ack.tickRate);
    }

    synchronized long receivedCombatEvents() { return receivedCombatEvents; }

    synchronized int playbackDelayMs() { return playback.targetMs(); }
    private final LinkedHashMap<Long, WorldSnapshot.ArmorDelta> armorByCell = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<String> noticeQueue = new ConcurrentLinkedQueue<String>();
    static final class CombatEvents {
        final int tick;
        final long sampleTimeNs;
        List<Integer> endedProjectiles;
        List<WorldSnapshot.ArmorDelta> armor;
        final List<WorldSnapshot.ProjSpawnEvent> projectiles = new ArrayList<>();
        final List<WorldSnapshot.DamageEvent> damage = new ArrayList<>();
        final List<WorldSnapshot.ExplosionEvent> explosions = new ArrayList<>();

        CombatEvents(WorldSnapshot snapshot) {
            endedProjectiles = snapshot.endedProjectiles;
            armor = snapshot.armorDeltas;
            tick = snapshot.tick;
            sampleTimeNs = snapshot.sampleTimeNs;
        }

        boolean isEmpty() {
            return armor.isEmpty() && endedProjectiles.isEmpty() && projectiles.isEmpty() && damage.isEmpty() && explosions.isEmpty();
        }
    }

    private final ArrayDeque<WorldSnapshot> snapshotParts = new ArrayDeque<>();
    private final ArrayDeque<CombatEvents> eventFrames = new ArrayDeque<>();
    private final ArrayDeque<ByteBuffer> controls = new ArrayDeque<>();
    private final ArrayDeque<ByteBuffer> inputs = new ArrayDeque<>();
    private boolean outboundOverflow;
    private final Set<Integer> seenProjIds = new HashSet<Integer>();
    private int lastDamageId = Integer.MIN_VALUE;
    private int lastExplosionId = Integer.MIN_VALUE;
    private int lastNoticeId = Integer.MIN_VALUE;

    private volatile int rttMs = -1;
    private volatile long lastSnapshotReceivedMs = 0L;
    private volatile long lastSnapshotReceivedNs = 0L;
    private volatile boolean pluginWatchdogArmed = false;
    private volatile long lastPluginHeartbeatMs = System.currentTimeMillis();
    private volatile String lastError = null;
    private volatile long rejectedUntilMs = 0L;
    private volatile boolean joinRejected = false;
    private volatile Selector activeSelector = null;
    private Thread ioThread;
    private boolean stopped;
    private boolean started;

    public MpClientNetwork(MpClientConfig config) {
        this(config, 0L);
    }

    MpClientNetwork(MpClientConfig config, long resumeToken) {
        this.config = config;
        this.resumeToken = resumeToken;
    }

    long resumeToken() { return resumeToken; }

    public synchronized void start() {
        if (stopped || ioThread != null) return;
        started = true;
        joinRejected = false;
        running.set(true);
        ioThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runLoop();
            }
        }, "ss-mp-client-net");
        ioThread.setDaemon(true);
        ioThread.start();
    }

    public void stop() {
        Thread worker;
        synchronized (this) {
            stopped = true;
            running.set(false);
            worker = ioThread;
        }
        wakeupIo();
        if (worker != null && worker != Thread.currentThread()) {
            try {
                worker.join(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (worker.isAlive()) worker.interrupt();
        }
    }

    public synchronized void notifyPluginAlive() {
        lastPluginHeartbeatMs = System.currentTimeMillis();
        pluginWatchdogArmed = true;
        if (started && !stopped && ioThread == null) start();
    }

    private void wakeupIo() {
        Selector sel = activeSelector;
        if (sel != null) {
            try { sel.wakeup(); } catch (Throwable ignored) {}
        }
    }

    public void sendInput(PlayerInputFrame frame) {
        if (!running.get() || joinAckRef.get() == null) return;
        ByteBuffer buf = ByteBuffer.allocate(80 + 17 * frame.firePresses.size());
        NetProtocol.encodeInput(buf, frame);
        buf.flip();
        enqueue(inputs, buf);
    }

    private int tacticalCount;

    public void sendTacticalSync(int battleEpoch, TacticalState state) {
        submitTacticalSync(battleEpoch, state);
    }

    public synchronized int submitTacticalSync(int battleEpoch, TacticalState state) {
        NetProtocol.JoinAck ack = joinAckRef.get();
        if (!running.get() || state == null || ack == null || ack.battleEpoch != battleEpoch) return 0;
        int size = state.wireBytes();
        if (size > TacticalState.MAX_BYTES) throw new IllegalArgumentException("Tactical state too large");
        ByteBuffer buf = ByteBuffer.allocate(8 + size);
        NetProtocol.encodeTacticalPacket(buf, battleEpoch, state, false);
        buf.flip();
        enqueue(controls, buf);
        return ++tacticalCount;
    }

    public void sendResetRequest() {
        NetProtocol.JoinAck joined = joinAckRef.get();
        if (!running.get() || joined == null) return;
        ByteBuffer buf = ByteBuffer.allocate(16);
        NetProtocol.encodeSimple(buf, NetProtocol.PKT_C2S_RESET_REQ);
        buf.putInt(joined.battleEpoch);
        buf.flip();
        enqueue(controls, buf);
    }

    public NetProtocol.JoinAck getJoinAck() {
        return joinAckRef.get();
    }

    public WorldSnapshot getLatestSnapshot() {
        return latestSnapshotRef.get();
    }

    public long getLastSnapshotReceivedNs() {
        return lastSnapshotReceivedNs;
    }

    public long getLastSnapshotReceivedMs() {
        return lastSnapshotReceivedMs;
    }

    public synchronized List<WorldSnapshot> drainSnapshots() {
        for (CombatEvents frame : eventFrames) {
            frame.endedProjectiles = java.util.Collections.emptyList();
            frame.armor = java.util.Collections.emptyList();
        }
        discardEmptyEventFrames();
        return takeSnapshots();
    }

    private List<WorldSnapshot> takeSnapshots() {
        List<WorldSnapshot> out = new ArrayList<WorldSnapshot>();
        WorldSnapshot s;
        while ((s = snapshotQueue.poll()) != null) {
            out.add(s);
        }
        return out;
    }

    private void discardEmptyEventFrames() {
        java.util.Iterator<CombatEvents> it = eventFrames.iterator();
        while (it.hasNext()) if (it.next().isEmpty()) it.remove();
    }

    public synchronized List<WorldSnapshot.ProjSpawnEvent> drainProjEvents() {
        List<WorldSnapshot.ProjSpawnEvent> result = new ArrayList<>();
        for (CombatEvents frame : eventFrames) {
            result.addAll(frame.projectiles);
            frame.projectiles.clear();
            frame.endedProjectiles = java.util.Collections.emptyList();
        }
        discardEmptyEventFrames();
        return result;
    }

    public synchronized List<WorldSnapshot.ArmorDelta> drainArmorDeltas() {
        List<WorldSnapshot.ArmorDelta> result = new ArrayList<>(armorByCell.values());
        armorByCell.clear();
        for (CombatEvents frame : eventFrames) frame.armor = java.util.Collections.emptyList();
        discardEmptyEventFrames();
        return result;
    }

    public synchronized List<WorldSnapshot.DamageEvent> drainDamageEvents() {
        List<WorldSnapshot.DamageEvent> result = new ArrayList<>();
        for (CombatEvents frame : eventFrames) {
            result.addAll(frame.damage);
            frame.damage.clear();
        }
        discardEmptyEventFrames();
        return result;
    }

    public synchronized List<WorldSnapshot.ExplosionEvent> drainExplosionEvents() {
        List<WorldSnapshot.ExplosionEvent> result = new ArrayList<>();
        for (CombatEvents frame : eventFrames) {
            result.addAll(frame.explosions);
            frame.explosions.clear();
        }
        discardEmptyEventFrames();
        return result;
    }

    public List<String> drainNotices() {
        List<String> out = new ArrayList<String>();
        String msg;
        while ((msg = noticeQueue.poll()) != null) {
            out.add(msg);
        }
        return out;
    }

    static final class BattleUpdate {
        final NetProtocol.JoinAck join;
        final WorldSnapshot latest;
        final List<WorldSnapshot> snapshots;
        final List<WorldSnapshot> live;
        final long renderNs;
        final List<CombatEvents> events;
        final List<String> notices;

        BattleUpdate(MpClientNetwork network) {
            join = network.getJoinAck();
            latest = network.getLatestSnapshot();
            long now = System.nanoTime();
            long elapsed = network.lastPresentationDrainNs == 0 ? 0 : now - network.lastPresentationDrainNs;
            network.lastPresentationDrainNs = now;
            int budget = join == null ? 12 : (int) Math.max(12, Math.min(BACKLOG_LIMIT,
                    Math.ceil(Math.max(0L, elapsed) * 1e-9 * join.tickRate * 1.25)));
            boolean resume = network.readPaused();
            live = new ArrayList<>();
            while (live.size() < Math.max(48, budget) && !network.liveControls.isEmpty()) live.add(network.liveControls.removeFirst());
            events = new ArrayList<>();
            if (network.presentationAttached && join != null) {
                long period = 1_000_000_000L / join.snapshotRate;
                long cursor = network.playback.nextCursor(now, period);
                snapshots = new ArrayList<>();
                while (snapshots.size() < budget && !network.snapshotQueue.isEmpty()
                        && network.snapshotQueue.peek().sampleTimeNs <= cursor + period * 2) {
                    snapshots.add(network.snapshotQueue.remove());
                }
                WorldSnapshot next = network.snapshotQueue.peek();
                renderNs = network.playback.commit(cursor, now, next == null ? Long.MAX_VALUE : next.sampleTimeNs - 1);
                while (!network.eventFrames.isEmpty() && (next == null || network.eventFrames.peek().tick < next.tick)) {
                    events.add(network.eventFrames.remove());
                }
                if (resume && !network.readPaused()) network.wakeupIo();
            } else {
                renderNs = 0;
                snapshots = network.takeSnapshots();
                events.addAll(network.eventFrames);
                network.eventFrames.clear();
            }
            network.armorByCell.clear();
            notices = network.drainNotices();
        }
    }

    synchronized void drainBattleUpdateIfWaiting() {
        NetProtocol.JoinAck ack = joinAckRef.get();
        if (ack == null || ack.roster.ships.isEmpty()) {
            snapshotQueue.clear();
            liveControls.clear();
            eventFrames.clear();
            noticeQueue.clear();
        }
    }

    synchronized BattleUpdate drainBattleUpdate() {
        return new BattleUpdate(this);
    }

    public int getRttMs() { return rttMs; }
    public String getLastError() { return lastError; }

    public boolean isConnected() {
        long limit = (!presentationAttached || room == null || room.phase != RoomState.IN_BATTLE) ? 60000L : 5000L;
        return joinAckRef.get() != null && (System.currentTimeMillis() - lastSnapshotReceivedMs < limit || lastSnapshotReceivedMs == 0L);
    }

    private static <T> void offerBounded(ConcurrentLinkedQueue<T> q, T item, int max) {
        while (q.size() >= max) {
            if (q.poll() == null) break;
        }
        q.add(item);
    }

    private synchronized void enqueue(ArrayDeque<ByteBuffer> queue, ByteBuffer packet) {
        if (!running.get() || joinAckRef.get() == null) return;
        int limit = (queue == controls) ? 512 : 128;
        if (queue.size() >= limit) outboundOverflow = true;
        else queue.addLast(packet);
        wakeupIo();
    }

    private synchronized void drainOutbound(TcpFrameQueue frames) throws IOException {
        if (outboundOverflow) throw new IOException("Outbound backlog exceeded");
        while (!controls.isEmpty()) frames.add(controls.removeFirst());
        while (!inputs.isEmpty()) frames.add(inputs.removeFirst());
    }

    private void clearReceived() {
        tacticalCount = 0;
        room = null;
        latestSnapshotRef.set(null);
        playback = new CombatPlaybackClock();
        lastPresentationDrainNs = 0L;
        receivedCombatEvents = 0;
        if (rttMs >= 0) playback.recordRtt(rttMs);
        liveControls.clear();
        snapshotQueue.clear();
        eventFrames.clear();
        snapshotParts.clear();
        armorByCell.clear();
        noticeQueue.clear();
        seenProjIds.clear();
        lastDamageId = Integer.MIN_VALUE;
        lastExplosionId = Integer.MIN_VALUE;
        lastNoticeId = Integer.MIN_VALUE;
    }

    private synchronized void clearConnection() {
        joinAckRef.set(null);
        campaignAssembler.reset();
        receivedCampaignBundle = null;
        controls.clear();
        inputs.clear();
        outboundOverflow = false;
        clearReceived();
        shadowSystemInbox.clear();
        latestShadowTick.set(null);
        shadowCmdInbox.clear();
        coopRosterInbox.clear();
        econDeltaInbox.clear();
        relDeltaInbox.clear();
        lastSnapshotReceivedMs = 0;
        lastSnapshotReceivedNs = 0;
        rttMs = -1;
    }

    public boolean isJoinRejected() {
        return joinRejected;
    }

    private void runLoop() {
        try (Selector selector = Selector.open()) {
            activeSelector = selector;
            while (running.get() && !joinRejected) {
                if (watchdogExpired(System.currentTimeMillis())) break;
                try (SocketChannel channel = SocketChannel.open()) {
                    runConnection(channel, selector);
                } catch (IOException | RuntimeException e) {
                    lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                } finally {
                    clearConnection();
                }
                if (running.get() && !joinRejected) {
                    long waitMs = Math.max(500L, rejectedUntilMs - System.currentTimeMillis());
                    if (waitMs > 3000L) waitMs = 3000L;
                    selector.selectNow();
                    selector.select(waitMs);
                    selector.selectedKeys().clear();
                }
            }
        } catch (IOException e) {
            lastError = e.getMessage();
        } finally {
            synchronized (this) {
                activeSelector = null;
                running.set(false);
                clearConnection();
                ioThread = null;
            }
        }
    }

    private volatile long deploymentDeadlineMs;

    void beginDeployment() { deploymentDeadlineMs = System.currentTimeMillis() + 60_000L; }

    void endDeployment() {
        notifyPluginAlive();
        deploymentDeadlineMs = 0L;
    }

    private boolean watchdogExpired(long now) {
        return pluginWatchdogArmed && now > deploymentDeadlineMs && now - lastPluginHeartbeatMs > 15_000L;
    }

    private void runConnection(SocketChannel channel, Selector selector) throws IOException {
        channel.configureBlocking(false);
        channel.setOption(StandardSocketOptions.TCP_NODELAY, Boolean.TRUE);
        channel.setOption(StandardSocketOptions.SO_KEEPALIVE, Boolean.TRUE);
        channel.connect(new InetSocketAddress(config.serverHost, config.serverPort));
        SelectionKey key = channel.register(selector, SelectionKey.OP_CONNECT);
        long started = System.currentTimeMillis();
        while (!channel.finishConnect()) {
            if (!running.get() || watchdogExpired(System.currentTimeMillis())) {
                return;
            }
            if (System.currentTimeMillis() - started > 5000L) throw new IOException("Connect timed out");
            selector.select(50L);
            selector.selectedKeys().clear();
        }

        boolean local = config.serverCertificateSha256.isBlank() && ((InetSocketAddress) channel.getRemoteAddress()).getAddress().isLoopbackAddress()
                && (config.serverHost.equalsIgnoreCase("localhost") || config.serverHost.matches("[0-9.]+") || config.serverHost.indexOf(':') >= 0);
        ssmp.protocol.TlsChannel tls = local ? null : new ssmp.protocol.TlsChannel(channel,
                ServerTrust.engine(config.serverHost, config.serverPort, config.serverCertificateSha256));
        java.nio.channels.ByteChannel transport = tls == null ? channel : tls;
        TcpFrameQueue frames = new TcpFrameQueue();
        ByteBuffer control = ByteBuffer.allocate(512);
        ByteBuffer readBuf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE + 2);
        NetProtocol.encodeJoinReq(control, config.playerName, resumeToken, config.accessToken);
        frames.add(control.flip());
        long lastPing = started;
        long lastBackpressureMs = started;
        while (running.get()) {
            long now = System.currentTimeMillis();
            if (watchdogExpired(now)) {
                break;
            }
            long serverTimeout = joinAckRef.get() == null
                    ? 10000L
                    : ((!presentationAttached || room == null || room.phase != RoomState.IN_BATTLE) ? 60000L : 5000L);
            boolean pausedRead = readPaused();
            if (pausedRead) lastBackpressureMs = now;
            if (now - Math.max(lastBackpressureMs, lastSnapshotReceivedMs) > serverTimeout) throw new IOException("Server timed out");
            if (joinAckRef.get() != null && now - lastPing >= 1000L) {
                control.clear();
                NetProtocol.encodePingPong(control, NetProtocol.PKT_C2S_PING, System.nanoTime());
                frames.add(control.flip());
                lastPing = now;
            }
            drainOutbound(frames);
            if (tls != null) tls.pump();
            frames.flush(transport);
            int read = pausedRead ? 0 : transport.read(readBuf);
            if (read < 0) return;
            if (read > 0) {
                readBuf.flip();
                while (readBuf.remaining() >= 2) {
                    int len = readBuf.getShort(readBuf.position()) & 0xffff;
                    if (len < 4 || len > NetProtocol.MAX_PACKET_SIZE) throw new IOException("Invalid frame size");
                    if (readBuf.remaining() < len + 2) break;
                    readBuf.position(readBuf.position() + 2);
                    ByteBuffer payload = readBuf.slice();
                    payload.limit(len);
                    readBuf.position(readBuf.position() + len);
                    handleIncoming(payload, now, System.nanoTime());
                }
                readBuf.compact();
            }
            key.interestOps((readPaused() ? 0 : SelectionKey.OP_READ) | ((!frames.isEmpty() && (tls == null || tls.readyToWrite())) || (tls != null && tls.wantsWrite()) ? SelectionKey.OP_WRITE : 0));
            if (!pausedRead && tls != null && tls.bufferedInput()) continue;
            selector.select(25L);
            selector.selectedKeys().clear();
        }

        drainOutbound(frames);
        control.clear();
        NetProtocol.encodeSimple(control, NetProtocol.PKT_C2S_DISCONNECT);
        frames.add(control.flip());
        long deadline = System.nanoTime() + 100_000_000L;
        key.interestOps(SelectionKey.OP_WRITE);
        do {
            if (tls != null) tls.pump();
            frames.flush(transport);
            if (frames.isEmpty() && (tls == null || !tls.wantsWrite())) break;
            selector.select(5L);
            selector.selectedKeys().clear();
        } while (System.nanoTime() < deadline);
    }

    private static boolean carriesLocalUpdate(WorldSnapshot snap) {
        if (!snap.animationOnly) return true;
        if (snap.controlledShipId <= 0) return false;
        for (WorldSnapshot.ShipState state : snap.ships) {
            if (state.shipId == snap.controlledShipId) return true;
        }
        for (WorldSnapshot.MissileState missile : snap.missiles) {
            if (missile.sourceShipId == snap.controlledShipId && (missile.flags & WorldSnapshot.MISSILE_LAUNCHED) != 0) return true;
        }
        return false;
    }

    private synchronized void handleIncoming(ByteBuffer buf, long nowMs, long nowNs) {
        byte pktType = NetProtocol.readHeader(buf);
        if (pktType < 0) throw new IllegalArgumentException("Invalid server header");
        switch (pktType) {
            case NetProtocol.PKT_S2C_JOIN_ACK: {
                NetProtocol.JoinAck ack = NetProtocol.decodeJoinAck(buf);
                resumeToken = ack.resumeToken;
                ReceivedBundle rb = receivedCampaignBundle;
                if (ack.campaignMode && rb != null && rb.id == ack.campaignBundleId) {
                    ack.roster.campaignBundle = rb.bundle;
                }
                NetProtocol.JoinAck previous = joinAckRef.get();
                if (previous == null || previous.battleEpoch != ack.battleEpoch || previous.teamId != ack.teamId) {
                    clearReceived();
                    joinAckRef.set(ack);
                }
                lastSnapshotReceivedMs = nowMs;
                lastError = null;
                break;
            }
            case NetProtocol.PKT_S2C_ROOM: {
                RoomState state = NetProtocol.decodeRoom(buf);
                NetProtocol.JoinAck ack = joinAckRef.get();
                if (ack != null && state.epoch == ack.battleEpoch) room = state;
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_CAMPAIGN_CHUNK: {
                NetProtocol.CampaignChunk chunk = NetProtocol.decodeCampaignChunk(buf);
                try {
                    byte[] raw = campaignAssembler.offer(chunk.epoch, chunk.bundleId, chunk.partIndex, chunk.totalParts, chunk.data);
                    if (raw != null) {
                        CampaignBattleBundle bundle = CampaignBattleBundle.fromCompressedBytes(raw);
                        receivedCampaignBundle = new ReceivedBundle(chunk.bundleId, bundle);
                        NetProtocol.JoinAck ack = joinAckRef.get();
                        if (ack != null && ack.campaignMode && ack.campaignBundleId == chunk.bundleId) {
                            ack.roster.campaignBundle = bundle;
                        }
                    }
                } catch (IOException ex) {
                    throw new IllegalArgumentException("Invalid campaign bundle", ex);
                }
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_SNAPSHOT: {
                WorldSnapshot snap = NetProtocol.decodeSnapshot(buf);
                NetProtocol.JoinAck joined = joinAckRef.get();
                if (joined == null || joined.battleEpoch != snap.battleEpoch) throw new IllegalArgumentException("Snapshot outside battle");
                if (!snapshotParts.isEmpty() && snapshotParts.getFirst().tick != snap.tick) {
                    throw new IllegalArgumentException("Incomplete snapshot");
                }
                if (snap.moreParts) {
                    if (snapshotParts.size() >= 128) throw new IllegalArgumentException("Too many snapshot parts");
                    snapshotParts.addLast(snap);
                    break;
                }
                while (!snapshotParts.isEmpty()) {
                    WorldSnapshot part = snapshotParts.removeLast();
                    snap.projSpawns.addAll(0, part.projSpawns);
                    snap.projectilePoses.addAll(0, part.projectilePoses);
                    snap.endedProjectiles.addAll(0, part.endedProjectiles);
                    snap.missiles.addAll(0, part.missiles);
                    snap.ships.addAll(0, part.ships);
                    snap.armorDeltas.addAll(0, part.armorDeltas);
                    snap.damageEvents.addAll(0, part.damageEvents);
                    snap.explosions.addAll(0, part.explosions);
                }
                if (!playback.accept(snap.tick, joined.tickRate, nowNs)) break;
                snap.sampleTimeNs = playback.latestSample();
                CombatEvents events = new CombatEvents(snap);
                lastSnapshotReceivedMs = nowMs;
                lastSnapshotReceivedNs = nowNs;
                receivedCombatEvents += snap.combatEventCount();
                if (!snap.animationOnly) latestSnapshotRef.set(snap);
                if (presentationAttached && carriesLocalUpdate(snap)) liveControls.addLast(snap);
                if (!presentationAttached && snapshotQueue.size() >= 16) {
                    snapshotQueue.poll();
                }
                snapshotQueue.add(snap);
                for (int i = 0; i < snap.projSpawns.size(); i++) {
                    WorldSnapshot.ProjSpawnEvent pe = snap.projSpawns.get(i);
                    if (seenProjIds.add(pe.projId)) {
                        events.projectiles.add(pe);
                    }
                }
                for (int id : snap.endedProjectiles) seenProjIds.remove(id);
                for (int i = 0; !presentationAttached && i < snap.armorDeltas.size(); i++) {
                    WorldSnapshot.ArmorDelta cell = snap.armorDeltas.get(i);
                    long key = ((long) cell.shipId << 16) | ((cell.cellX & 0xff) << 8) | (cell.cellY & 0xff);
                    armorByCell.put(key, cell);
                }
                for (int i = 0; i < snap.damageEvents.size(); i++) {
                    WorldSnapshot.DamageEvent de = snap.damageEvents.get(i);
                    if (de.eventId > lastDamageId) {
                        lastDamageId = de.eventId;
                        events.damage.add(de);
                    }
                }
                for (int i = 0; i < snap.explosions.size(); i++) {
                    WorldSnapshot.ExplosionEvent ee = snap.explosions.get(i);
                    if (ee.eventId > lastExplosionId) {
                        lastExplosionId = ee.eventId;
                        events.explosions.add(ee);
                    }
                }
                if (!events.isEmpty()) {
                    if (eventFrames.size() >= 4096) throw new IllegalStateException("Combat event backlog exceeded");
                    eventFrames.addLast(events);
                }
                for (int i = 0; i < snap.notices.size(); i++) {
                    WorldSnapshot.NoticeEvent ne = snap.notices.get(i);
                    if (ne.eventId > lastNoticeId) {
                        lastNoticeId = ne.eventId;
                        noticeQueue.add(ne.text);
                    }
                }
                break;
            }
            case NetProtocol.PKT_S2C_PONG: {
                long sentNs = NetProtocol.decodePingPong(buf);
                long diffMs = (System.nanoTime() - sentNs) / 1_000_000L;
                if (diffMs >= 0 && diffMs < 10000) {
                    rttMs = (int) diffMs;
                    playback.recordRtt(rttMs);
                }
                if (!presentationAttached || room == null || room.phase != RoomState.IN_BATTLE) {
                    lastSnapshotReceivedMs = nowMs;
                }
                break;
            }
            case NetProtocol.PKT_S2C_SHADOW_SYSTEM: {
                ShadowCampaignState.ShadowSystemData sysData = NetProtocol.decodeShadowSystem(buf);
                offerBounded(shadowSystemInbox, sysData, 64);
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_SHADOW_TICK: {
                ShadowCampaignState.ShadowTickData tickData = NetProtocol.decodeShadowTick(buf);
                latestShadowTick.set(tickData);
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_SHADOW_CMD: {
                ShadowCampaignState.ShadowCmd cmd = NetProtocol.decodeShadowCmd(buf);
                offerBounded(shadowCmdInbox, cmd, 512);
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_COOP_ROSTER: {
                SameSaveState.CoopRosterData roster = NetProtocol.decodeCoopRoster(buf);
                offerBounded(coopRosterInbox, roster, 64);
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_ECON_DELTA: {
                EconSyncState.EconDeltaPacket delta = NetProtocol.decodeEconDelta(buf);
                offerBounded(econDeltaInbox, delta, 64);
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_REL_DELTA: {
                FactionRelState.RelDeltaPacket delta = NetProtocol.decodeRelDelta(buf);
                offerBounded(relDeltaInbox, delta, 64);
                lastSnapshotReceivedMs = nowMs;
                break;
            }
            case NetProtocol.PKT_S2C_JOIN_REJECT: {
                String reason = NetProtocol.decodeJoinReject(buf);
                if (reason == null || reason.isEmpty()) reason = "服务端拒绝连接";
                lastError = reason;
                joinRejected = true;
                rejectedUntilMs = System.currentTimeMillis() + 3000L;
                throw new IllegalStateException(reason);
            }
            default:
                break;
        }
    }
}

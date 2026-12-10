import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.EconSyncState;
import ssmp.protocol.FactionRelState;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.RoomState;
import ssmp.protocol.SameSaveState;
import ssmp.protocol.SaveTransferState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;
import ssmp.protocol.TcpFrameQueue;
import ssmp.sync.SaveSyncCli;

public final class SameSavePhase1Test {
    private static void await(String stage, BooleanSupplier cond) throws InterruptedException {
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Timed out at: " + stage);
            Thread.sleep(15L);
        }
    }

    private static void testCodecs() {
        ByteBuffer buf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);

        byte[] sampleData = new byte[12345];
        for (int i = 0; i < sampleData.length; i++) {
            sampleData[i] = (byte) (i * 31 + 7);
        }

        byte[] kinds = new byte[] {
                SaveTransferState.KIND_DOWNLOAD_REQ,
                SaveTransferState.KIND_DOWNLOAD_META,
                SaveTransferState.KIND_DOWNLOAD_CHUNK_REQ,
                SaveTransferState.KIND_DOWNLOAD_CHUNK,
                SaveTransferState.KIND_QUERY_INFO
        };
        for (byte k : kinds) {
            SaveTransferState.SaveSyncMsg m = new SaveTransferState.SaveSyncMsg();
            m.kind = k;
            m.status = SaveTransferState.STATUS_OK;
            m.saveId = 4242;
            m.totalBytes = 987654;
            m.chunkIndex = 3;
            m.totalChunks = 31;
            m.fingerprint = "0123456789abcdef0123456789abcdef";
            m.seedString = "MN-1234567890";
            m.hostName = "Selena";
            m.message = "ok";
            if (k == SaveTransferState.KIND_DOWNLOAD_CHUNK) {
                m.data = sampleData;
            }
            buf.clear();
            NetProtocol.encodeSaveSync(buf, NetProtocol.PKT_C2S_SAVE_SYNC, m);
            buf.flip();
            if (NetProtocol.readHeader(buf) != NetProtocol.PKT_C2S_SAVE_SYNC) {
                throw new AssertionError("Bad SaveSync header");
            }
            SaveTransferState.SaveSyncMsg dec = NetProtocol.decodeSaveSync(buf);
            if (dec.kind != k || dec.saveId != 4242 || dec.totalBytes != 987654
                    || !"MN-1234567890".equals(dec.seedString) || !"Selena".equals(dec.hostName)) {
                throw new AssertionError("SaveSync codec mismatch for kind " + k);
            }
            if (k == SaveTransferState.KIND_DOWNLOAD_CHUNK
                    && (dec.data == null || dec.data.length != sampleData.length || dec.data[100] != sampleData[100])) {
                throw new AssertionError("SaveSync chunk data mismatch");
            }
        }

        SameSaveState.CoopPoseData pose = new SameSaveState.CoopPoseData();
        pose.fromPlayerId = 5;
        pose.fromPlayerName = "Iris";
        pose.locationId = "hyperspace";
        pose.hyperspace = true;
        pose.x = 1234.5f;
        pose.y = -987.25f;
        pose.vx = 180f;
        pose.vy = -60f;
        pose.facing = 142.5f;
        pose.abilityFlags = ShadowCampaignState.ABILITY_SUSTAINED_BURN | ShadowCampaignState.ABILITY_TRANSPONDER;
        pose.moving = true;

        buf.clear();
        NetProtocol.encodeCoopPose(buf, NetProtocol.PKT_C2S_COOP_POSE, pose);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_C2S_COOP_POSE) {
            throw new AssertionError("Bad CoopPose header");
        }
        SameSaveState.CoopPoseData decPose = NetProtocol.decodeCoopPose(buf);
        if (decPose.fromPlayerId != 5 || !decPose.hyperspace || !"Iris".equals(decPose.fromPlayerName)
                || Math.abs(decPose.x - 1234.5f) > 0.01f || !decPose.moving) {
            throw new AssertionError("CoopPose codec mismatch");
        }

        SameSaveState.CoopRosterData roster = new SameSaveState.CoopRosterData();
        roster.targetPlayerId = 9;
        roster.rosterVersion = 4;
        roster.hasTaskForce = true;
        roster.forceTeleport = true;
        roster.locationId = "corvus";
        roster.hyperspace = false;
        roster.x = -320f;
        roster.y = 480f;
        roster.credits = 250000f;
        roster.supplies = 350f;
        roster.fuel = 220f;
        roster.crew = 140;
        roster.bundleBytes = new byte[] { 1, 2, 3, 4, 5, 6, 7 };

        buf.clear();
        NetProtocol.encodeCoopRoster(buf, NetProtocol.PKT_S2C_COOP_ROSTER, roster);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_COOP_ROSTER) {
            throw new AssertionError("Bad CoopRoster header");
        }
        SameSaveState.CoopRosterData decRoster = NetProtocol.decodeCoopRoster(buf);
        if (decRoster.targetPlayerId != 9 || decRoster.rosterVersion != 4 || !decRoster.hasTaskForce
                || !decRoster.forceTeleport || !"corvus".equals(decRoster.locationId)
                || decRoster.crew != 140 || decRoster.bundleBytes.length != 7) {
            throw new AssertionError("CoopRoster codec mismatch");
        }

        ShadowMarketState.MarketTx ntx = new ShadowMarketState.MarketTx();
        ntx.fromPlayerId = 3;
        ntx.fromPlayerName = "Iris";
        ntx.locationSeq = 7;
        ntx.entityId = "jangala";
        ntx.submarketId = "open_market";
        ntx.txType = ShadowMarketState.TX_NATIVE_SYNC;
        ShadowMarketState.ItemEntry metaItem = new ShadowMarketState.ItemEntry();
        metaItem.kind = ShadowMarketState.ITEM_COMMODITY;
        metaItem.itemId = "__meta__";
        metaItem.quantity = -4250f;
        metaItem.buyPrice = 120f;
        metaItem.sellPrice = 240f;
        metaItem.specialParam = "95";
        ntx.items.add(metaItem);
        ShadowMarketState.ItemEntry boughtItem = new ShadowMarketState.ItemEntry();
        boughtItem.kind = ShadowMarketState.ITEM_COMMODITY;
        boughtItem.itemId = "supplies";
        boughtItem.quantity = 30f;
        boughtItem.buyPrice = 1f;
        ntx.items.add(boughtItem);

        buf.clear();
        NetProtocol.encodeShadowMarketTx(buf, NetProtocol.PKT_C2S_SHADOW_MARKET_TX, ntx);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_C2S_SHADOW_MARKET_TX) {
            throw new AssertionError("Bad MarketTx header");
        }
        ShadowMarketState.MarketTx decTx = NetProtocol.decodeShadowMarketTx(buf);
        if (decTx.txType != ShadowMarketState.TX_NATIVE_SYNC || !"jangala".equals(decTx.entityId)
                || !"open_market".equals(decTx.submarketId) || decTx.items.size() != 2
                || !"__meta__".equals(decTx.items.get(0).itemId)
                || Math.abs(decTx.items.get(0).quantity + 4250f) > 0.01f
                || !"95".equals(decTx.items.get(0).specialParam)) {
            throw new AssertionError("TX_NATIVE_SYNC codec mismatch");
        }

        ShadowCampaignState.ShadowTickData negTick = new ShadowCampaignState.ShadowTickData();
        negTick.targetPlayerId = 4;
        negTick.locationSeq = 9;
        negTick.clockPaused = false;
        negTick.hasTaskForce = true;
        negTick.dateText = "c206.3.14";
        negTick.credits = 18500f;
        negTick.tfStatusText = "航行中";
        negTick.clockTimestamp = -55_666_579_200_000L;
        negTick.clockFastForward = true;
        buf.clear();
        NetProtocol.encodeShadowTick(buf, NetProtocol.PKT_S2C_SHADOW_TICK, negTick);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_SHADOW_TICK) {
            throw new AssertionError("Bad ShadowTick header");
        }
        ShadowCampaignState.ShadowTickData decNegTick = NetProtocol.decodeShadowTick(buf);
        if (decNegTick.clockTimestamp != -55_666_579_200_000L || !decNegTick.clockFastForward) {
            throw new AssertionError("ShadowTick negative timestamp/fast-forward codec mismatch: ts="
                    + decNegTick.clockTimestamp + " ff=" + decNegTick.clockFastForward);
        }

        ShadowCampaignState.ShadowTickData legacyTick = new ShadowCampaignState.ShadowTickData();
        legacyTick.targetPlayerId = 4;
        legacyTick.locationSeq = 9;
        legacyTick.clockPaused = true;
        legacyTick.dateText = "c206.3.14";
        buf.clear();
        NetProtocol.encodeShadowTick(buf, NetProtocol.PKT_S2C_SHADOW_TICK, legacyTick);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_SHADOW_TICK) {
            throw new AssertionError("Bad legacy ShadowTick header");
        }
        ShadowCampaignState.ShadowTickData decLegacyTick = NetProtocol.decodeShadowTick(buf);
        if (decLegacyTick.clockTimestamp != 0L || decLegacyTick.clockFastForward || !decLegacyTick.clockPaused) {
            throw new AssertionError("ShadowTick zero-timestamp backward compat mismatch");
        }

        ShadowCampaignState.ShadowSystemData orbitSys = new ShadowCampaignState.ShadowSystemData();
        orbitSys.targetPlayerId = 4;
        orbitSys.locationSeq = 9;
        orbitSys.hyperspace = false;
        orbitSys.locationId = "corvus";
        orbitSys.locationName = "Corvus";
        ShadowCampaignState.BodyEntry planet = new ShadowCampaignState.BodyEntry();
        planet.id = "jangala";
        planet.x = 3210.5f;
        planet.y = -1840.25f;
        planet.radius = 4500f;
        planet.angle = 137.75f;
        orbitSys.bodies.add(planet);
        buf.clear();
        NetProtocol.encodeShadowSystem(buf, NetProtocol.PKT_S2C_SHADOW_SYSTEM, orbitSys);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_SHADOW_SYSTEM) {
            throw new AssertionError("Bad ShadowSystem orbit header");
        }
        ShadowCampaignState.ShadowSystemData decOrbitSys = NetProtocol.decodeShadowSystem(buf);
        if (decOrbitSys.bodies.size() != 1 || !"jangala".equals(decOrbitSys.bodies.get(0).id)
                || Math.abs(decOrbitSys.bodies.get(0).angle - 137.75f) > 0.001f
                || Math.abs(decOrbitSys.bodies.get(0).radius - 4500f) > 0.001f) {
            throw new AssertionError("ShadowSystem orbit BodyEntry codec mismatch");
        }

        EconSyncState.EconDeltaPacket econOut = new EconSyncState.EconDeltaPacket();
        econOut.targetPlayerId = 5;
        econOut.seq = 17;
        econOut.fullSync = true;
        EconSyncState.MarketDelta md = new EconSyncState.MarketDelta();
        md.marketId = "jangala";
        EconSyncState.CommodityStock cs = new EconSyncState.CommodityStock();
        cs.commodityId = "supplies";
        cs.stockpile = 2468.5f;
        md.commodities.add(cs);
        econOut.markets.add(md);
        buf.clear();
        NetProtocol.encodeEconDelta(buf, NetProtocol.PKT_S2C_ECON_DELTA, econOut);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_ECON_DELTA) {
            throw new AssertionError("Bad EconDelta header");
        }
        EconSyncState.EconDeltaPacket econDec = NetProtocol.decodeEconDelta(buf);
        if (econDec.seq != 17 || !econDec.fullSync || econDec.markets.size() != 1
                || !"jangala".equals(econDec.markets.get(0).marketId)
                || Math.abs(econDec.markets.get(0).commodities.get(0).stockpile - 2468.5f) > 0.01f) {
            throw new AssertionError("EconDelta codec mismatch");
        }

        buf.clear();
        NetProtocol.encodeJoinReq(buf, "PilotA", 123L, "iris-pass");
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_C2S_JOIN_REQ) throw new AssertionError("Bad JoinReq header");
        NetProtocol.JoinReq jrWithToken = NetProtocol.decodeJoinReq(buf);
        if (!"PilotA".equals(jrWithToken.playerName) || jrWithToken.resumeToken != 123L
                || !"iris-pass".equals(jrWithToken.accessToken)) {
            throw new AssertionError("JoinReq with accessToken mismatch");
        }

        buf.clear();
        NetProtocol.encodeJoinReq(buf, "PilotB", 456L);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_C2S_JOIN_REQ) throw new AssertionError("Bad JoinReq3 header");
        NetProtocol.JoinReq jrNoToken = NetProtocol.decodeJoinReq(buf);
        if (!"PilotB".equals(jrNoToken.playerName) || !jrNoToken.accessToken.isEmpty()) {
            throw new AssertionError("JoinReq without accessToken mismatch");
        }

        buf.clear();
        NetProtocol.encodeJoinReject(buf, "房间口令错误，连接被拒绝");
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_JOIN_REJECT) throw new AssertionError("Bad JoinReject header");
        String rej = NetProtocol.decodeJoinReject(buf);
        if (!rej.contains("口令")) {
            throw new AssertionError("JoinReject codec mismatch: " + rej);
        }

        FactionRelState.RelDeltaPacket relOut = new FactionRelState.RelDeltaPacket();
        relOut.targetPlayerId = 3;
        relOut.seq = 22;
        relOut.fullSync = true;
        FactionRelState.RelEntry re1 = new FactionRelState.RelEntry();
        re1.factionA = "hegemony";
        re1.factionB = "player";
        re1.value = 0.65f;
        relOut.entries.add(re1);
        buf.clear();
        NetProtocol.encodeRelDelta(buf, NetProtocol.PKT_S2C_REL_DELTA, relOut);
        buf.flip();
        if (NetProtocol.readHeader(buf) != NetProtocol.PKT_S2C_REL_DELTA) throw new AssertionError("Bad RelDelta header");
        FactionRelState.RelDeltaPacket relDec = NetProtocol.decodeRelDelta(buf);
        if (relDec.seq != 22 || !relDec.fullSync || relDec.entries.size() != 1
                || !"hegemony".equals(relDec.entries.get(0).factionA)
                || Math.abs(relDec.entries.get(0).value - 0.65f) > 0.001f) {
            throw new AssertionError("FactionRelState codec mismatch");
        }

        System.out.println("[PASS] SameSavePhase1 codecs OK");
    }

    private static void testSaveSyncE2E(int port) throws Exception {
        Path friendSaves = Files.createTempDirectory("ssmp_friend_saves_");
        MpClientConfig watcherCfg = new MpClientConfig();
        watcherCfg.playerName = "RoomWatcher";
        watcherCfg.serverHost = "127.0.0.1";
        watcherCfg.serverPort = port;
        MpClientNetwork watcher = new MpClientNetwork(watcherCfg);
        watcher.start();

        try {
            await("watcher joined", () -> watcher.getJoinAck() != null && watcher.getRoom() != null);

            SaveSyncCli.Options infoOpts = new SaveSyncCli.Options();
            infoOpts.host = "127.0.0.1";
            infoOpts.port = port;
            SaveSyncCli.SyncResult infoBefore = SaveSyncCli.executeInfo(infoOpts);
            if (infoBefore.status != SaveTransferState.STATUS_NO_SAVE) {
                throw new AssertionError("Expected STATUS_NO_SAVE on empty ss-server, got " + infoBefore.status);
            }
            RoomState room = watcher.getRoom();
            if (room == null || room.members.size() != 1 || !"RoomWatcher".equals(room.members.get(0).name)) {
                throw new AssertionError("Utility sync session leaked into RoomState");
            }

            Path friendOrig = friendSaves.resolve("save_friend_orig");
            Files.createDirectories(friendOrig);
            Files.writeString(friendOrig.resolve("descriptor.xml"),
                    "<SaveGameData><characterName>MyOwnSave</characterName></SaveGameData>",
                    StandardCharsets.UTF_8);

            String descXml = "<?xml version=\"1.0\" ?>\n<SaveGameData>\n<characterName>HostCap</characterName>\n<autosave>true</autosave>\n</SaveGameData>\n";
            StringBuilder bigXml = new StringBuilder(2_600_000);
            bigXml.append("<?xml version=\"1.0\" ?>\n<CampaignEngine>\n<seedString>MN-9988776655</seedString>\n");
            Random rnd = new Random(1234567L);
            for (int i = 0; i < 65000; i++) {
                bigXml.append("<e id=\"").append(i).append("\" v=\"").append(Integer.toHexString(rnd.nextInt())).append("\"/>\n");
            }
            bigXml.append("</CampaignEngine>\n");

            ByteArrayOutputStream zipBaos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(zipBaos)) {
                zos.setLevel(Deflater.DEFAULT_COMPRESSION);
                zos.putNextEntry(new ZipEntry("descriptor.xml"));
                zos.write(descXml.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("campaign.xml"));
                zos.write(bigXml.toString().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            byte[] zipBytes = zipBaos.toByteArray();
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(zipBytes);
            String fp = HexFormat.of().formatHex(digest).substring(0, 32);
            int totalChunks = (zipBytes.length + SaveTransferState.CHUNK_SIZE - 1) / SaveTransferState.CHUNK_SIZE;
            if (totalChunks < 3) {
                throw new AssertionError("Expected multi-chunk save fixture, got chunks=" + totalChunks);
            }

            AtomicBoolean mockStop = new AtomicBoolean(false);
            try (ServerSocket mockSrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
                int mockPort = mockSrv.getLocalPort();
                Thread acceptThread = new Thread(() -> {
                    while (!mockStop.get()) {
                        try {
                            Socket s = mockSrv.accept();
                            s.setSoTimeout(5_000);
                            Thread handler = new Thread(() -> handleMockDownloadConn(s, zipBytes, fp, totalChunks), "mock-dl-conn");
                            handler.setDaemon(true);
                            handler.start();
                        } catch (IOException ignored) {
                            break;
                        }
                    }
                }, "mock-dl-srv");
                acceptThread.setDaemon(true);
                acceptThread.start();

                SaveSyncCli.Options mockInfoOpts = new SaveSyncCli.Options();
                mockInfoOpts.host = "127.0.0.1";
                mockInfoOpts.port = mockPort;
                SaveSyncCli.SyncResult infoAfter = SaveSyncCli.executeInfo(mockInfoOpts);
                if (infoAfter.status != SaveTransferState.STATUS_OK || !fp.equals(infoAfter.fingerprint)
                        || !"HostCap".equals(infoAfter.hostName)) {
                    throw new AssertionError("Unexpected info response: status=" + infoAfter.status + " host=" + infoAfter.hostName);
                }

                SaveSyncCli.Options dlOpts = new SaveSyncCli.Options();
                dlOpts.host = "127.0.0.1";
                dlOpts.port = mockPort;
                dlOpts.savesDir = friendSaves;
                SaveSyncCli.SyncResult dlRes = SaveSyncCli.executeDownload(dlOpts);
                if (dlRes.status != SaveTransferState.STATUS_OK || !fp.equals(dlRes.fingerprint)) {
                    throw new AssertionError("Download failed or fingerprint mismatch");
                }

                Path coopDir = friendSaves.resolve("save_ssmp_coop");
                String coopDesc = Files.readString(coopDir.resolve("descriptor.xml"), StandardCharsets.UTF_8);
                String coopCamp = Files.readString(coopDir.resolve("campaign.xml"), StandardCharsets.UTF_8);
                String metaJson = Files.readString(friendSaves.resolve("common").resolve("ssmp_same_save_meta.json.data"), StandardCharsets.UTF_8);
                String untouchedOrig = Files.readString(friendOrig.resolve("descriptor.xml"), StandardCharsets.UTF_8);
                if (!coopDesc.contains("[SSMP联机] HostCap") || !coopDesc.contains("<autosave>false</autosave>")) {
                    throw new AssertionError("descriptor.xml not rewritten cleanly: " + coopDesc);
                }
                if (!coopCamp.contains("<seedString>MN-9988776655</seedString>")) {
                    throw new AssertionError("campaign.xml seed mismatch");
                }
                if (!metaJson.contains(fp) || !metaJson.contains("MN-9988776655") || !metaJson.contains("save_ssmp_coop")) {
                    throw new AssertionError("common meta file missing expected fields: " + metaJson);
                }
                if (!untouchedOrig.contains("MyOwnSave")) {
                    throw new AssertionError("Friend original save was unexpectedly modified");
                }

                SaveSyncCli.SyncResult dlSecond = SaveSyncCli.executeDownload(dlOpts);
                if (dlSecond.status != SaveTransferState.STATUS_UP_TO_DATE) {
                    throw new AssertionError("Expected STATUS_UP_TO_DATE on repeat download, got " + dlSecond.status);
                }

                dlOpts.force = true;
                SaveSyncCli.SyncResult dlForced = SaveSyncCli.executeDownload(dlOpts);
                if (dlForced.status != SaveTransferState.STATUS_OK || !fp.equals(dlForced.fingerprint)) {
                    throw new AssertionError("Expected STATUS_OK when --force=true, got " + dlForced.status);
                }

                AtomicBoolean daemonStop = new AtomicBoolean(false);
                SaveSyncCli.Options watchOpts = new SaveSyncCli.Options();
                watchOpts.host = "127.0.0.1";
                watchOpts.port = mockPort;
                watchOpts.savesDir = friendSaves;
                watchOpts.pollMs = 100L;
                Thread watchThread = new Thread(() -> {
                    try {
                        SaveSyncCli.runWatchFriend(watchOpts, daemonStop);
                    } catch (IOException ex) {
                        throw new RuntimeException(ex);
                    }
                }, "test-watch-friend");
                watchThread.start();
                try {
                    Path commonDir = friendSaves.resolve("common");
                    Path statusFile = commonDir.resolve("ssmp_sync_status.json.data");
                    await("watch-friend heartbeat", () -> Files.isRegularFile(statusFile));
                    Files.writeString(commonDir.resolve("ssmp_friend_req.json.data"),
                            "{\"action\":\"download\",\"force\":true,\"requestId\":1001,\"requestedAtMs\":"
                                    + System.currentTimeMillis() + "}\n",
                            StandardCharsets.UTF_8);
                    await("watch-friend force download ok", () -> {
                        try {
                            if (!Files.isRegularFile(statusFile)) return false;
                            String st = Files.readString(statusFile, StandardCharsets.UTF_8);
                            return st.contains("\"state\": \"ok\"") && st.contains("\"requestId\": 1001");
                        } catch (IOException e) {
                            return false;
                        }
                    });
                    Path logFile = commonDir.resolve("ssmp_sync_daemon.log");
                    if (!Files.isRegularFile(logFile) || Files.size(logFile) == 0L) {
                        throw new AssertionError("Expected non-empty ssmp_sync_daemon.log");
                    }
                } finally {
                    daemonStop.set(true);
                    watchThread.join(5_000L);
                }
                mockStop.set(true);
            }

            System.out.println("[PASS] SaveSyncCli E2E multi-chunk download, --force & watch-friend daemon OK (" + zipBytes.length + " compressed bytes)");
        } finally {
            watcher.stop();
            deleteDir(friendSaves);
        }
    }

    private static void handleMockDownloadConn(Socket s, byte[] zipBytes, String fp, int totalChunks) {
        try (Socket sock = s) {
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            ByteBuffer pkt = readFramedPacket(in);
            if (pkt == null || NetProtocol.readHeader(pkt) != NetProtocol.PKT_C2S_JOIN_REQ) return;
            NetProtocol.JoinAck ack = new NetProtocol.JoinAck();
            ack.playerId = 1;
            ack.resumeToken = 1L;
            ack.tickRate = 60;
            ack.snapshotRate = 30;
            ByteBuffer ackBuf = ByteBuffer.allocate(256);
            NetProtocol.encodeJoinAck(ackBuf, ack);
            sendFramedPacket(out, ackBuf.flip());

            while (true) {
                pkt = readFramedPacket(in);
                if (pkt == null) break;
                byte head = NetProtocol.readHeader(pkt);
                if (head == NetProtocol.PKT_C2S_DISCONNECT) break;
                if (head != NetProtocol.PKT_C2S_SAVE_SYNC) continue;
                SaveTransferState.SaveSyncMsg req = NetProtocol.decodeSaveSync(pkt);
                if (req.kind == SaveTransferState.KIND_QUERY_INFO) {
                    SaveTransferState.SaveSyncMsg meta = new SaveTransferState.SaveSyncMsg();
                    meta.kind = SaveTransferState.KIND_DOWNLOAD_META;
                    meta.status = SaveTransferState.STATUS_OK;
                    meta.saveId = 12;
                    meta.totalBytes = zipBytes.length;
                    meta.totalChunks = totalChunks;
                    meta.fingerprint = fp;
                    meta.seedString = "MN-9988776655";
                    meta.hostName = "HostCap";
                    ByteBuffer mb = ByteBuffer.allocate(512);
                    NetProtocol.encodeSaveSync(mb, NetProtocol.PKT_S2C_SAVE_SYNC, meta);
                    sendFramedPacket(out, mb.flip());
                } else if (req.kind == SaveTransferState.KIND_DOWNLOAD_REQ) {
                    SaveTransferState.SaveSyncMsg meta = new SaveTransferState.SaveSyncMsg();
                    meta.kind = SaveTransferState.KIND_DOWNLOAD_META;
                    meta.saveId = 12;
                    meta.totalBytes = zipBytes.length;
                    meta.totalChunks = totalChunks;
                    meta.fingerprint = fp;
                    meta.seedString = "MN-9988776655";
                    meta.hostName = "HostCap";
                    meta.status = fp.equals(req.fingerprint)
                            ? SaveTransferState.STATUS_UP_TO_DATE
                            : SaveTransferState.STATUS_OK;
                    ByteBuffer mb = ByteBuffer.allocate(512);
                    NetProtocol.encodeSaveSync(mb, NetProtocol.PKT_S2C_SAVE_SYNC, meta);
                    sendFramedPacket(out, mb.flip());
                } else if (req.kind == SaveTransferState.KIND_DOWNLOAD_CHUNK_REQ) {
                    int idx = req.chunkIndex;
                    int start = idx * SaveTransferState.CHUNK_SIZE;
                    int len = Math.min(SaveTransferState.CHUNK_SIZE, zipBytes.length - start);
                    byte[] slice = new byte[len];
                    System.arraycopy(zipBytes, start, slice, 0, len);
                    SaveTransferState.SaveSyncMsg cm = new SaveTransferState.SaveSyncMsg();
                    cm.kind = SaveTransferState.KIND_DOWNLOAD_CHUNK;
                    cm.status = SaveTransferState.STATUS_OK;
                    cm.saveId = 12;
                    cm.totalBytes = zipBytes.length;
                    cm.chunkIndex = idx;
                    cm.totalChunks = totalChunks;
                    cm.data = slice;
                    ByteBuffer cb = ByteBuffer.allocate(len + 256);
                    NetProtocol.encodeSaveSync(cb, NetProtocol.PKT_S2C_SAVE_SYNC, cm);
                    sendFramedPacket(out, cb.flip());
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void deleteDir(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            List<Path> list = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : list) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static CampaignBattleBundle makeLateJoinTestBundle() {
        CampaignBattleBundle b = new CampaignBattleBundle();
        b.mapHalfWidth = 3000f;
        b.mapHalfHeight = 3000f;
        for (int i = 1; i <= 4; i++) {
            CampaignBattleBundle.MemberData m = new CampaignBattleBundle.MemberData();
            m.shipId = i;
            m.teamId = (byte) (i <= 2 ? 0 : 1);
            m.memberId = "lj_" + i;
            m.shipName = "Ship" + i;
            m.flagship = (i == 1 || i == 3);
            m.ally = (i == 2);
            m.spawnX = (i % 2 == 0 ? 400f : -400f);
            m.spawnY = (m.teamId == 0 ? -1200f : 1200f);
            m.spawnFacing = (m.teamId == 0 ? 90f : 270f);
            m.hullFraction = 1f;
            m.cr = 0.7f;
            CampaignBattleBundle.VariantData v = new CampaignBattleBundle.VariantData();
            v.hullId = "wolf";
            v.variantId = "wolf_Assault";
            v.displayName = "Assault";
            m.variant = v;
            b.members.add(m);
        }
        return b;
    }

    private static MpClientNetwork connectCfg(String playerName, int port) {
        return connectCfg(playerName, port, "");
    }

    private static MpClientNetwork connectCfg(String playerName, int port, String token) {
        MpClientConfig c = new MpClientConfig();
        c.playerName = playerName;
        c.serverHost = "127.0.0.1";
        c.serverPort = port;
        c.accessToken = token != null ? token : "";
        MpClientNetwork net = new MpClientNetwork(c);
        net.start();
        return net;
    }

    private static void sendFramedPacket(OutputStream out, ByteBuffer payload) throws IOException {
        int len = payload.remaining();
        byte[] frame = new byte[2 + len];
        frame[0] = (byte) ((len >>> 8) & 0xFF);
        frame[1] = (byte) (len & 0xFF);
        payload.get(frame, 2, len);
        out.write(frame);
        out.flush();
    }

    private static ByteBuffer readFramedPacket(InputStream in) throws IOException {
        byte[] hdr = in.readNBytes(2);
        if (hdr.length < 2) return null;
        int len = ((hdr[0] & 0xFF) << 8) | (hdr[1] & 0xFF);
        byte[] body = in.readNBytes(len);
        if (body.length < len) throw new IOException("Truncated frame");
        return ByteBuffer.wrap(body);
    }

    private static void testAuditRegressionsCodecAndCli() throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);

        ShadowMarketState.ItemEntry badItem = new ShadowMarketState.ItemEntry();
        badItem.kind = ShadowMarketState.ITEM_COMMODITY;
        badItem.itemId = "supplies";
        badItem.quantity = Float.NaN;
        badItem.buyPrice = 100f;
        badItem.sellPrice = 50f;
        buf.clear();
        badItem.encode(buf);
        buf.flip();
        boolean rejectedNaNItem = false;
        try {
            ShadowMarketState.ItemEntry.decode(buf);
        } catch (IllegalArgumentException expected) {
            rejectedNaNItem = true;
        }
        if (!rejectedNaNItem) throw new AssertionError("ItemEntry.decode accepted NaN");

        ShadowCampaignState.ShadowCmd badCmd = new ShadowCampaignState.ShadowCmd();
        badCmd.cmdType = ShadowCampaignState.CMD_ENGAGE_FLEET;
        badCmd.x = Float.NaN;
        badCmd.y = 100f;
        buf.clear();
        NetProtocol.encodeShadowCmd(buf, NetProtocol.PKT_C2S_SHADOW_CMD, badCmd);
        buf.flip();
        NetProtocol.readHeader(buf);
        boolean rejectedNaNCmd = false;
        try {
            NetProtocol.decodeShadowCmd(buf);
        } catch (IllegalArgumentException expected) {
            rejectedNaNCmd = true;
        }
        if (!rejectedNaNCmd) throw new AssertionError("ShadowCmd.decode accepted NaN");

        TcpFrameQueue frameQueue = new TcpFrameQueue();
        byte[] chunk32k = new byte[32768];
        for (int i = 0; i < 12; i++) {
            frameQueue.add(ByteBuffer.wrap(chunk32k));
        }
        if (frameQueue.isEmpty() || frameQueue.pendingFrames() != 12 || frameQueue.pendingBytes() != 12 * (32768 + 2)) {
            throw new AssertionError("TcpFrameQueue counters mismatch");
        }
        frameQueue.clear();
        if (!frameQueue.isEmpty() || frameQueue.pendingFrames() != 0 || frameQueue.pendingBytes() != 0L) {
            throw new AssertionError("TcpFrameQueue.clear() failed");
        }

        CampaignBattleBundle.ChunkAssembler assembler = new CampaignBattleBundle.ChunkAssembler();
        boolean rejectedOversize = false;
        try {
            for (int i = 0; i < 129; i++) {
                assembler.offer(1, 1, (short) i, (short) 130, chunk32k);
            }
        } catch (IOException expected) {
            rejectedOversize = true;
        }
        if (!rejectedOversize) throw new AssertionError("ChunkAssembler did not enforce 4 MiB limit");

        String[][] badArgs = new String[][] {
                new String[] { "download", "--target-slot", "../evil" },
                new String[] { "download", "--target-slot", "a/b" },
                new String[] { "download", "--target-slot", "C:evil" },
                new String[] { "download", "--target-slot", "CON" },
                new String[] { "download", "--target-slot", "NUL.txt" },
                new String[] { "download", "--target-slot", "a*b" },
                new String[] { "download", "--target-slot", "foo." }
        };
        for (String[] cliArgs : badArgs) {
            boolean rejected = false;
            try {
                SaveSyncCli.parseArgs(cliArgs);
            } catch (IOException expected) {
                rejected = true;
            }
            if (!rejected) throw new AssertionError("SaveSyncCli.parseArgs allowed unsafe slot: " + cliArgs[2]);
        }

        ByteArrayOutputStream bombBaos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bombBaos)) {
            zos.putNextEntry(new ZipEntry("descriptor.xml"));
            byte[] header = "<SaveGameData><characterName>Bomb</characterName>".getBytes(StandardCharsets.UTF_8);
            byte[] spaces = "                                                                ".getBytes(StandardCharsets.UTF_8);
            byte[] footer = "</SaveGameData>".getBytes(StandardCharsets.UTF_8);
            zos.write(header);
            for (int i = 0; i < 36000; i++) {
                zos.write(spaces);
            }
            zos.write(footer);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("campaign.xml"));
            zos.write("<CampaignEngine/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        byte[] bombZip = bombBaos.toByteArray();

        Path friendSaves = Files.createTempDirectory("ssmp_zipbomb_test_");
        try (ServerSocket srv = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            int srvPort = srv.getLocalPort();
            Thread srvThread = new Thread(() -> {
                try (Socket s = srv.accept()) {
                    s.setSoTimeout(5_000);
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    ByteBuffer pkt = readFramedPacket(in);
                    if (pkt == null || NetProtocol.readHeader(pkt) != NetProtocol.PKT_C2S_JOIN_REQ) return;
                    NetProtocol.JoinAck ack = new NetProtocol.JoinAck();
                    ack.playerId = 1;
                    ack.resumeToken = 1L;
                    ack.tickRate = 60;
                    ack.snapshotRate = 30;
                    ByteBuffer ackBuf = ByteBuffer.allocate(256);
                    NetProtocol.encodeJoinAck(ackBuf, ack);
                    sendFramedPacket(out, ackBuf.flip());

                    pkt = readFramedPacket(in);
                    if (pkt == null || NetProtocol.readHeader(pkt) != NetProtocol.PKT_C2S_SAVE_SYNC) return;
                    SaveTransferState.SaveSyncMsg meta = new SaveTransferState.SaveSyncMsg();
                    meta.kind = SaveTransferState.KIND_DOWNLOAD_META;
                    meta.status = SaveTransferState.STATUS_OK;
                    meta.saveId = 77;
                    meta.totalBytes = bombZip.length;
                    meta.totalChunks = 1;
                    meta.seedString = "MN-BOMB";
                    meta.hostName = "BombHost";
                    ByteBuffer metaBuf = ByteBuffer.allocate(512);
                    NetProtocol.encodeSaveSync(metaBuf, NetProtocol.PKT_S2C_SAVE_SYNC, meta);
                    sendFramedPacket(out, metaBuf.flip());

                    pkt = readFramedPacket(in);
                    if (pkt == null || NetProtocol.readHeader(pkt) != NetProtocol.PKT_C2S_SAVE_SYNC) return;
                    SaveTransferState.SaveSyncMsg chunkMsg = new SaveTransferState.SaveSyncMsg();
                    chunkMsg.kind = SaveTransferState.KIND_DOWNLOAD_CHUNK;
                    chunkMsg.status = SaveTransferState.STATUS_OK;
                    chunkMsg.saveId = 77;
                    chunkMsg.totalBytes = bombZip.length;
                    chunkMsg.chunkIndex = 0;
                    chunkMsg.totalChunks = 1;
                    chunkMsg.data = bombZip;
                    ByteBuffer chunkBuf = ByteBuffer.allocate(bombZip.length + 256);
                    NetProtocol.encodeSaveSync(chunkBuf, NetProtocol.PKT_S2C_SAVE_SYNC, chunkMsg);
                    sendFramedPacket(out, chunkBuf.flip());
                    readFramedPacket(in);
                } catch (IOException ignored) {
                }
            }, "zipbomb-mock-server");
            srvThread.start();

            SaveSyncCli.Options opts = new SaveSyncCli.Options();
            opts.host = "127.0.0.1";
            opts.port = srvPort;
            opts.savesDir = friendSaves;
            opts.targetSlot = "save_bomb_target";
            boolean rejectedBomb = false;
            String bombErr = "";
            try {
                SaveSyncCli.executeDownload(opts);
            } catch (IOException ex) {
                bombErr = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getName();
                rejectedBomb = bombErr.contains("exceeds limit");
            }
            if (!rejectedBomb) throw new AssertionError("SaveSyncCli did not reject oversized Zip Bomb entry: " + bombErr);
            if (Files.exists(friendSaves.resolve("save_bomb_target"))) {
                throw new AssertionError("Zip Bomb left dirty target save folder behind");
            }
        } finally {
            deleteDir(friendSaves);
        }

        String validPin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        MpClientConfig.ParsedAddress pa1 = MpClientConfig.parseAddressInput("play.example.com:25568#" + validPin.toUpperCase(), "25565", "");
        if (pa1.error != null || !"play.example.com".equals(pa1.host) || pa1.port != 25568 || !validPin.equals(pa1.certificate)) {
            throw new AssertionError("parseAddressInput failed on host:port#pin");
        }
        MpClientConfig.ParsedAddress pa2 = MpClientConfig.parseAddressInput("[::1]:25577", "25565", "");
        if (pa2.error != null || !"::1".equals(pa2.host) || pa2.port != 25577) {
            throw new AssertionError("parseAddressInput failed on IPv6");
        }
        MpClientConfig.ParsedAddress paBadPort = MpClientConfig.parseAddressInput("127.0.0.1:99999", "25565", "");
        if (paBadPort.error == null) {
            throw new AssertionError("parseAddressInput accepted out-of-range port");
        }
        MpClientConfig.ParsedAddress paBadPin = MpClientConfig.parseAddressInput("127.0.0.1", "25565", "deadbeef");
        if (paBadPin.error == null || MpClientConfig.isValidSha256OrEmpty("deadbeef")) {
            throw new AssertionError("Accepted malformed SHA-256 fingerprint");
        }
        if (!new MpClientConfig().autoHotAlign) {
            throw new AssertionError("MpClientConfig.autoHotAlign should default to true");
        }

        Path cfgDir = Files.createTempDirectory("ssmp_prefs_overlay_");
        try {
            Path cfgJson = cfgDir.resolve("ss_mp_client.json");
            Path savesDir = cfgDir.resolve("saves");
            Path commonDir = savesDir.resolve("common");
            Files.createDirectories(commonDir);
            Files.writeString(cfgJson, "{\"serverHost\":\"10.0.0.1\",\"serverPort\":25565,\"serverCertificateSha256\":\"\",\"playerName\":\"BaseUser\"}\n", StandardCharsets.UTF_8);
            Files.writeString(commonDir.resolve("ssmp_client_prefs.json.data"),
                    "{\"serverHost\":\"10.0.0.99\",\"serverPort\":25570,\"serverCertificateSha256\":\"" + validPin + "\",\"playerName\":\"PrefsUser\",\"accessToken\":\"secret-77\"}\n",
                    StandardCharsets.UTF_8);
            SaveSyncCli.Options overlayOpts = SaveSyncCli.parseArgs(new String[] {
                    "info", "--config", cfgJson.toString(), "--saves-dir", savesDir.toString(), "--host", "192.168.50.2"
            });
            if (!"192.168.50.2".equals(overlayOpts.host) || overlayOpts.port != 25570
                    || !validPin.equals(overlayOpts.sha256) || !"PrefsUser".equals(overlayOpts.playerName)
                    || !"secret-77".equals(overlayOpts.accessToken)) {
                throw new AssertionError("SaveSyncCli prefs overlay or CLI precedence mismatch: host=" + overlayOpts.host + " port=" + overlayOpts.port + " token=" + overlayOpts.accessToken);
            }
            SaveSyncCli.Options cliTokenOpts = SaveSyncCli.parseArgs(new String[] {
                    "info", "--saves-dir", savesDir.toString(), "--token", "override-token"
            });
            if (!"override-token".equals(cliTokenOpts.accessToken)) {
                throw new AssertionError("SaveSyncCli --token override failed");
            }
        } finally {
            deleteDir(cfgDir);
        }

        System.out.println("[PASS] Audit regressions (codecs, TcpFrameQueue, ChunkAssembler, CLI path, ZipBomb & prefs) OK");
    }

    private static void testAuditRegressionsE2E(int port) throws Exception {
        MpClientNetwork observer = connectCfg("AuditObserver", port);
        MpClientNetwork attacker = connectCfg("AuditAttacker", port);
        MpClientNetwork ctrl = connectCfg("__ssmp_camp__:__worker_ctrl__", port);
        try {
            await("audit clients joined", () -> observer.getJoinAck() != null && observer.getRoom() != null
                    && attacker.getJoinAck() != null && ctrl.getJoinAck() != null);

            ShadowCampaignState.ShadowCmd reg = new ShadowCampaignState.ShadowCmd();
            reg.cmdType = ShadowCampaignState.CMD_REGISTER_HOST;
            attacker.sendShadowCmd(reg);

            ShadowCampaignState.ShadowCmd prep = new ShadowCampaignState.ShadowCmd();
            prep.cmdType = ShadowCampaignState.CMD_PREPARE_DETACHED_BATTLE;
            prep.locationSeq = 999;
            prep.fromPlayerId = attacker.getJoinAck().playerId;
            prep.fromPlayerName = "AuditAttacker";
            prep.targetEntityId = "Spoof";
            attacker.sendShadowCmd(prep);
            attacker.sendCampaignBundle(observer.getRoom().epoch, 900, makeLateJoinTestBundle());
            Thread.sleep(220L);
            if (observer.getRoom() == null || observer.getRoom().phase != RoomState.WAITING || observer.getRoom().campaignBundleId != 0) {
                throw new AssertionError("Non-worker client transitioned room via spoofed worker commands");
            }

            ctrl.sendShadowCmd(reg);
            prep.locationSeq = 901;
            ctrl.sendShadowCmd(prep);
            Thread.sleep(50L);
            CampaignBattleBundle badShipBundle = makeLateJoinTestBundle();
            badShipBundle.members.get(0).shipId = 2;
            badShipBundle.members.get(1).shipId = 3;
            ctrl.sendCampaignBundle(observer.getRoom().epoch, 901, badShipBundle);
            Thread.sleep(220L);
            if (observer.getRoom() == null || observer.getRoom().phase != RoomState.WAITING) {
                throw new AssertionError("Non-sequential shipId bundle transitioned room out of WAITING");
            }

            CampaignBattleBundle badSkillBundle = makeLateJoinTestBundle();
            badSkillBundle.teamACommander = new CampaignBattleBundle.PersonData();
            badSkillBundle.teamACommander.skills.put("helmsmanship", Float.NaN);
            ctrl.sendCampaignBundle(observer.getRoom().epoch, 902, badSkillBundle);
            Thread.sleep(220L);
            if (observer.getRoom() == null || observer.getRoom().phase != RoomState.WAITING) {
                throw new AssertionError("NaN skill bundle transitioned room out of WAITING");
            }

            ShadowCampaignState.ShadowCmd abort = new ShadowCampaignState.ShadowCmd();
            abort.cmdType = ShadowCampaignState.CMD_ABORT_DETACHED_BATTLE;
            abort.locationSeq = 901;
            ctrl.sendShadowCmd(abort);
            System.out.println("[PASS] Audit regressions E2E (worker channel isolation & bundle validation) OK");
        } finally {
            ctrl.stop();
            attacker.stop();
            observer.stop();
        }
    }

    private static void testTokenAuthE2E(int tokenPort, String expectedToken) throws Exception {
        if (tokenPort <= 0 || expectedToken == null || expectedToken.isEmpty()) return;
        MpClientNetwork badClient = connectCfg("BadTokenClient", tokenPort, "wrong-pass");
        MpClientNetwork goodClient = connectCfg("GoodTokenClient", tokenPort, expectedToken);
        try {
            await("bad token rejected with reason", () -> {
                String err = badClient.getLastError();
                return err != null && err.contains("口令");
            });
            if (badClient.getJoinAck() != null) {
                throw new AssertionError("Client with wrong accessToken unexpectedly joined");
            }
            await("good token joined successfully", () -> goodClient.getJoinAck() != null);

            SaveSyncCli.Options badSync = new SaveSyncCli.Options();
            badSync.host = "127.0.0.1";
            badSync.port = tokenPort;
            badSync.accessToken = "wrong-pass";
            boolean syncRejected = false;
            try {
                SaveSyncCli.executeInfo(badSync);
            } catch (IOException ex) {
                if (ex.getMessage() != null && ex.getMessage().contains("口令")) {
                    syncRejected = true;
                }
            }
            if (!syncRejected) {
                throw new AssertionError("SaveSyncCli with wrong token was not rejected properly");
            }

            SaveSyncCli.Options goodSync = new SaveSyncCli.Options();
            goodSync.host = "127.0.0.1";
            goodSync.port = tokenPort;
            goodSync.accessToken = expectedToken;
            SaveSyncCli.executeInfo(goodSync);
            System.out.println("[PASS] Optional room access-token rejection & acceptance E2E OK");
        } finally {
            badClient.stop();
            goodClient.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        int tokenPort = args.length >= 2 ? Integer.parseInt(args[1]) : 0;
        String tokenVal = args.length >= 3 ? args[2] : "";
        testCodecs();
        testAuditRegressionsCodecAndCli();
        testSaveSyncE2E(port);
        testAuditRegressionsE2E(port);
        testTokenAuthE2E(tokenPort, tokenVal);
        System.out.println("ALL SAME-SAVE PHASE 1 TESTS PASSED!");
    }
}

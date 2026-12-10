import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Enumeration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.RoomState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.WorldSnapshot;

public final class CampaignCoopTest {
    private static void await(String stage, BooleanSupplier cond) throws InterruptedException {
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Timed out at: " + stage);
            Thread.sleep(15L);
        }
    }

    private static void testSandbox(String clientJarPath) throws Exception {
        Class<?> settingsCls = Class.forName("com.fs.starfarer.settings.StarfarerSettings");
        for (java.lang.reflect.Field f : settingsCls.getDeclaredFields()) {
            if (f.getType().getName().equals("org.json.JSONObject") && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                if (f.get(null) == null) {
                    org.json.JSONObject dummy = new org.json.JSONObject();
                    dummy.put("devMode", false);
                    f.set(null, dummy);
                }
            }
        }
        Class<?> sandboxCls = Class.forName("com.fs.starfarer.loading.scripts.B");
        ClassLoader sandboxCL = (ClassLoader) sandboxCls
                .getConstructor(ClassLoader.class)
                .newInstance(new ClassLoader(CampaignCoopTest.class.getClassLoader()) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (name.startsWith("ssmp.")) throw new ClassNotFoundException(name);
                        return super.loadClass(name, resolve);
                    }
                });
        URL[] urls = new URL[]{ new File(clientJarPath).toURI().toURL() };
        try (URLClassLoader modCL = new URLClassLoader(urls, sandboxCL);
             JarFile jf = new JarFile(clientJarPath)) {
            int count = 0;
            Enumeration<JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                JarEntry e = en.nextElement();
                if (e.getName().endsWith(".class")) {
                    String clsName = e.getName().replace('/', '.').substring(0, e.getName().length() - 6);
                    Class<?> c = Class.forName(clsName, false, modCL);
                    c.getDeclaredMethods();
                    c.getDeclaredFields();
                    count++;
                }
            }
            Class<?> bundleType = modCL.loadClass("ssmp.protocol.CampaignBattleBundle");
            Object bundle = bundleType.getConstructor().newInstance();
            byte[] bytes = (byte[]) bundleType.getMethod("toCompressedBytes").invoke(bundle);
            Object restored = bundleType.getMethod("fromCompressedBytes", byte[].class).invoke(null, bytes);
            if (restored == null) throw new AssertionError("Sandbox bundle roundtrip failed");
            System.out.println("[PASS] Sandbox loaded " + count + " client classes + CampaignBattleBundle OK");
        }
    }

    private static CampaignBattleBundle buildSampleBundle() {
        CampaignBattleBundle bundle = new CampaignBattleBundle();
        bundle.mapHalfWidth = 9000f;
        bundle.mapHalfHeight = 14000f;

        CampaignBattleBundle.PersonData cmdA = new CampaignBattleBundle.PersonData();
        cmdA.firstName = "Selena";
        cmdA.lastName = "Iris";
        cmdA.personalityId = "aggressive";
        cmdA.level = 15;
        cmdA.skills.put("coordinated_maneuvers", 1f);
        cmdA.skills.put("electronic_warfare", 1f);
        bundle.teamACommander = cmdA;

        CampaignBattleBundle.PersonData cmdB = new CampaignBattleBundle.PersonData();
        cmdB.firstName = "Pirate";
        cmdB.lastName = "Raider";
        cmdB.personalityId = "reckless";
        cmdB.level = 5;
        bundle.teamBCommander = cmdB;

        CampaignBattleBundle.MemberData eagle = new CampaignBattleBundle.MemberData();
        eagle.shipId = 1;
        eagle.teamId = 0;
        eagle.memberId = "m_eagle_1";
        eagle.shipName = "ISS Iris";
        eagle.flagship = true;
        eagle.spawnX = -400f;
        eagle.spawnY = -2000f;
        eagle.spawnFacing = 90f;
        eagle.hullFraction = 0.80f;
        eagle.cr = 0.65f;
        eagle.variant.hullId = "eagle";
        eagle.variant.variantId = "eagle_mp_custom";
        eagle.variant.displayName = "Custom";
        eagle.variant.fluxVents = 25;
        eagle.variant.fluxCapacitors = 15;
        eagle.variant.weapons.put("WS 001", "ioncannon");
        eagle.variant.weapons.put("WS 002", "ioncannon");
        eagle.variant.weapons.put("WS 007", "heavyac");
        eagle.variant.weapons.put("WS 008", "heavyac");
        CampaignBattleBundle.WeaponGroupData g0 = new CampaignBattleBundle.WeaponGroupData();
        g0.typeOrdinal = 0;
        g0.autofire = false;
        g0.slots.add("WS 001");
        g0.slots.add("WS 002");
        eagle.variant.weaponGroups.add(g0);
        eagle.variant.sMods.add("hardened_subsystems");
        eagle.variant.regularMods.add("targetingunit");
        eagle.variant.permaMods.add("comp_hull");
        CampaignBattleBundle.PersonData cap1 = new CampaignBattleBundle.PersonData();
        cap1.firstName = "Alex";
        cap1.lastName = "Vance";
        cap1.personalityId = "steady";
        cap1.level = 5;
        cap1.skills.put("helmsmanship", 2f);
        cap1.skills.put("target_analysis", 2f);
        eagle.captain = cap1;
        bundle.members.add(eagle);

        CampaignBattleBundle.MemberData hammerhead = new CampaignBattleBundle.MemberData();
        hammerhead.shipId = 2;
        hammerhead.teamId = 0;
        hammerhead.memberId = "m_hh_2";
        hammerhead.shipName = "ISS Hammer";
        hammerhead.spawnX = 500f;
        hammerhead.spawnY = -2200f;
        hammerhead.spawnFacing = 90f;
        hammerhead.hullFraction = 1f;
        hammerhead.cr = 0.70f;
        hammerhead.variant.hullId = "hammerhead";
        hammerhead.variant.variantId = "hh_mp_custom";
        hammerhead.variant.fluxVents = 15;
        hammerhead.variant.fluxCapacitors = 10;
        hammerhead.variant.weapons.put("WS 001", "chaingun");
        hammerhead.variant.weapons.put("WS 002", "chaingun");
        hammerhead.variant.sMods.add("fluxbreakers");
        hammerhead.variant.regularMods.add("safetyoverrides");
        bundle.members.add(hammerhead);

        CampaignBattleBundle.MemberData lasher = new CampaignBattleBundle.MemberData();
        lasher.shipId = 3;
        lasher.teamId = 0;
        lasher.memberId = "m_lasher_3";
        lasher.shipName = "ISS Escort";
        lasher.spawnX = -900f;
        lasher.spawnY = -2400f;
        lasher.spawnFacing = 90f;
        lasher.variant.hullId = "lasher";
        lasher.variant.variantId = "lasher_mp_custom";
        lasher.variant.weapons.put("WS 002", "lightac");
        lasher.variant.weapons.put("WS 003", "irpulse");
        bundle.members.add(lasher);

        CampaignBattleBundle.MemberData enforcer = new CampaignBattleBundle.MemberData();
        enforcer.shipId = 4;
        enforcer.teamId = 1;
        enforcer.memberId = "m_enf_4";
        enforcer.shipName = "Pirate Enforcer";
        enforcer.spawnX = 0f;
        enforcer.spawnY = 2000f;
        enforcer.spawnFacing = 270f;
        enforcer.variant.hullId = "enforcer";
        enforcer.variant.variantId = "enforcer_mp_ai";
        enforcer.variant.weapons.put("WS 002", "heavyac");
        bundle.members.add(enforcer);

        CampaignBattleBundle.MemberData brawler = new CampaignBattleBundle.MemberData();
        brawler.shipId = 5;
        brawler.teamId = 1;
        brawler.memberId = "m_brawler_5";
        brawler.shipName = "Pirate Brawler";
        brawler.spawnX = 600f;
        brawler.spawnY = 2200f;
        brawler.spawnFacing = 270f;
        brawler.variant.hullId = "brawler";
        brawler.variant.variantId = "brawler_mp_ai";
        brawler.variant.weapons.put("WS 001", "heavymg");
        bundle.members.add(brawler);

        return bundle;
    }

    private static void testBundleCodec() throws Exception {
        CampaignBattleBundle src = buildSampleBundle();
        src.members.get(0).variant.sModdedBuiltIns.add("advancedoptics");
        src.members.get(0).variant.suppressedMods.add("civgrade");
        src.members.get(0).variant.wings.add("xyphos_wing");
        CampaignBattleBundle.VariantData sub = new CampaignBattleBundle.VariantData();
        sub.hullId = "lasher";
        sub.weapons.put("WS 002", "lightmg");
        src.members.get(0).variant.modules.put("MODULE_TEST", sub);

        byte[] raw = src.toCompressedBytes();
        List<byte[]> chunks = CampaignBattleBundle.splitChunks(raw, 256);
        CampaignBattleBundle.ChunkAssembler assembler = new CampaignBattleBundle.ChunkAssembler();
        byte[] joined = null;
        for (int i = 0; i < chunks.size(); i++) {
            joined = assembler.offer(1, 7, (short) i, (short) chunks.size(), chunks.get(i));
        }
        CampaignBattleBundle dst = CampaignBattleBundle.fromCompressedBytes(joined);
        if (dst.members.size() != 5) throw new AssertionError("Member count mismatch");
        CampaignBattleBundle.MemberData d0 = dst.members.get(0);
        if (!"ISS Iris".equals(d0.shipName) || Math.abs(d0.cr - 0.65f) > 1e-4f || Math.abs(d0.hullFraction - 0.80f) > 1e-4f) {
            throw new AssertionError("Member metadata mismatch");
        }
        if (!d0.variant.sMods.contains("hardened_subsystems")
                || !d0.variant.permaMods.contains("comp_hull")
                || !d0.variant.sModdedBuiltIns.contains("advancedoptics")
                || !d0.variant.suppressedMods.contains("civgrade")
                || !"ioncannon".equals(d0.variant.weapons.get("WS 001"))
                || d0.variant.modules.get("MODULE_TEST") == null
                || !"lightmg".equals(d0.variant.modules.get("MODULE_TEST").weapons.get("WS 002"))) {
            throw new AssertionError("Variant roundtrip mismatch");
        }
        if (d0.captain == null || !"Alex".equals(d0.captain.firstName)
                || Math.abs(d0.captain.skills.get("helmsmanship") - 2f) > 1e-4f) {
            throw new AssertionError("Officer roundtrip mismatch");
        }
        System.out.println("[PASS] CampaignBattleBundle codec & chunking (" + raw.length + " bytes, " + chunks.size() + " chunks)");
    }

    private static void testCampaignCoopE2E(int port) throws Exception {
        MpClientConfig ctrlCfg = new MpClientConfig();
        ctrlCfg.playerName = "__ssmp_camp__:__worker_ctrl__";
        ctrlCfg.serverHost = "127.0.0.1";
        ctrlCfg.serverPort = port;
        MpClientNetwork ctrl = new MpClientNetwork(ctrlCfg);

        MpClientConfig hostCfg = new MpClientConfig();
        hostCfg.playerName = "Host";
        hostCfg.serverHost = "127.0.0.1";
        hostCfg.serverPort = port;
        MpClientNetwork host = new MpClientNetwork(hostCfg);

        MpClientConfig friendCfg = new MpClientConfig();
        friendCfg.playerName = "Friend";
        friendCfg.serverHost = "127.0.0.1";
        friendCfg.serverPort = port;
        MpClientNetwork friend = new MpClientNetwork(friendCfg);

        ctrl.start();
        host.start();
        friend.start();
        try {
            await("all joined", () -> ctrl.getJoinAck() != null
                    && host.getJoinAck() != null && host.getRoom() != null
                    && friend.getJoinAck() != null && friend.getRoom() != null
                    && host.getRoom().members.size() == 2);

            ShadowCampaignState.ShadowCmd reg = new ShadowCampaignState.ShadowCmd();
            reg.cmdType = ShadowCampaignState.CMD_REGISTER_HOST;
            ctrl.sendShadowCmd(reg);

            int waitEpoch = host.getRoom().epoch;
            ShadowCampaignState.ShadowCmd prep = new ShadowCampaignState.ShadowCmd();
            prep.cmdType = ShadowCampaignState.CMD_PREPARE_DETACHED_BATTLE;
            prep.locationSeq = 701;
            prep.fromPlayerId = host.getJoinAck().playerId;
            prep.fromPlayerName = "Host";
            prep.targetEntityId = "测试合作战役战局";
            ctrl.sendShadowCmd(prep);
            Thread.sleep(60L);

            CampaignBattleBundle bundle = buildSampleBundle();
            ctrl.sendCampaignBundle(waitEpoch, 101, bundle);

            await("CAMPAIGN_CLAIM", () -> host.getRoom().phase == RoomState.CAMPAIGN_CLAIM
                    && friend.getRoom().phase == RoomState.CAMPAIGN_CLAIM
                    && friend.getCampaignBundle(101) != null
                    && host.getRoom().claimableShips.size() == 3);

            friend.sendClaimShip(waitEpoch, 2);
            await("friend claimed #2", () -> {
                for (RoomState.ClaimableShip cs : host.getRoom().claimableShips) {
                    if (cs.shipId == 2) return cs.claimedByPlayerId == friend.getJoinAck().playerId;
                }
                return false;
            });

            host.sendRoomAction(waitEpoch, RoomState.CAMPAIGN_LAUNCH, null);
            await("IN_BATTLE", () -> host.getJoinAck().battleEpoch > waitEpoch
                    && friend.getJoinAck().battleEpoch > waitEpoch
                    && host.getRoom().phase == RoomState.IN_BATTLE
                    && host.getLatestSnapshot() != null
                    && friend.getLatestSnapshot() != null);

            if (!host.getJoinAck().campaignMode || !friend.getJoinAck().campaignMode) {
                throw new AssertionError("Expected campaignMode=true in JoinAck");
            }
            if (host.getJoinAck().controlledShipId != 1 || friend.getJoinAck().controlledShipId != 2) {
                throw new AssertionError("Controlled ship mismatch: host=" + host.getJoinAck().controlledShipId
                        + " friend=" + friend.getJoinAck().controlledShipId);
            }
            if (host.getJoinAck().roster.ships.size() != 5 || friend.getJoinAck().roster.ships.get(0).shipName.isEmpty()) {
                throw new AssertionError("Unexpected campaign roster size: " + host.getJoinAck().roster.ships.size());
            }

            int battleEpoch = host.getJoinAck().battleEpoch;
            PlayerInputFrame fHost = new PlayerInputFrame();
            fHost.seq = 1;
            fHost.battleEpoch = battleEpoch;
            fHost.clientShipId = 1;
            fHost.set(PlayerInputFrame.CMD_ACCELERATE, true);
            host.sendInput(fHost);

            PlayerInputFrame fFriend = new PlayerInputFrame();
            fFriend.seq = 1;
            fFriend.battleEpoch = battleEpoch;
            fFriend.clientShipId = 2;
            fFriend.set(PlayerInputFrame.CMD_ACCELERATE, true);
            friend.sendInput(fFriend);

            await("fighting snapshots with 5 ships", () -> {
                WorldSnapshot s = friend.getLatestSnapshot();
                return s != null && s.battleEpoch == battleEpoch
                        && s.battleState == WorldSnapshot.STATE_FIGHTING
                        && s.ships.size() == 5;
            });

            WorldSnapshot snap = friend.getLatestSnapshot();
            WorldSnapshot.ShipState eagleState = null;
            for (WorldSnapshot.ShipState st : snap.ships) {
                if (st.shipId == 1) eagleState = st;
            }
            if (eagleState == null || eagleState.weapons.size() < 4 || Math.abs(eagleState.currentCR - 0.65f) > 0.05f) {
                throw new AssertionError("Custom eagle state mismatch in snapshot");
            }

            friend.sendCampaignSwitchShip(battleEpoch, 3);
            await("friend switched to ship #3", () -> {
                WorldSnapshot s = friend.getLatestSnapshot();
                return s != null && s.controlledShipId == 3;
            });

            host.sendRoomAction(battleEpoch, RoomState.SURRENDER, null);
            await("battle settled & reset to WAITING", () -> host.getRoom().phase == RoomState.WAITING
                    && friend.getRoom().phase == RoomState.WAITING);

            System.out.println("[PASS] CampaignCoop E2E: worker ctrl -> claim -> custom spawn -> dual pilot -> switch -> surrender -> reset OK");
        } finally {
            ctrl.stop();
            host.stop();
            friend.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        String clientJar = args[0];
        int port = Integer.parseInt(args[1]);
        testBundleCodec();
        testSandbox(clientJar);
        testCampaignCoopE2E(port);
        System.out.println("ALL CAMPAIGN COOP TESTS PASSED!");
    }
}

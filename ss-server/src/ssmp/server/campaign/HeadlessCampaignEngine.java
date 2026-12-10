package ssmp.server.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.FaderUtil;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import ssmp.protocol.SaveTransferState;

public final class HeadlessCampaignEngine {
    public static final class PackagedSave {
        public final byte[] zipBytes;
        public final String fingerprint;
        public final String seedString;

        PackagedSave(byte[] zipBytes, String fingerprint, String seedString) {
            this.zipBytes = zipBytes;
            this.fingerprint = fingerprint;
            this.seedString = seedString;
        }
    }

    private static final Object NOT_OBJECT_METHOD = new Object();
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private final Class<?> listenerCls;
    private final Class<?> uiCls;
    private final Method loadMethod;
    private final Method saveMethod;
    private final Method setUiMethod;
    private final Method setListenerMethod;
    private final Method advanceMethod;
    private final Object emptyInput;
    private final Object listenerProxy;
    private final Object uiProxy;
    private final Map<Class<?>, Object> stubCache = new LinkedHashMap<>();

    private CampaignEngine engine;
    private SectorAPI sector;
    private String loadedSaveName = "";
    private boolean active = false;
    private boolean paused = false;
    private boolean fastForward = false;

    public HeadlessCampaignEngine() {
        try {
            listenerCls = Class.forName("com.fs.starfarer.campaign.void");
            uiCls = Class.forName("com.fs.starfarer.campaign.CampaignEngine$o");

            Method foundLoad = null;
            Method foundSave = null;
            for (Method m : CampaignGameManager.class.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 3 && pt[0] == String.class && pt[1] == listenerCls && pt[2] == uiCls) {
                    foundLoad = m;
                } else if (pt.length == 1 && pt[0] == uiCls && m.getReturnType() == String.class) {
                    foundSave = m;
                }
            }
            if (foundLoad == null || foundSave == null) {
                throw new IllegalStateException("CampaignGameManager load/save methods not found");
            }
            loadMethod = foundLoad;
            saveMethod = foundSave;
            setUiMethod = CampaignEngine.class.getMethod("setCampaignUI", uiCls);
            setListenerMethod = CampaignEngine.class.getMethod("setListener", listenerCls);

            Class<?> inputCls = Class.forName("com.fs.starfarer.util.A.new");
            emptyInput = inputCls.getConstructor().newInstance();
            advanceMethod = CampaignEngine.class.getMethod("advance", float.class, inputCls);

            listenerProxy = Proxy.newProxyInstance(
                    listenerCls.getClassLoader(),
                    new Class<?>[]{ listenerCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            Object objRes = handleObjectMethod(proxy, method, args, "headlessListener");
                            if (objRes != NOT_OBJECT_METHOD) return objRes;
                            return defaultFor(method.getReturnType());
                        }
                    }
            );

            FaderUtil sharedFader = new FaderUtil(0f, 1f);
            uiProxy = Proxy.newProxyInstance(
                    uiCls.getClassLoader(),
                    new Class<?>[]{ uiCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            Object objRes = handleObjectMethod(proxy, method, args, "headlessCampaignUI");
                            if (objRes != NOT_OBJECT_METHOD) return objRes;
                            String name = method.getName();
                            if ("isShowingDialog".equals(name)
                                    || "isFollowingDirectCommand".equals(name)
                                    || "isShowingMenu".equals(name)
                                    || "isFastForward".equals(name)
                                    || "isPlayerFleetFollowingMouse".equals(name)
                                    || "isHideUI".equals(name)) {
                                return Boolean.FALSE;
                            }
                            if ("getZoomFactor".equals(name)
                                    || "getMinZoomFactor".equals(name)
                                    || "getMaxZoomFactor".equals(name)) {
                                return 1.0f;
                            }
                            if ("getDialogType".equals(name)
                                    || "getCurrentInteractionDialog".equals(name)
                                    || "getCurrentCoreTab".equals(name)) {
                                return null;
                            }
                            if ("getSharedFader".equals(name)) {
                                return sharedFader;
                            }
                            if ("getHintPanel".equals(name)) {
                                try {
                                    return smartDefaultFor(Class.forName("com.fs.starfarer.ui.newui.HintPanel"), stubCache);
                                } catch (ClassNotFoundException ignored) {
                                    return null;
                                }
                            }
                            return smartDefaultFor(method.getReturnType(), stubCache);
                        }
                    }
            );
        } catch (Exception ex) {
            throw new RuntimeException("Failed to initialize HeadlessCampaignEngine", ex);
        }
    }

    public boolean isActive() {
        return active && engine != null && sector != null;
    }

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        if (engine != null) {
            engine.setPaused(paused);
        }
    }

    public boolean isFastForward() {
        return fastForward;
    }

    public void setFastForward(boolean fastForward) {
        this.fastForward = fastForward;
    }

    public CampaignEngine getEngine() {
        return engine;
    }

    public SectorAPI getSector() {
        return sector;
    }

    public String getLoadedSaveName() {
        return loadedSaveName;
    }

    public File getSavesRootDir() {
        String savesPath = System.getProperty("com.fs.starfarer.settings.paths.saves", "..\\saves");
        return new File(savesPath).getAbsoluteFile();
    }

    public File load(String saveDirName) throws IOException {
        String cleanName = validateSaveName(saveDirName);
        File saveDir = new File(getSavesRootDir(), cleanName).getAbsoluteFile();
        if (!saveDir.isDirectory()) {
            throw new IOException("Save directory not found: " + saveDir.getAbsolutePath());
        }
        File descFile = new File(saveDir, "descriptor.xml");
        File campXml = new File(saveDir, "campaign.xml");
        File campGz = new File(saveDir, "campaign.xml.gz");
        if (!descFile.isFile() || (!campXml.isFile() && !campGz.isFile())) {
            throw new IOException("Incomplete Starsector save folder: " + saveDir.getAbsolutePath());
        }

        try {
            Object err = loadMethod.invoke(null, saveDir.getAbsolutePath(), listenerProxy, uiProxy);
            if (err != null) {
                throw new IOException("Campaign load failed: " + err);
            }
            CampaignEngine loadedEngine = CampaignEngine.getInstance();
            SectorAPI loadedSector = Global.getSector();
            if (loadedEngine == null || loadedSector == null) {
                throw new IllegalStateException("Sector/CampaignEngine is null after load");
            }
            setUiMethod.invoke(loadedEngine, uiProxy);
            setListenerMethod.invoke(loadedEngine, listenerProxy);
            loadedEngine.setPaused(paused);

            parkAnchorPlayerFleet(loadedSector);

            this.engine = loadedEngine;
            this.sector = loadedSector;
            this.loadedSaveName = cleanName;
            this.active = true;
            return saveDir;
        } catch (IOException ioe) {
            throw ioe;
        } catch (Throwable ex) {
            throw new IOException("Failed to load headless campaign: " + ex.getMessage(), ex);
        }
    }

    public void parkAnchorPlayerFleet(SectorAPI targetSector) {
        if (targetSector == null) return;
        CampaignFleetAPI pf = targetSector.getPlayerFleet();
        if (pf == null) return;
        pf.setHidden(true);
        pf.setDoNotAdvanceAI(true);
        pf.setNoAutoDespawn(true);
        pf.setNoEngaging(999999f);
        pf.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        pf.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS, true);
        pf.getVelocity().set(0f, 0f);
        if (pf.getLocation() != null) {
            pf.setMoveDestinationOverride(pf.getLocation().x, pf.getLocation().y);
        }
    }

    public void unparkAnchorPlayerFleet(SectorAPI targetSector) {
        if (targetSector == null) return;
        CampaignFleetAPI pf = targetSector.getPlayerFleet();
        if (pf == null) return;
        pf.setHidden(false);
        pf.setDoNotAdvanceAI(false);
        pf.setNoEngaging(0f);
        pf.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
        pf.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS);
        if (pf.getLocation() != null) {
            pf.setMoveDestination(pf.getLocation().x, pf.getLocation().y);
        }
    }

    public void advance(float dt) {
        if (!isActive() || paused || dt <= 0f) return;
        try {
            if (engine.isPaused()) {
                engine.setPaused(false);
            }
            advanceMethod.invoke(engine, dt, emptyInput);
            if (fastForward) {
                advanceMethod.invoke(engine, dt, emptyInput);
            }
        } catch (Throwable ex) {
            throw new RuntimeException("CampaignEngine.advance failed: " + ex.getMessage(), ex);
        }
    }

    public File save(String saveDirName) throws IOException {
        if (!isActive()) {
            throw new IllegalStateException("No headless campaign loaded");
        }
        String targetName = (saveDirName != null && !saveDirName.trim().isEmpty())
                ? validateSaveName(saveDirName)
                : validateSaveName(loadedSaveName);
        File outDir = new File(getSavesRootDir(), targetName).getAbsoluteFile();
        try {
            unparkAnchorPlayerFleet(sector);
            engine.setSaveDirName(targetName);
            Object err = saveMethod.invoke(null, uiProxy);
            if (err != null) {
                throw new IOException("Campaign save failed: " + err);
            }
            if (!outDir.isDirectory()) {
                throw new IOException("Save directory missing after save: " + outDir.getAbsolutePath());
            }
            this.loadedSaveName = targetName;
            return outDir;
        } catch (IOException ioe) {
            throw ioe;
        } catch (Throwable ex) {
            throw new IOException("Failed to save headless campaign: " + ex.getMessage(), ex);
        } finally {
            parkAnchorPlayerFleet(sector);
        }
    }

    public void unload() {
        active = false;
        paused = false;
        fastForward = false;
        loadedSaveName = "";
        engine = null;
        sector = null;
    }

    public PackagedSave packageSaveZip(File saveDir) throws IOException {
        if (saveDir == null || !saveDir.isDirectory()) {
            throw new IOException("Save folder not found for packaging");
        }
        File descFile = new File(saveDir, "descriptor.xml");
        File campFile = new File(saveDir, "campaign.xml");
        boolean gzipped = false;
        if (!campFile.isFile()) {
            campFile = new File(saveDir, "campaign.xml.gz");
            gzipped = true;
        }
        if (!descFile.isFile() || !campFile.isFile()) {
            throw new IOException("Incomplete save folder: " + saveDir.getAbsolutePath());
        }
        byte[] descBytes = Files.readAllBytes(descFile.toPath());
        byte[] campBytes = Files.readAllBytes(campFile.toPath());
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(65536, campBytes.length / 4));
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.setLevel(Deflater.DEFAULT_COMPRESSION);
            zos.putNextEntry(new ZipEntry("descriptor.xml"));
            zos.write(descBytes);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry(gzipped ? "campaign.xml.gz" : "campaign.xml"));
            zos.write(campBytes);
            zos.closeEntry();
        }
        byte[] zipBytes = baos.toByteArray();
        if (zipBytes.length == 0 || zipBytes.length > SaveTransferState.MAX_SAVE_BYTES) {
            throw new IOException("Packaged save exceeds transfer limit: " + zipBytes.length + " bytes");
        }
        String fp;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(zipBytes);
            fp = HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (Exception ex) {
            throw new IOException("SHA-256 unavailable", ex);
        }
        String seed = sector != null && sector.getSeedString() != null ? sector.getSeedString() : "";
        return new PackagedSave(zipBytes, fp, seed);
    }

    public String computeWorldFingerprint() {
        if (sector == null) return "";
        try {
            long sHash = computeStructureHash(sector);
            long rHash = computeRelationsHash(sector);
            long cHash = computeColonyHash(sector);
            long eHash = computeEconomyHash(sector);
            return "S:" + hex8(sHash) + "|R:" + hex8(rHash) + "|C:" + hex8(cHash) + "|E:" + hex8(eHash);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public String getStatusSummary() {
        if (!isActive()) {
            return "Campaign: INACTIVE";
        }
        String date = sector.getClock() != null ? sector.getClock().getDateString() : "?";
        String seed = sector.getSeedString() != null ? sector.getSeedString() : "";
        int systems = sector.getStarSystems() != null ? sector.getStarSystems().size() : 0;
        int markets = (sector.getEconomy() != null && sector.getEconomy().getMarketsCopy() != null)
                ? sector.getEconomy().getMarketsCopy().size() : 0;
        float credits = (sector.getPlayerFleet() != null && sector.getPlayerFleet().getCargo() != null)
                ? sector.getPlayerFleet().getCargo().getCredits().get() : 0f;
        return "Campaign: ACTIVE (" + loadedSaveName + ") | Date=" + date
                + " | Paused=" + paused + " | Fast=" + fastForward
                + " | Seed=" + seed + " | Systems=" + systems
                + " | Markets=" + markets + " | SharedCredits=" + Math.round(credits);
    }

    private static String validateSaveName(String raw) throws IOException {
        String name = raw != null ? raw.trim() : "";
        if (name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\") || name.contains(":")) {
            throw new IOException("Invalid save directory name: " + raw);
        }
        return name;
    }

    private static List<MarketAPI> sortedValidMarkets(SectorAPI sec) {
        List<MarketAPI> list = new ArrayList<>();
        if (sec.getEconomy() == null || sec.getEconomy().getMarketsCopy() == null) return list;
        for (MarketAPI m : sec.getEconomy().getMarketsCopy()) {
            if (m == null || m.isPlanetConditionMarketOnly() || m.isHidden()) continue;
            if (m.getId() == null || m.getId().isEmpty()) continue;
            list.add(m);
        }
        list.sort(Comparator.comparing(MarketAPI::getId));
        return list;
    }

    private static long computeStructureHash(SectorAPI sec) {
        long h = FNV_OFFSET;
        h = fnvStr(h, sec.getSeedString());
        if (sec.getStarSystems() != null) {
            List<StarSystemAPI> systems = new ArrayList<>(sec.getStarSystems());
            systems.sort(Comparator.comparing(s -> s != null && s.getId() != null ? s.getId() : ""));
            for (StarSystemAPI sys : systems) {
                if (sys == null || sys.getId() == null || sys.getId().startsWith("ssmp_shadow_mirror_")) continue;
                h = fnvStr(h, sys.getId());
                int pCount = sys.getPlanets() != null ? sys.getPlanets().size() : 0;
                h = fnvInt(h, pCount);
            }
        }
        for (MarketAPI m : sortedValidMarkets(sec)) {
            h = fnvStr(h, m.getId());
        }
        return h;
    }

    private static long computeRelationsHash(SectorAPI sec) {
        long h = FNV_OFFSET;
        if (sec.getAllFactions() == null) return h;
        List<FactionAPI> factions = new ArrayList<>(sec.getAllFactions());
        factions.sort(Comparator.comparing(f -> f != null && f.getId() != null ? f.getId() : ""));
        for (FactionAPI f : factions) {
            if (f == null || f.getId() == null) continue;
            h = fnvStr(h, f.getId());
            h = fnvInt(h, Math.round(f.getRelationship(Factions.PLAYER) * 100f));
        }
        Set<String> marketFactions = new HashSet<>();
        for (MarketAPI m : sortedValidMarkets(sec)) {
            if (m.getFactionId() != null && !m.getFactionId().isEmpty()) {
                marketFactions.add(m.getFactionId());
            }
        }
        List<String> sortedMf = new ArrayList<>(marketFactions);
        Collections.sort(sortedMf);
        for (int i = 0; i < sortedMf.size(); i++) {
            FactionAPI fi = sec.getFaction(sortedMf.get(i));
            if (fi == null) continue;
            for (int j = i + 1; j < sortedMf.size(); j++) {
                String fjId = sortedMf.get(j);
                h = fnvStr(h, sortedMf.get(i));
                h = fnvStr(h, fjId);
                h = fnvInt(h, Math.round(fi.getRelationship(fjId) * 100f));
            }
        }
        return h;
    }

    private static long computeColonyHash(SectorAPI sec) {
        long h = FNV_OFFSET;
        for (MarketAPI m : sortedValidMarkets(sec)) {
            h = fnvStr(h, m.getId());
            h = fnvStr(h, m.getFactionId());
            h = fnvInt(h, m.getSize());
            h = fnvInt(h, m.isPlayerOwned() ? 1 : 0);
            if (m.getIndustries() != null && !m.getIndustries().isEmpty()) {
                List<String> indIds = new ArrayList<>();
                for (Industry ind : m.getIndustries()) {
                    if (ind != null && ind.getId() != null) indIds.add(ind.getId());
                }
                Collections.sort(indIds);
                for (String id : indIds) {
                    h = fnvStr(h, id);
                }
            }
        }
        return h;
    }

    private static long computeEconomyHash(SectorAPI sec) {
        long h = FNV_OFFSET;
        for (MarketAPI m : sortedValidMarkets(sec)) {
            h = fnvStr(h, m.getId());
            if (m.getAllCommodities() == null || m.getAllCommodities().isEmpty()) continue;
            List<CommodityOnMarketAPI> comms = new ArrayList<>(m.getAllCommodities());
            comms.sort(Comparator.comparing(c -> c != null && c.getId() != null ? c.getId() : ""));
            for (CommodityOnMarketAPI c : comms) {
                if (c == null || c.getId() == null) continue;
                h = fnvStr(h, c.getId());
                h = fnvInt(h, Math.round(c.getStockpile() / 5f));
            }
        }
        return h;
    }

    private static long fnvByte(long h, int b) {
        return (h ^ (b & 0xFFL)) * FNV_PRIME;
    }

    private static long fnvInt(long h, int val) {
        h = fnvByte(h, val);
        h = fnvByte(h, val >>> 8);
        h = fnvByte(h, val >>> 16);
        h = fnvByte(h, val >>> 24);
        return h;
    }

    private static long fnvStr(long h, String s) {
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                h = fnvByte(h, c);
                h = fnvByte(h, c >>> 8);
            }
        }
        return fnvByte(h, 0xFF);
    }

    private static String hex8(long v) {
        return String.format("%08X", (int) (v & 0xFFFFFFFFL));
    }

    private static Object handleObjectMethod(Object proxy, Method method, Object[] args, String label) {
        if (method.getDeclaringClass() != Object.class) return NOT_OBJECT_METHOD;
        String name = method.getName();
        if ("toString".equals(name)) return label;
        if ("hashCode".equals(name)) return System.identityHashCode(proxy);
        if ("equals".equals(name)) return args != null && args.length == 1 && proxy == args[0];
        return null;
    }

    private static Object smartDefaultFor(Class<?> rt, Map<Class<?>, Object> stubCache) {
        if (rt == null || rt == void.class) return null;
        if (rt.isPrimitive()) return defaultFor(rt);
        if (rt == String.class) return "";
        if (rt == List.class) return new ArrayList<>();
        if (rt == Map.class) return new LinkedHashMap<>();
        if (rt.isEnum() || rt.isArray()) return null;

        if (stubCache.containsKey(rt)) {
            return stubCache.get(rt);
        }

        if (rt.isInterface()) {
            Object proxy = Proxy.newProxyInstance(
                    rt.getClassLoader(),
                    new Class<?>[]{ rt },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object p, Method m, Object[] a) {
                            Object objRes = handleObjectMethod(p, m, a, "proxy:" + rt.getSimpleName());
                            if (objRes != NOT_OBJECT_METHOD) return objRes;
                            if ("isShowingDialog".equals(m.getName())) return Boolean.FALSE;
                            return smartDefaultFor(m.getReturnType(), stubCache);
                        }
                    }
            );
            stubCache.put(rt, proxy);
            return proxy;
        }

        Object instance = null;
        try {
            Constructor<?> ctor = rt.getDeclaredConstructor();
            ctor.setAccessible(true);
            instance = ctor.newInstance();
        } catch (Throwable ctorEx) {
            try {
                instance = unsafeAllocate(rt);
            } catch (Throwable ignored) {
            }
        }
        stubCache.put(rt, instance);
        return instance;
    }

    private static Object unsafeAllocate(Class<?> cls) throws Exception {
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
        return alloc.invoke(unsafe, cls);
    }

    private static Object defaultFor(Class<?> rt) {
        if (rt == null || rt == void.class) return null;
        if (rt == boolean.class) return Boolean.FALSE;
        if (rt == byte.class) return (byte) 0;
        if (rt == short.class) return (short) 0;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == float.class) return 0f;
        if (rt == double.class) return 0d;
        if (rt == char.class) return '\0';
        return null;
    }
}

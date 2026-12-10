package ssmp.client.campaign;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class WorldFingerprint {
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private WorldFingerprint() {}

    static String compute(SectorAPI sector) {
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

    static boolean isValid(String fp) {
        if (fp == null || fp.isEmpty()) return false;
        String[] parts = fp.split("\\|");
        return parts.length == 4
                && parts[0].startsWith("S:")
                && parts[1].startsWith("R:")
                && parts[2].startsWith("C:")
                && parts[3].startsWith("E:");
    }

    static boolean hasStructuralDrift(String hostFp, String localFp) {
        if (!isValid(hostFp) || !isValid(localFp)) return false;
        String[] h = hostFp.split("\\|");
        String[] l = localFp.split("\\|");
        return !h[0].equals(l[0]) || !h[1].equals(l[1]) || !h[2].equals(l[2]);
    }

    static boolean hasHardDrift(String hostFp, String localFp) {
        if (!isValid(hostFp) || !isValid(localFp)) return false;
        String[] h = hostFp.split("\\|");
        String[] l = localFp.split("\\|");
        return !h[0].equals(l[0]) || !h[2].equals(l[2]);
    }

    static String hardDriftLabel(String hostFp, String localFp) {
        if (!isValid(hostFp) || !isValid(localFp)) return "";
        String[] h = hostFp.split("\\|");
        String[] l = localFp.split("\\|");
        List<String> diffs = new ArrayList<>();
        if (!h[0].equals(l[0])) diffs.add("星域结构(S)");
        if (!h[2].equals(l[2])) diffs.add("殖民归属(C)");
        return diffs.isEmpty() ? "" : String.join("、", diffs);
    }

    static String diffSummary(String hostFp, String localFp) {
        if (!isValid(hostFp)) return "等待服务端广播世界指纹...";
        if (!isValid(localFp)) return "正在计算本机世界指纹...";
        if (hostFp.equals(localFp)) return "四段完全一致（全星域状态同步正常）";
        String[] h = hostFp.split("\\|");
        String[] l = localFp.split("\\|");
        List<String> diffs = new ArrayList<>();
        if (!h[0].equals(l[0])) diffs.add("星域结构(S)");
        if (!h[1].equals(l[1])) diffs.add("派系关系(R)");
        if (!h[2].equals(l[2])) diffs.add("殖民归属(C)");
        if (!h[3].equals(l[3])) diffs.add("市场经济(E)");
        if (diffs.isEmpty()) return "四段完全一致（全星域状态同步正常）";
        return "漂移项：" + String.join("、", diffs);
    }

    private static List<MarketAPI> sortedValidMarkets(SectorAPI sector) {
        List<MarketAPI> list = new ArrayList<>();
        if (sector.getEconomy() == null || sector.getEconomy().getMarketsCopy() == null) return list;
        for (MarketAPI m : sector.getEconomy().getMarketsCopy()) {
            if (m == null || m.isPlanetConditionMarketOnly() || m.isHidden()) continue;
            if (m.getId() == null || m.getId().isEmpty()) continue;
            list.add(m);
        }
        list.sort(Comparator.comparing(MarketAPI::getId));
        return list;
    }

    private static long computeStructureHash(SectorAPI sector) {
        long h = FNV_OFFSET;
        h = fnvStr(h, sector.getSeedString());
        if (sector.getStarSystems() != null) {
            List<StarSystemAPI> systems = new ArrayList<>(sector.getStarSystems());
            systems.sort(Comparator.comparing(s -> s != null && s.getId() != null ? s.getId() : ""));
            for (StarSystemAPI sys : systems) {
                if (sys == null || sys.getId() == null) continue;
                h = fnvStr(h, sys.getId());
                int pCount = sys.getPlanets() != null ? sys.getPlanets().size() : 0;
                h = fnvInt(h, pCount);
            }
        }
        for (MarketAPI m : sortedValidMarkets(sector)) {
            h = fnvStr(h, m.getId());
        }
        return h;
    }

    private static long computeRelationsHash(SectorAPI sector) {
        long h = FNV_OFFSET;
        if (sector.getAllFactions() == null) return h;
        List<FactionAPI> factions = new ArrayList<>(sector.getAllFactions());
        factions.sort(Comparator.comparing(f -> f != null && f.getId() != null ? f.getId() : ""));
        for (FactionAPI f : factions) {
            if (f == null || f.getId() == null) continue;
            h = fnvStr(h, f.getId());
            h = fnvInt(h, Math.round(f.getRelationship(Factions.PLAYER) * 100f));
        }
        Set<String> marketFactions = new HashSet<>();
        for (MarketAPI m : sortedValidMarkets(sector)) {
            if (m.getFactionId() != null && !m.getFactionId().isEmpty()) {
                marketFactions.add(m.getFactionId());
            }
        }
        List<String> sortedMf = new ArrayList<>(marketFactions);
        Collections.sort(sortedMf);
        for (int i = 0; i < sortedMf.size(); i++) {
            FactionAPI fi = sector.getFaction(sortedMf.get(i));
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

    private static long computeColonyHash(SectorAPI sector) {
        long h = FNV_OFFSET;
        for (MarketAPI m : sortedValidMarkets(sector)) {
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

    private static long computeEconomyHash(SectorAPI sector) {
        long h = FNV_OFFSET;
        for (MarketAPI m : sortedValidMarkets(sector)) {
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
}
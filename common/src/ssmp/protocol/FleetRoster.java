package ssmp.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class FleetRoster {
    public static final float MAP_HALF_WIDTH = 10000f;
    public static final float MAP_HALF_HEIGHT = 16000f;
    public static final int DEFAULT_PORT = 25565;
    public static final int PROTOCOL_VERSION = 22;
    public static final short PACKET_MAGIC = 0x5353;
    public static final int SHIPS_PER_PLAYER = 3;
    public boolean campaignMode;
    public int campaignBundleId;
    public float mapHalfWidth = MAP_HALF_WIDTH;
    public float mapHalfHeight = MAP_HALF_HEIGHT;
    public CampaignBattleBundle campaignBundle;
    public final List<ShipSpecEntry> ships = new ArrayList<>();

    public static final class ShipSpecEntry {
        public final int shipId, teamId, ownerId, slot;
        public final String variantId, shipName, memberId;
        public final float spawnX, spawnY, spawnFacing;

        public ShipSpecEntry(int shipId, int teamId, int ownerId, int slot, String variantId, float x, float y) {
            this(shipId, teamId, ownerId, slot, variantId, "", variantId.replace('_', ' '), x, y, teamId == 0 ? 90f : 270f);
        }

        public ShipSpecEntry(int shipId, int teamId, int ownerId, int slot, String variantId,
                             String memberId, String shipName, float x, float y, float facing) {
            this.shipId = shipId;
            this.teamId = teamId;
            this.ownerId = ownerId;
            this.slot = slot;
            this.variantId = variantId;
            this.memberId = memberId == null ? "" : memberId;
            this.shipName = (shipName == null || shipName.isEmpty()) ? variantId.replace('_', ' ') : shipName;
            this.spawnX = x;
            this.spawnY = y;
            this.spawnFacing = facing;
        }
    }

    public ShipSpecEntry getByShipId(int id) {
        return id > 0 && id <= ships.size() ? ships.get(id - 1) : null;
    }

    public ShipSpecEntry ownedSlot(int owner, int slot) {
        for (ShipSpecEntry ship : ships) if (ship.ownerId == owner && ship.slot == slot) return ship;
        return null;
    }

    public void addPlayer(int owner, int team, String[] variants, int start, int teamShips) {
        int columns = Math.min(21, Math.max(3, (int) Math.ceil(Math.sqrt(teamShips * 2f))));
        for (int slot = 0; slot < SHIPS_PER_PLAYER; slot++) {
            int index = start + slot;
            int column = index % columns;
            int offset = (column + 1) / 2;
            float x = (column % 2 == 0 ? offset : -offset) * 850f;
            float y = -1450f - index / columns * 760f;
            ships.add(new ShipSpecEntry(ships.size() + 1, team, owner, slot, variants[slot],
                    team == 0 ? x : -x, team == 0 ? y : -y));
        }
    }

    public static FleetRoster fromCampaignBundle(int bundleId, CampaignBattleBundle bundle, Map<Integer, Integer> ownerByShipId) {
        FleetRoster r = new FleetRoster();
        r.campaignMode = true;
        r.campaignBundleId = bundleId;
        r.mapHalfWidth = bundle.mapHalfWidth;
        r.mapHalfHeight = bundle.mapHalfHeight;
        r.campaignBundle = bundle;
        int slotA = 0;
        int slotB = 0;
        for (CampaignBattleBundle.MemberData m : bundle.members) {
            int owner = 0;
            if (m.teamId == 0 && ownerByShipId != null) {
                Integer claimed = ownerByShipId.get(m.shipId);
                if (claimed != null) owner = claimed;
            }
            int slot = (m.teamId == 0) ? slotA++ : slotB++;
            String variantId = (m.variant != null && m.variant.variantId != null && !m.variant.variantId.isEmpty())
                    ? m.variant.variantId
                    : (m.variant != null ? m.variant.hullId : "unknown");
            r.ships.add(new ShipSpecEntry(
                    m.shipId,
                    m.teamId,
                    owner,
                    slot & 0x7F,
                    variantId,
                    m.memberId,
                    m.shipName,
                    m.spawnX,
                    m.spawnY,
                    m.spawnFacing
            ));
        }
        return r;
    }
}

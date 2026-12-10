package ssmp.protocol;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class ShadowMarketState {
    public static final byte ITEM_COMMODITY = 0;
    public static final byte ITEM_WEAPON = 1;
    public static final byte ITEM_FIGHTER = 2;
    public static final byte ITEM_SPECIAL = 3;

    public static final byte TX_NATIVE_SYNC = 8;

    public static final int MAX_TX_ITEMS = 96;
    public static final int MAX_TX_SHIPS = 24;

    private ShadowMarketState() {}

    public static final class ItemEntry {
        public byte kind;
        public String itemId = "";
        public String specialParam = "";
        public float quantity;
        public float buyPrice;
        public float sellPrice;
        public boolean illegal;

        public void encode(ByteBuffer buf) {
            buf.put(kind);
            NetProtocol.writeString(buf, itemId);
            NetProtocol.writeString(buf, specialParam);
            buf.putFloat(quantity);
            buf.putFloat(buyPrice);
            buf.putFloat(sellPrice);
            buf.put((byte) (illegal ? 1 : 0));
        }

        public static ItemEntry decode(ByteBuffer buf) {
            ItemEntry e = new ItemEntry();
            e.kind = buf.get();
            e.itemId = NetProtocol.readString(buf);
            e.specialParam = NetProtocol.readString(buf);
            e.quantity = buf.getFloat();
            e.buyPrice = buf.getFloat();
            e.sellPrice = buf.getFloat();
            if (!Float.isFinite(e.quantity) || !Float.isFinite(e.buyPrice) || !Float.isFinite(e.sellPrice)) {
                throw new IllegalArgumentException("Non-finite float in Market ItemEntry");
            }
            e.illegal = buf.get() != 0;
            return e;
        }
    }

    public static final class MarketTx {
        public int fromPlayerId;
        public String fromPlayerName = "";
        public int locationSeq;
        public String entityId = "";
        public String submarketId = "";
        public byte txType;
        public final List<ItemEntry> items = new ArrayList<>();
        public final List<String> shipUids = new ArrayList<>();

        public void encode(ByteBuffer buf) {
            buf.putInt(fromPlayerId);
            NetProtocol.writeString(buf, fromPlayerName);
            buf.putInt(locationSeq);
            NetProtocol.writeString(buf, entityId);
            NetProtocol.writeString(buf, submarketId);
            buf.put(txType);
            int iCount = Math.min(MAX_TX_ITEMS, items.size());
            buf.putShort((short) iCount);
            for (int i = 0; i < iCount; i++) {
                items.get(i).encode(buf);
            }
            int sCount = Math.min(MAX_TX_SHIPS, shipUids.size());
            buf.putShort((short) sCount);
            for (int i = 0; i < sCount; i++) {
                NetProtocol.writeString(buf, shipUids.get(i));
            }
        }

        public static MarketTx decode(ByteBuffer buf) {
            MarketTx tx = new MarketTx();
            tx.fromPlayerId = buf.getInt();
            tx.fromPlayerName = NetProtocol.readString(buf);
            tx.locationSeq = buf.getInt();
            tx.entityId = NetProtocol.readString(buf);
            tx.submarketId = NetProtocol.readString(buf);
            tx.txType = buf.get();
            int iCount = buf.getShort() & 0xFFFF;
            if (iCount > MAX_TX_ITEMS) throw new IllegalArgumentException("Tx item count exceeds limit");
            for (int i = 0; i < iCount; i++) {
                tx.items.add(ItemEntry.decode(buf));
            }
            int sCount = buf.getShort() & 0xFFFF;
            if (sCount > MAX_TX_SHIPS) throw new IllegalArgumentException("Tx ship count exceeds limit");
            for (int i = 0; i < sCount; i++) {
                tx.shipUids.add(NetProtocol.readString(buf));
            }
            return tx;
        }
    }
}

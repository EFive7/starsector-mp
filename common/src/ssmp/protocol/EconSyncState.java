package ssmp.protocol;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class EconSyncState {
    public static final int MAX_MARKETS_PER_PACKET = 128;
    public static final int MAX_COMMODITIES_PER_MARKET = 64;
    public static final float MAX_STOCKPILE = 1_000_000_000f;

    private EconSyncState() {}

    public static final class CommodityStock {
        public String commodityId = "";
        public float stockpile;
    }

    public static final class MarketDelta {
        public String marketId = "";
        public final List<CommodityStock> commodities = new ArrayList<>();
    }

    public static final class EconDeltaPacket {
        public int targetPlayerId;
        public int seq;
        public boolean fullSync;
        public final List<MarketDelta> markets = new ArrayList<>();

        public void encode(ByteBuffer buf) {
            buf.putInt(targetPlayerId);
            buf.putInt(seq);
            buf.put((byte) (fullSync ? 1 : 0));
            int marketCount = Math.min(MAX_MARKETS_PER_PACKET, markets.size());
            buf.putShort((short) marketCount);
            for (int i = 0; i < marketCount; i++) {
                MarketDelta m = markets.get(i);
                NetProtocol.writeString(buf, m.marketId);
                int comCount = Math.min(MAX_COMMODITIES_PER_MARKET, m.commodities.size());
                buf.put((byte) comCount);
                for (int j = 0; j < comCount; j++) {
                    CommodityStock cs = m.commodities.get(j);
                    NetProtocol.writeString(buf, cs.commodityId);
                    float stock = cs.stockpile;
                    if (!Float.isFinite(stock) || stock < 0f) stock = 0f;
                    else if (stock > MAX_STOCKPILE) stock = MAX_STOCKPILE;
                    buf.putFloat(stock);
                }
            }
        }

        public static EconDeltaPacket decode(ByteBuffer buf) {
            EconDeltaPacket pkt = new EconDeltaPacket();
            pkt.targetPlayerId = buf.getInt();
            pkt.seq = buf.getInt();
            pkt.fullSync = buf.get() != 0;
            int marketCount = buf.getShort() & 0xFFFF;
            if (marketCount > MAX_MARKETS_PER_PACKET) {
                throw new IllegalArgumentException("Econ market count exceeds limit: " + marketCount);
            }
            for (int i = 0; i < marketCount; i++) {
                MarketDelta m = new MarketDelta();
                m.marketId = NetProtocol.readString(buf);
                int comCount = buf.get() & 0xFF;
                if (comCount > MAX_COMMODITIES_PER_MARKET) {
                    throw new IllegalArgumentException("Econ commodity count exceeds limit: " + comCount);
                }
                for (int j = 0; j < comCount; j++) {
                    CommodityStock cs = new CommodityStock();
                    cs.commodityId = NetProtocol.readString(buf);
                    cs.stockpile = buf.getFloat();
                    if (!Float.isFinite(cs.stockpile) || cs.stockpile < 0f || cs.stockpile > MAX_STOCKPILE) {
                        throw new IllegalArgumentException("Invalid stockpile in EconDeltaPacket: " + cs.stockpile);
                    }
                    m.commodities.add(cs);
                }
                pkt.markets.add(m);
            }
            return pkt;
        }
    }
}
package ssmp.client;

import java.nio.ByteBuffer;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.WorldSnapshot;

public final class LatencyPlaybackChecks {
    private static final long SECOND = 1_000_000_000L;
    private static final long PERIOD = SECOND / 30;

    public static void main(String[] args) throws Exception {
        for (int rtt : new int[]{30, 60, 120}) checkClock(rtt);
        checkBurst();
    }

    private static void checkClock(int rtt) {
        CombatPlaybackClock clock = new CombatPlaybackClock();
        clock.recordRtt(rtt);
        long cursor = Long.MIN_VALUE;
        for (int tick = 0; tick <= 120; tick++) {
            long now = SECOND + tick * SECOND / 60;
            if ((tick & 1) == 0 && !clock.accept(tick, 60, now)) throw new AssertionError("Rejected fresh tick");
            long next = clock.commit(clock.nextCursor(now, PERIOD), now, Long.MAX_VALUE);
            if (next <= cursor) throw new AssertionError("Playback stopped on a steady link");
            cursor = next;
        }
        int expected = rtt == 30 ? 50 : rtt == 60 ? 67 : 100;
        if (clock.targetMs() != expected) throw new AssertionError("Stable buffer for RTT " + rtt);
        long late = SECOND * 3 + 200_000_000L;
        clock.accept(122, 60, late);
        clock.accept(124, 60, late);
        if (clock.latestSample() != SECOND + 124 * SECOND / 60) throw new AssertionError("TCP burst collapsed tick spacing");
        if (clock.accept(124, 60, late)) throw new AssertionError("Accepted tick twice");
        long next = clock.commit(clock.nextCursor(late, PERIOD), late, Long.MAX_VALUE);
        if (next < cursor || clock.targetMs() <= expected) throw new AssertionError("Jitter recovery rewound playback or missed burst");
        for (int i = 1; i <= 60; i++) {
            long now = late + i * SECOND / 60;
            next = clock.commit(clock.nextCursor(now, PERIOD), now, Long.MAX_VALUE);
        }
        if (next > clock.latestSample() + 65_000_000L) throw new AssertionError("Unlimited extrapolation");
    }

    private static void checkBurst() throws Exception {
        MpClientNetwork network = new MpClientNetwork(new MpClientConfig());
        network.attachPresentation();
        var receive = MpClientNetwork.class.getDeclaredMethod("handleIncoming", ByteBuffer.class, long.class, long.class);
        receive.setAccessible(true);
        long now = System.nanoTime();
        long origin = now - SECOND;
        ByteBuffer wire = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);
        NetProtocol.JoinAck ack = new NetProtocol.JoinAck();
        ack.battleEpoch = 4;
        NetProtocol.encodeJoinAck(wire, ack);
        receive.invoke(network, wire.flip(), 0L, origin);
        for (int tick = 1; tick <= 36; tick++) {
            WorldSnapshot snap = new WorldSnapshot();
            snap.battleEpoch = 4;
            snap.tick = tick;
            snap.animationOnly = (tick & 1) == 0;
            snap.missilesComplete = !snap.animationOnly;
            var damage = new WorldSnapshot.DamageEvent();
            damage.eventId = tick;
            damage.hullX = 7f;
            damage.hullY = -12f;
            snap.damageEvents.add(damage);
            var state = new WorldSnapshot.ShipState();
            state.shipId = 1;
            var weapon = new WorldSnapshot.WeaponState();
            weapon.flags = WorldSnapshot.WPN_IS_BEAM;
            weapon.animationFrame = (short) (tick % 4);
            state.weapons.add(weapon);
            snap.ships.add(state);
            wire.clear();
            NetProtocol.encodeSnapshot(wire, snap, 1, 1, null);
            receive.invoke(network, wire.flip(), 0L, origin + (tick - 1L) * SECOND / 60);
        }
        if (network.getLatestSnapshot().tick != 35) throw new AssertionError("A partial update replaced the full fleet");
        int count = 0;
        int last = 0;
        long deadline = System.nanoTime() + SECOND * 2;
        while (count < 36 && System.nanoTime() < deadline) {
            MpClientNetwork.BattleUpdate batch = network.drainBattleUpdate();
            if (last == 0 && batch.live.size() != 36) throw new AssertionError("Local feedback waited for playback");
            if (batch.snapshots.size() > 12) throw new AssertionError("Unbounded pose workload");
            for (WorldSnapshot snap : batch.snapshots) {
                if (snap.tick != ++last) throw new AssertionError("Animation frame skipped");
                var weapon = snap.ships.get(0).weapons.get(0);
                if (weapon.flags != WorldSnapshot.WPN_IS_BEAM || weapon.animationFrame != last % 4) throw new AssertionError("Weapon animation changed");
            }
            for (MpClientNetwork.CombatEvents events : batch.events) {
                var hit = events.damage.get(0);
                if (hit.eventId != ++count || hit.hullX != 7f || hit.hullY != -12f) throw new AssertionError("Impact lost or mirrored twice");
            }
            if (count < 36) Thread.sleep(4L);
        }
        if (count != 36 || last != 36) throw new AssertionError("Presentation backlog did not drain");
    }
}

package ssmp.protocol;

import java.util.ArrayList;
import java.util.List;

public final class RoomState {
    public static final byte WAITING = 0, SELECTING = 1, IN_BATTLE = 2, CAMPAIGN_CLAIM = 3;
    public static final byte JOIN_A = 1, JOIN_B = 2, START = 3, CONFIRM = 4, SURRENDER = 5,
            CLAIM_SHIP = 6, CAMPAIGN_LAUNCH = 7, CAMPAIGN_ABORT = 8;
    public int epoch;
    public byte phase;
    public int hostId;
    public int campaignHostId;
    public int campaignBundleId;
    public String message = "";
    public final List<Member> members = new ArrayList<>();
    public final List<ClaimableShip> claimableShips = new ArrayList<>();

    public static final class Member {
        public int id;
        public String name;
        public byte team;
        public boolean ready;
    }

    public static final class ClaimableShip {
        public int shipId;
        public String shipName = "";
        public String hullId = "";
        public int claimedByPlayerId;
        public boolean flagship;
    }

    public Member member(int id) {
        for (Member m : members) if (m.id == id) return m;
        return null;
    }

    public boolean bothTeamsPresent() {
        boolean a = false, b = false;
        for (Member m : members) {
            if (m.team == 0) a = true;
            if (m.team == 1) b = true;
        }
        return a && b;
    }
}

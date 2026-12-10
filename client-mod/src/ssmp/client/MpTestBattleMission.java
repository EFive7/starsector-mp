package ssmp.client;

import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.mission.FleetSide;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.api.mission.MissionDefinitionPlugin;
import ssmp.protocol.FleetRoster;

public final class MpTestBattleMission implements MissionDefinitionPlugin {
    @Override
    public void defineMission(MissionDefinitionAPI api) {
        api.initFleet(FleetSide.PLAYER, "TeamA", FleetGoal.ATTACK, false);
        api.initFleet(FleetSide.ENEMY, "TeamB", FleetGoal.ATTACK, false);

        api.setFleetTagline(FleetSide.PLAYER, "Team A · 玩家自选舰队");
        api.setFleetTagline(FleetSide.ENEMY, "Team B · 玩家自选舰队");
        api.addBriefingItem("按 F1、F2、F3 分别切换到自己的第 1、2、3 艘舰船。");

        api.addToFleet(FleetSide.PLAYER, "shrike_Attack",       FleetMemberType.SHIP, "联机任务入口",     true);
        api.addToFleet(FleetSide.ENEMY,  "hammerhead_Balanced", FleetMemberType.SHIP, "联机任务入口", true);

        api.initMap(
                -FleetRoster.MAP_HALF_WIDTH, FleetRoster.MAP_HALF_WIDTH,
                -FleetRoster.MAP_HALF_HEIGHT, FleetRoster.MAP_HALF_HEIGHT
        );

        api.addPlugin(new MpCombatClientPlugin());
    }
}

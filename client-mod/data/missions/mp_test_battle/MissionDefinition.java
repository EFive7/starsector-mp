package data.missions.mp_test_battle;

import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.api.mission.MissionDefinitionPlugin;
import ssmp.client.MpTestBattleMission;

public class MissionDefinition implements MissionDefinitionPlugin {
    public void defineMission(MissionDefinitionAPI api) {
        new MpTestBattleMission().defineMission(api);
    }
}

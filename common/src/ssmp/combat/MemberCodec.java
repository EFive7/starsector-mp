package ssmp.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import com.fs.starfarer.api.loading.WeaponGroupType;
import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ssmp.protocol.CampaignBattleBundle;

public final class MemberCodec {
    private MemberCodec() {}

    public static CampaignBattleBundle.MemberData captureShip(int shipId, byte teamId, ShipAPI ship, FleetMemberAPI member) {
        CampaignBattleBundle.MemberData d = new CampaignBattleBundle.MemberData();
        d.shipId = shipId;
        d.teamId = teamId;
        d.memberId = member.getId() != null ? member.getId() : "";
        d.shipName = member.getShipName() != null ? member.getShipName() : (ship.getName() != null ? ship.getName() : "");
        d.personalityOverride = member.getPersonalityOverride() != null ? member.getPersonalityOverride() : "";
        d.flagship = member.isFlagship();
        d.ally = member.isAlly() || ship.isAlly();
        d.spawnX = ship.getLocation().x;
        d.spawnY = ship.getLocation().y;
        d.spawnFacing = ship.getFacing();
        float maxHp = Math.max(1f, ship.getMaxHitpoints());
        d.hullFraction = Math.max(0.01f, Math.min(1f, ship.getHitpoints() / maxHp));
        float cr = ship.getCurrentCR();
        if (cr <= 0.001f && member.getRepairTracker() != null) {
            cr = member.getRepairTracker().getCR();
        }
        if (cr <= 0.001f) {
            cr = ship.getCRAtDeployment();
        }
        if (cr <= 0.001f) {
            cr = 0.7f;
        }
        d.cr = Math.max(0f, Math.min(1f, cr));
        d.variant = captureVariant(member.getVariant());
        d.captain = capturePerson(member.getCaptain());
        return d;
    }

    public static CampaignBattleBundle.MemberData captureFleetMember(
            int shipId, byte teamId, FleetMemberAPI member,
            float spawnX, float spawnY, float spawnFacing, boolean ally) {
        CampaignBattleBundle.MemberData d = new CampaignBattleBundle.MemberData();
        d.shipId = shipId;
        d.teamId = teamId;
        d.memberId = member.getId() != null ? member.getId() : "";
        d.shipName = member.getShipName() != null ? member.getShipName() : "";
        d.personalityOverride = member.getPersonalityOverride() != null ? member.getPersonalityOverride() : "";
        d.flagship = member.isFlagship();
        d.ally = ally || member.isAlly();
        d.spawnX = spawnX;
        d.spawnY = spawnY;
        d.spawnFacing = spawnFacing;
        float hull = member.getStatus() != null ? member.getStatus().getHullFraction() : 1f;
        if (!Float.isFinite(hull)) hull = 1f;
        d.hullFraction = Math.max(0.01f, Math.min(1f, hull));
        float cr = member.getRepairTracker() != null ? member.getRepairTracker().getCR() : 0.7f;
        if (!Float.isFinite(cr) || cr <= 0.001f) cr = 0.7f;
        d.cr = Math.max(0f, Math.min(1f, cr));
        d.variant = captureVariant(member.getVariant());
        d.captain = capturePerson(member.getCaptain());
        return d;
    }

    public static CampaignBattleBundle.VariantData captureVariant(ShipVariantAPI v) {
        if (v == null) return null;
        CampaignBattleBundle.VariantData d = new CampaignBattleBundle.VariantData();
        d.hullId = v.getHullSpec() != null ? v.getHullSpec().getHullId() : "";
        d.variantId = v.getHullVariantId() != null ? v.getHullVariantId() : "";
        d.displayName = v.getDisplayName() != null ? v.getDisplayName() : "";
        d.fluxVents = Math.max(0, v.getNumFluxVents());
        d.fluxCapacitors = Math.max(0, v.getNumFluxCapacitors());

        List<String> weaponSlots = v.getNonBuiltInWeaponSlots();
        if (weaponSlots != null) {
            for (String slot : weaponSlots) {
                String wid = v.getWeaponId(slot);
                if (wid != null && !wid.isEmpty()) {
                    d.weapons.put(slot, wid);
                }
            }
        }

        List<WeaponGroupSpec> groups = v.getWeaponGroups();
        if (groups != null) {
            for (WeaponGroupSpec g : groups) {
                CampaignBattleBundle.WeaponGroupData gd = new CampaignBattleBundle.WeaponGroupData();
                gd.typeOrdinal = (byte) (g.getType() != null ? g.getType().ordinal() : 0);
                gd.autofire = g.isAutofireOnByDefault();
                if (g.getSlots() != null) gd.slots.addAll(g.getSlots());
                d.weaponGroups.add(gd);
            }
        }

        Set<String> sModSet = v.getSMods() != null ? v.getSMods() : Set.of();
        Set<String> sBuiltInSet = v.getSModdedBuiltIns() != null ? v.getSModdedBuiltIns() : Set.of();
        Set<String> permaSet = v.getPermaMods() != null ? v.getPermaMods() : Set.of();
        Set<String> suppressedSet = v.getSuppressedMods() != null ? v.getSuppressedMods() : Set.of();
        Collection<String> nonBuiltIn = v.getNonBuiltInHullmods();

        for (String m : sModSet) d.sMods.add(m);
        for (String m : sBuiltInSet) d.sModdedBuiltIns.add(m);
        for (String m : permaSet) {
            if (!sModSet.contains(m)) d.permaMods.add(m);
        }
        if (nonBuiltIn != null) {
            for (String m : nonBuiltIn) {
                if (!permaSet.contains(m) && !sModSet.contains(m)) d.regularMods.add(m);
            }
        }
        for (String m : suppressedSet) d.suppressedMods.add(m);

        List<String> wings = v.getWings();
        if (wings != null) {
            for (int i = 0; i < wings.size(); i++) {
                String wingId = v.getWingId(i);
                d.wings.add(wingId != null ? wingId : "");
            }
        }

        List<String> modSlots = v.getModuleSlots();
        if (modSlots != null) {
            for (String slot : modSlots) {
                ShipVariantAPI mv = v.getModuleVariant(slot);
                if (mv != null) {
                    d.modules.put(slot, captureVariant(mv));
                }
            }
        }
        return d;
    }

    public static CampaignBattleBundle.PersonData capturePerson(PersonAPI p) {
        if (p == null) return null;
        boolean hasSkills = false;
        MutableCharacterStatsAPI stats = p.getStats();
        if (stats != null && stats.getSkillsCopy() != null) {
            for (MutableCharacterStatsAPI.SkillLevelAPI sl : stats.getSkillsCopy()) {
                if (sl != null && sl.getSkill() != null && sl.getLevel() > 0f) {
                    hasSkills = true;
                    break;
                }
            }
        }
        if (p.isDefault() && !hasSkills && !p.isAICore()) return null;

        CampaignBattleBundle.PersonData d = new CampaignBattleBundle.PersonData();
        if (p.getName() != null) {
            d.firstName = p.getName().getFirst() != null ? p.getName().getFirst() : "";
            d.lastName = p.getName().getLast() != null ? p.getName().getLast() : "";
            d.genderOrdinal = (byte) (p.getName().getGender() != null ? p.getName().getGender().ordinal() : FullName.Gender.ANY.ordinal());
        }
        if (p.getPersonalityAPI() != null && p.getPersonalityAPI().getId() != null) {
            d.personalityId = p.getPersonalityAPI().getId();
        }
        d.aiCoreId = p.getAICoreId() != null ? p.getAICoreId() : "";
        if (stats != null) {
            d.level = Math.max(1, stats.getLevel());
            if (stats.getSkillsCopy() != null) {
                for (MutableCharacterStatsAPI.SkillLevelAPI sl : stats.getSkillsCopy()) {
                    if (sl != null && sl.getSkill() != null && sl.getLevel() > 0f) {
                        d.skills.put(sl.getSkill().getId(), sl.getLevel());
                    }
                }
            }
        }
        return d;
    }

    public static ShipVariantAPI rebuildVariant(CampaignBattleBundle.VariantData d) {
        ShipHullSpecAPI hull = Global.getSettings().getHullSpec(d.hullId);
        if (hull == null) throw new IllegalStateException("Unknown hull spec: " + d.hullId);
        String vid = (d.variantId != null && !d.variantId.isEmpty()) ? d.variantId : d.hullId + "_mp";
        ShipVariantAPI v = Global.getSettings().createEmptyVariant(vid, hull);
        v.setSource(VariantSource.REFIT);
        if (d.displayName != null && !d.displayName.isEmpty()) v.setVariantDisplayName(d.displayName);
        v.setNumFluxVents(d.fluxVents);
        v.setNumFluxCapacitors(d.fluxCapacitors);

        for (String m : d.suppressedMods) v.addSuppressedMod(m);
        for (String m : d.permaMods) v.addPermaMod(m, false);
        for (String m : d.sMods) v.addPermaMod(m, true);
        for (String m : d.sModdedBuiltIns) {
            if (!v.getSModdedBuiltIns().contains(m)) v.getSModdedBuiltIns().add(m);
        }
        for (String m : d.regularMods) v.addMod(m);

        for (Map.Entry<String, String> e : d.weapons.entrySet()) {
            if (e.getValue() != null && !e.getValue().isEmpty()) {
                v.addWeapon(e.getKey(), e.getValue());
            }
        }

        for (int i = 0; i < d.wings.size(); i++) {
            String w = d.wings.get(i);
            if (w != null && !w.isEmpty()) v.setWingId(i, w);
        }

        WeaponGroupType[] types = WeaponGroupType.values();
        for (CampaignBattleBundle.WeaponGroupData gd : d.weaponGroups) {
            WeaponGroupType t = (gd.typeOrdinal >= 0 && gd.typeOrdinal < types.length)
                    ? types[gd.typeOrdinal] : WeaponGroupType.LINKED;
            WeaponGroupSpec wg = new WeaponGroupSpec(t);
            wg.setAutofireOnByDefault(gd.autofire);
            for (String slot : gd.slots) wg.addSlot(slot);
            v.addWeaponGroup(wg);
        }

        for (Map.Entry<String, CampaignBattleBundle.VariantData> e : d.modules.entrySet()) {
            if (e.getValue() != null) {
                v.setModuleVariant(e.getKey(), rebuildVariant(e.getValue()));
            }
        }
        return v;
    }

    public static PersonAPI rebuildPerson(CampaignBattleBundle.PersonData d) {
        if (d == null) return null;
        PersonAPI p = Global.getSettings().createPerson();
        FullName.Gender[] genders = FullName.Gender.values();
        FullName.Gender g = (d.genderOrdinal >= 0 && d.genderOrdinal < genders.length)
                ? genders[d.genderOrdinal] : FullName.Gender.ANY;
        p.setName(new FullName(d.firstName != null ? d.firstName : "", d.lastName != null ? d.lastName : "", g));
        if (d.personalityId != null && !d.personalityId.isEmpty()) p.setPersonality(d.personalityId);
        if (d.aiCoreId != null && !d.aiCoreId.isEmpty()) p.setAICoreId(d.aiCoreId);
        MutableCharacterStatsAPI stats = p.getStats();
        if (stats != null) {
            stats.setSkipRefresh(true);
            stats.setLevel(Math.max(1, d.level));
            for (Map.Entry<String, Float> e : d.skills.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0f) {
                    stats.setSkillLevel(e.getKey(), e.getValue());
                }
            }
            stats.setSkipRefresh(false);
            if (Global.getSector() != null) {
                stats.refreshCharacterStatsEffects();
            }
        }
        return p;
    }

    public static FleetMemberAPI rebuildMember(CampaignBattleBundle.MemberData d, PersonAPI fleetCommander) {
        ShipVariantAPI variant = rebuildVariant(d.variant);
        FleetMemberAPI member = Global.getSettings().createFleetMember(FleetMemberType.SHIP, variant);
        member.setOwner(d.teamId == 0 ? 0 : 1);
        if (d.memberId != null && !d.memberId.isEmpty()) member.setId(d.memberId);
        if (d.shipName != null && !d.shipName.isEmpty()) member.setShipName(d.shipName);
        member.setFlagship(d.flagship, false);
        member.setAlly(d.ally);
        if (d.personalityOverride != null && !d.personalityOverride.isEmpty()) {
            member.setPersonalityOverride(d.personalityOverride);
        }
        PersonAPI captain = rebuildPerson(d.captain);
        if (captain != null) member.setCaptain(captain);
        if (fleetCommander != null) member.setFleetCommanderForStats(fleetCommander, null);
        float cr = d.cr > 0.001f ? Math.min(1f, d.cr) : 0.7f;
        member.getRepairTracker().setMothballed(false);
        member.getRepairTracker().setCrashMothballed(false);
        member.getRepairTracker().setCR(cr);
        member.getStatus().setHullFraction(Math.max(0.01f, Math.min(1f, d.hullFraction)));
        member.updateStats();
        float crew = Math.max(member.getMinCrew(), member.getNeededCrew());
        if (crew <= 0f && member.getHullSpec() != null) {
            crew = member.getHullSpec().getMinCrew();
        }
        if (crew > 0f) {
            member.getCrewComposition().setCrew(crew);
        }
        return member;
    }

    public static void validateSingleTeamRosterBundle(CampaignBattleBundle bundle) throws IOException {
        if (bundle == null || bundle.members.isEmpty()) throw new IOException("Empty roster bundle");
        int expectedId = 1;
        for (CampaignBattleBundle.MemberData m : bundle.members) {
            if (m.shipId != expectedId++) throw new IOException("Invalid ship id in roster bundle");
            if (m.teamId != 0) throw new IOException("Invalid team id in roster bundle");
            validateVariant(m.variant);
            validatePerson(m.captain);
        }
        validatePerson(bundle.teamACommander);
    }

    public static void validateVanillaBundle(CampaignBattleBundle bundle) throws IOException {
        if (bundle == null || bundle.members.isEmpty()) throw new IOException("Empty campaign bundle");
        boolean hasA = false, hasB = false;
        int expectedId = 1;
        for (CampaignBattleBundle.MemberData m : bundle.members) {
            if (m.shipId != expectedId++) throw new IOException("Invalid ship id in campaign bundle");
            if (m.teamId == 0) hasA = true;
            else if (m.teamId == 1) hasB = true;
            else throw new IOException("Invalid team id in campaign bundle");
            validateVariant(m.variant);
            validatePerson(m.captain);
        }
        if (!hasA || !hasB) throw new IOException("Campaign bundle requires both sides");
        validatePerson(bundle.teamACommander);
        validatePerson(bundle.teamBCommander);
    }

    private static void validateVariant(CampaignBattleBundle.VariantData v) throws IOException {
        if (v == null || v.hullId == null || Global.getSettings().getHullSpec(v.hullId) == null) {
            throw new IOException("Unknown vanilla hull: " + (v == null ? "null" : v.hullId));
        }
        if (v.fluxVents < 0 || v.fluxVents > 200 || v.fluxCapacitors < 0 || v.fluxCapacitors > 200) {
            throw new IOException("Invalid flux vents/capacitors in campaign bundle");
        }
        for (String w : v.weapons.values()) {
            if (w != null && !w.isEmpty() && Global.getSettings().getWeaponSpec(w) == null) {
                throw new IOException("Unknown vanilla weapon: " + w);
            }
        }
        validateHullMods(v.regularMods);
        validateHullMods(v.permaMods);
        validateHullMods(v.sMods);
        validateHullMods(v.sModdedBuiltIns);
        validateHullMods(v.suppressedMods);
        for (String wing : v.wings) {
            if (wing != null && !wing.isEmpty() && Global.getSettings().getFighterWingSpec(wing) == null) {
                throw new IOException("Unknown vanilla wing: " + wing);
            }
        }
        for (CampaignBattleBundle.VariantData sub : v.modules.values()) {
            validateVariant(sub);
        }
    }

    private static void validateHullMods(List<String> mods) throws IOException {
        for (String m : mods) {
            if (m != null && !m.isEmpty() && Global.getSettings().getHullModSpec(m) == null) {
                throw new IOException("Unknown vanilla hullmod: " + m);
            }
        }
    }

    private static void validatePerson(CampaignBattleBundle.PersonData p) throws IOException {
        if (p == null) return;
        if (p.level < 0 || p.level > 50) {
            throw new IOException("Invalid commander level in campaign bundle");
        }
        for (Map.Entry<String, Float> e : p.skills.entrySet()) {
            String skill = e.getKey();
            Float val = e.getValue();
            if (Global.getSettings().getSkillSpec(skill) == null) {
                throw new IOException("Unknown vanilla skill: " + skill);
            }
            if (val == null || !Float.isFinite(val) || val < 0f || val > 10f) {
                throw new IOException("Invalid skill level in campaign bundle: " + skill);
            }
        }
    }
}

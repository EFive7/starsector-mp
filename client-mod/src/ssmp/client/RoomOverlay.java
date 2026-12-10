package ssmp.client;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.RoomState;
import ssmp.protocol.VanillaShips;

final class RoomOverlay {
    private static final int W = 820, H = 490, PAGE = 6;
    private static final Color TEXT = new Color(229, 238, 242), MUTED = new Color(159, 184, 194), AQUA = new Color(119, 227, 215);
    private static final String SMALL = "graphics/fonts/insignia15LTaa.fnt", LARGE = "graphics/fonts/insignia21LTaa.fnt";
    private final Map<String, LabelAPI> fonts = new HashMap<>();
    private final Map<String, String> titles = new HashMap<>();
    private final List<String> available = new ArrayList<>(), filtered = new ArrayList<>();
    private final String[] chosen = new String[3];
    private final List<Button> buttons = new ArrayList<>();

    private int epoch = -1, pilot = -1, slot, page, claimPage, memberPage, focus;
    private boolean searching;
    private long submittedNs;
    private String query = "";
    private float originX, originY, scale;
    private boolean shadowClientOverlay;
    private Runnable abortCampaignCallback;

    void setAbortCampaignCallback(Runnable callback) {
        this.abortCampaignCallback = callback;
    }

    void setShadowClientOverlay(boolean enabled) {
        this.shadowClientOverlay = enabled;
    }
    private static final class Button {
        final String id, title;
        final int x, y, w, h;
        final boolean enabled, selected;

        Button(String id, String title, int x, int y, int w, int h, boolean enabled, boolean selected) {
            this.id = id;
            this.title = title;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.enabled = enabled;
            this.selected = selected;
        }

        boolean contains(float px, float py) { return px >= x && px <= x + w && py >= y && py <= y + h; }
    }

    void reset() {
        epoch = -1;
        pilot = -1;
        clearDraft();
    }

    private void clearDraft() {
        Arrays.fill(chosen, null);
        query = "";
        submittedNs = 0;
        slot = page = claimPage = focus = memberPage = 0;
        searching = false;
        filter();
    }

    private boolean editingFleet(RoomState room, RoomState.Member self) {
        return room.phase == RoomState.SELECTING && self.team >= 0 && !self.ready
                && (submittedNs == 0 || System.nanoTime() - submittedNs > 8_000_000_000L);
    }

    private void filter() {
        filtered.clear();
        String key = query.toLowerCase(Locale.ROOT);
        for (String id : available) {
            if (id.toLowerCase(Locale.ROOT).contains(key) || titles.get(id).toLowerCase(Locale.ROOT).contains(key)) filtered.add(id);
        }
        page = 0;
    }

    private void loadShips() {
        if (!available.isEmpty()) return;
        for (String id : VanillaShips.VARIANTS) {
            if (!Global.getSettings().doesVariantExist(id)) continue;
            ShipVariantAPI v = Global.getSettings().getVariant(id);
            titles.put(id, v.getHullSpec().getHullName() + " · " + v.getDisplayName());
            available.add(id);
        }
        filter();
    }

    private void add(String id, String title, int x, int y, int w, int h, boolean enabled, boolean selected) {
        buttons.add(new Button(id, title, x, y, w, h, enabled, selected));
    }

    private void layout(MpClientNetwork net) {
        float sw = Global.getSettings().getScreenWidth(), sh = Global.getSettings().getScreenHeight();
        scale = Math.min(1f, Math.min(sw / (W + 20f), sh / (H + 20f)));
        originX = (sw - W * scale) / 2f;
        originY = (sh - H * scale) / 2f;
        buttons.clear();
        NetProtocol.JoinAck ack = net.getJoinAck();
        RoomState room = net.getRoom();
        if (ack == null || room == null || room.epoch != ack.battleEpoch) return;
        if (epoch != room.epoch || pilot != ack.playerId) {
            clearDraft();
            epoch = room.epoch;
            pilot = ack.playerId;
        }
        RoomState.Member self = room.member(pilot);
        if (self == null) return;
        if (room.phase == RoomState.WAITING) {
            add("a", "加入 Team A", 398, 246, 186, 54, true, self.team == 0);
            add("b", "加入 Team B", 598, 246, 186, 54, true, self.team == 1);
            if (pilot == room.hostId) add("start", "开始游戏", 398, 100, 386, 48, room.bothTeamsPresent(), true);
        } else if (room.phase == RoomState.CAMPAIGN_CLAIM) {
            int maxClaimPage = Math.max(0, (room.claimableShips.size() - 1) / PAGE);
            claimPage = Math.min(claimPage, maxClaimPage);
            for (int i = 0; i < PAGE && claimPage * PAGE + i < room.claimableShips.size(); i++) {
                RoomState.ClaimableShip cs = room.claimableShips.get(claimPage * PAGE + i);
                String tag = cs.claimedByPlayerId == pilot ? " [我]"
                        : cs.claimedByPlayerId > 0 ? " [" + memberName(room, cs.claimedByPlayerId) + "]"
                        : " [AI]";
                String prefix = cs.flagship ? "★ " : "";
                String hullName = Global.getSettings().getHullSpec(cs.hullId) != null
                        ? Global.getSettings().getHullSpec(cs.hullId).getHullName() : cs.hullId;
                boolean canClaim = cs.claimedByPlayerId == 0 || cs.claimedByPlayerId == pilot;
                add("claim:" + cs.shipId + ":" + cs.hullId,
                        prefix + cs.shipName + " (" + hullName + ")" + tag,
                        370, 343 - i * 40, 414, 34, canClaim, cs.claimedByPlayerId == pilot);
            }
            add("claimPrev", "上一页", 370, 82, 110, 32, claimPage > 0, false);
            add("claimNext", "下一页", 674, 82, 110, 32, (claimPage + 1) * PAGE < room.claimableShips.size(), false);
            add("spectate", "取消认领 / 观战", 32, 82, 308, 36, true, self.team < 0);
            if (pilot == room.campaignHostId) {
                add("campaignLaunch", "开始合战", 32, 130, 308, 44, true, true);
                add("campaignAbort", "取消本次战局（返回大地图）", 32, 20, 220, 32, true, false);
            } else if (shadowClientOverlay && abortCampaignCallback != null) {
                add("shadowLeave", "返回大地图", 32, 20, 200, 32, true, false);
            }
        } else if (editingFleet(room, self)) {
            loadShips();
            for (int i = 0; i < chosen.length; i++) {
                add("slot" + i, (i + 1) + "    " + (chosen[i] == null ? "选择舰船" : titles.get(chosen[i])),
                        32, 294 - i * 66, 308, 54, true, slot == i);
            }
            add("search", query.isEmpty() ? "搜索舰名或装配 ID" : query, 370, 365, 414, 34, true, searching);
            for (int i = 0; i < PAGE && page * PAGE + i < filtered.size(); i++) {
                String id = filtered.get(page * PAGE + i);
                add("pick:" + id, titles.get(id), 370, 323 - i * 38, 414, 34, true, id.equals(chosen[slot]));
            }
            add("prev", "上一页", 370, 82, 110, 32, page > 0, false);
            add("next", "下一页", 674, 82, 110, 32, (page + 1) * PAGE < filtered.size(), false);
            add("confirm", "确认三艘舰船", 32, 82, 308, 44, Arrays.asList(chosen).indexOf(null) < 0, true);
        }
        if (room.phase == RoomState.SELECTING && pilot == room.hostId) add("cancel", "取消部署", 32, 20, 134, 32, true, false);
        int perPage = room.phase == RoomState.CAMPAIGN_CLAIM ? 6 : 8;
        memberPage = Math.min(memberPage, Math.max(0, room.members.size() - 1) / perPage);
        if (!editingFleet(room, self) && room.members.size() > perPage) {
            if (room.phase == RoomState.CAMPAIGN_CLAIM) {
                add("membersPrev", "上页", 220, 369, 54, 24, memberPage > 0, false);
                add("membersNext", "下页", 282, 369, 54, 24, (memberPage + 1) * perPage < room.members.size(), false);
            } else {
                add("membersPrev", "上一页", 32, 70, 134, 32, memberPage > 0, false);
                add("membersNext", "下一页", 178, 70, 134, 32, (memberPage + 1) * perPage < room.members.size(), false);
            }
        }
    }

    void input(MpClientNetwork net, List<InputEventAPI> events) {
        layout(net);
        for (InputEventAPI event : events) {
            if (event.isConsumed()) continue;
            if (event.isLMBDownEvent()) {
                float x = (event.getX() - originX) / scale, y = (event.getY() - originY) / scale;
                for (int i = 0; i < buttons.size(); i++) {
                    Button b = buttons.get(i);
                    if (b.contains(x, y)) {
                        focus = i;
                        activate(net, b);
                        break;
                    }
                }
            } else if (event.isKeyDownEvent()) {
                int key = event.getEventValue();
                if (key == Keyboard.KEY_TAB && !buttons.isEmpty()) {
                    searching = false;
                    int dir = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT) ? -1 : 1;
                    focus = Math.floorMod(focus + dir, buttons.size());
                } else if (key == Keyboard.KEY_RETURN && focus < buttons.size()) {
                    activate(net, buttons.get(focus));
                } else if (searching) {
                    char c = event.getEventChar();
                    if (key == Keyboard.KEY_BACK && !query.isEmpty()) query = query.substring(0, query.length() - 1);
                    else if (key == Keyboard.KEY_ESCAPE) searching = false;
                    else if ((Character.isLetterOrDigit(c) || c == '_' || c == ' ') && query.length() < 40) query += c;
                    filter();
                }
            }
            event.consume();
            if (event.isLMBDownEvent() || event.isKeyDownEvent()) layout(net);
        }
    }

    private void activate(MpClientNetwork net, Button b) {
        if (!b.enabled) return;
        searching = b.id.equals("search");
        if (b.id.startsWith("slot")) slot = b.id.charAt(4) - '0';
        else if (b.id.startsWith("pick:")) {
            chosen[slot] = b.id.substring(5);
            for (int i = 1; i <= 3; i++) {
                int next = (slot + i) % 3;
                if (chosen[next] == null) { slot = next; break; }
            }
        } else if (b.id.startsWith("claim:")) {
            int secondColon = b.id.indexOf(':', 6);
            int shipId = Integer.parseInt(b.id.substring(6, secondColon));
            net.sendClaimShip(epoch, shipId);
        } else switch (b.id) {
            case "a" -> net.sendRoomAction(epoch, RoomState.JOIN_A, null);
            case "b" -> net.sendRoomAction(epoch, RoomState.JOIN_B, null);
            case "start" -> net.sendRoomAction(epoch, RoomState.START, null);
            case "cancel" -> net.sendResetRequest();
            case "spectate" -> net.sendClaimShip(epoch, 0);
            case "campaignLaunch" -> net.sendRoomAction(epoch, RoomState.CAMPAIGN_LAUNCH, null);
            case "campaignAbort" -> {
                net.sendRoomAction(epoch, RoomState.CAMPAIGN_ABORT, null);
                if (abortCampaignCallback != null) abortCampaignCallback.run();
            }
            case "shadowLeave" -> {
                if (abortCampaignCallback != null) abortCampaignCallback.run();
            }
            case "claimPrev" -> claimPage--;
            case "claimNext" -> claimPage++;
            case "confirm" -> {
                submittedNs = System.nanoTime();
                net.sendRoomAction(epoch, RoomState.CONFIRM, chosen);
            }
            case "prev" -> page--;
            case "next" -> page++;
            case "membersPrev" -> memberPage--;
            case "membersNext" -> memberPage++;
            default -> {}
        }
    }

    private void label(String text, int x, int y, int width, Color color, boolean heading) {
        String font = heading ? LARGE : SMALL;
        LabelAPI l = fonts.get(font);
        if (l == null) {
            l = Global.getSettings().createLabel("", font);
            fonts.put(font, l);
        }
        if (text == null) return;
        String shown = text;
        if (l.computeTextWidth(text) > width) {
            int end = text.length();
            while (end > 0 && l.computeTextWidth(text.substring(0, end) + "…") > width) end--;
            shown = text.substring(0, end) + "…";
        }
        l.setText(shown);
        l.setColor(color);
        l.getPosition().setSize(width, heading ? 29 : 21).setLocation(x, y);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        l.render(1f);
    }

    private void rect(int x, int y, int w, int h, float r, float g, float b) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        ServerConnectOverlay.fillRect(x, y, w, h, r, g, b, 1f);
    }

    void render(MpClientNetwork net) {
        layout(net);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            ServerConnectOverlay.fillRect(0, 0, Global.getSettings().getScreenWidth(), Global.getSettings().getScreenHeight(), .015f, .033f, .05f, .95f);
            GL11.glTranslatef(originX, originY, 0);
            GL11.glScalef(scale, scale, 1);
            rect(0, 0, W, H, .055f, .095f, .125f);
            rect(0, H - 3, W, 3, .29f, .74f, .69f);
            RoomState room = net.getRoom();
            RoomState.Member self = room == null ? null : room.member(pilot);
            String title = room != null && room.phase == RoomState.CAMPAIGN_CLAIM ? "战役合战 · 认领战舰"
                    : room != null && room.phase == RoomState.SELECTING ? "舰队部署" : "联机候场室";
            label(title, 32, 429, 480, TEXT, true);
            if (room == null || self == null) {
                label(net.getLastError() == null ? "正在连接服务器…" : "正在重新连接 · " + net.getLastError(), 32, 345, 750, MUTED, false);
            } else if (room.phase == RoomState.CAMPAIGN_CLAIM) {
                label("己方舰长   /   " + room.members.size(), 32, 372, 310, AQUA, false);
                for (int i = memberPage * 6; i < Math.min(room.members.size(), (memberPage + 1) * 6); i++) {
                    RoomState.Member m = room.members.get(i);
                    int y = 334 - (i % 6) * 28;
                    String claimedName = claimedShipName(room, m.id);
                    label((m.id == room.campaignHostId ? "发起 · " : "") + m.name + (m.id == pilot ? "（我）" : ""), 32, y, 165, TEXT, false);
                    label(claimedName, 200, y, 145, AQUA, false);
                }
                label("点选右侧战舰认领掌舵，其余由 AI 接管", 370, 386, 414, AQUA, false);
                label((claimPage + 1) + " / " + Math.max(1, (room.claimableShips.size() + PAGE - 1) / PAGE), 553, 86, 108, MUTED, false);
                if (pilot != room.campaignHostId) {
                    boolean selfHasShip = false;
                    boolean anyUnclaimed = false;
                    for (RoomState.ClaimableShip cs : room.claimableShips) {
                        if (cs.claimedByPlayerId == pilot) selfHasShip = true;
                        else if (cs.claimedByPlayerId == 0) anyUnclaimed = true;
                    }
                    String leaderName = memberName(room, room.campaignHostId);
                    String waitHint = (!selfHasShip && !anyUnclaimed)
                            ? ("战舰均已被认领（当前观战），等待 " + leaderName + " 开始战局")
                            : ("等待 " + leaderName + " 点击「开始合战」");
                    label(waitHint, 32, 140, 320, MUTED, false);
                }
                if (!room.message.isEmpty()) label(room.message, 32, 48, 748, AQUA, false);
            } else {
                if (room.phase == RoomState.SELECTING) {
                    int confirmed = 0, total = 0;
                    for (RoomState.Member member : room.members) {
                        if (member.team < 0) continue;
                        total++;
                        if (member.ready) confirmed++;
                    }
                    label("已确认   " + confirmed + " / " + total, 662, 432, 134, AQUA, false);
                }
                boolean picking = editingFleet(room, self);
                if (picking) {
                    label("我的舰队   /   " + team(self.team), 32, 365, 310, AQUA, false);
                    label("点选槽位可替换，第一艘为旗舰", 32, 135, 310, MUTED, false);
                    label((page + 1) + " / " + Math.max(1, (filtered.size() + PAGE - 1) / PAGE), 553, 86, 108, MUTED, false);
                    if (filtered.isEmpty()) label("没有匹配的装配", 382, 319, 350, MUTED, false);
                } else {
                    label("房间成员   /   " + room.members.size(), 32, 372, 330, AQUA, false);
                    for (int i = memberPage * 8; i < Math.min(room.members.size(), (memberPage + 1) * 8); i++) {
                        RoomState.Member m = room.members.get(i);
                        int y = 334 - (i % 8) * 32;
                        label((m.id == room.hostId ? "房主 · " : "") + m.name + (m.id == pilot ? "（我）" : ""), 32, y, 205, TEXT, false);
                        label(team(m.team) + (m.ready ? " ✓" : ""), 245, y, 125, MUTED, false);
                    }
                    String status = room.phase == RoomState.WAITING ? "选择阵营"
                            : self.ready ? "舰队已确认" : self.team < 0 ? "本轮观战" : "正在提交舰队…";
                    label(status, 398, 340, 386, TEXT, true);
                    String detail = room.phase == RoomState.SELECTING ? "所有参战玩家确认后进入战斗" :
                            !room.bothTeamsPresent() ? "等待双方就位（或等待战役战局载入）" : self.id == room.hostId ? "双方已就位，可以开始选船" : "等待房主开始游戏";
                    label(detail, 398, 286, 386, MUTED, false);
                }
                if (!room.message.isEmpty()) label(room.message, 32, 48, 748, AQUA, false);
            }
            for (int i = 0; i < buttons.size(); i++) {
                Button b = buttons.get(i);
                rect(b.x, b.y, b.w, b.h, .075f, b.selected ? .29f : .16f, b.selected ? .29f : .20f);
                int inset = 12;
                if (b.id.startsWith("pick:") || b.id.startsWith("claim:")) {
                    String hullId;
                    if (b.id.startsWith("pick:")) {
                        hullId = Global.getSettings().getVariant(b.id.substring(5)).getHullSpec().getHullId();
                    } else {
                        hullId = b.id.substring(b.id.indexOf(':', 6) + 1);
                    }
                    if (Global.getSettings().getHullSpec(hullId) != null) {
                        SpriteAPI sprite = Global.getSettings().getSprite(Global.getSettings().getHullSpec(hullId).getSpriteName());
                        if (sprite != null) {
                            float ratio = 28f / Math.max(1f, Math.max(sprite.getWidth(), sprite.getHeight()));
                            float x = b.x + 23, y = b.y + b.h / 2f, w = sprite.getWidth() * ratio / 2, h = sprite.getHeight() * ratio / 2;
                            GL11.glEnable(GL11.GL_TEXTURE_2D);
                            sprite.renderWithCorners(x-w,y-h,x-w,y+h,x+w,y+h,x+w,y-h);
                        }
                        inset = 46;
                    }
                }
                label(b.title, b.x + inset, b.y + (b.h - 21) / 2, b.w - inset - 7, b.enabled ? TEXT : MUTED, false);
                if (i == focus || b.selected) {
                    GL11.glDisable(GL11.GL_TEXTURE_2D);
                    ServerConnectOverlay.strokeRect(b.x, b.y, b.w, b.h, 1.5f, .35f, .78f, .73f, .9f);
                }
            }
            label("Tab 切换控件    Enter 确认    F10 连接 / 离开", 32, 16, 754, MUTED, false);
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    private static String team(int team) { return team < 0 ? "未选队" : team == 0 ? "Team A" : "Team B"; }

    private static String memberName(RoomState room, int playerId) {
        RoomState.Member m = room.member(playerId);
        return m != null ? m.name : ("#" + playerId);
    }

    private static String claimedShipName(RoomState room, int playerId) {
        for (RoomState.ClaimableShip cs : room.claimableShips) {
            if (cs.claimedByPlayerId == playerId) return cs.shipName;
        }
        return "观战";
    }
}

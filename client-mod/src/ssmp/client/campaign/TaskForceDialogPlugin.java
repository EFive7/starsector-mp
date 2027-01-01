package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import java.awt.Color;
import java.util.List;
import java.util.Map;
import ssmp.client.MpClientConfig;
import ssmp.protocol.ShadowCampaignState;

final class TaskForceDialogPlugin implements InteractionDialogPlugin {
    private static final String OPT_FRIEND_AUTO_PULL = "FRIEND_AUTO_PULL";
    private static final String OPT_FRIEND_JOIN = "FRIEND_JOIN";
    private static final String OPT_FRIEND_JOIN_BATTLE = "FRIEND_JOIN_BATTLE";
    private static final String OPT_FRIEND_JOIN_BATTLE_PREFIX = "FRIEND_JOIN_BATTLE:";
    private static final String OPT_OPEN_BOUNTY_BOARD = "OPEN_BOUNTY_BOARD";
    private static final String OPT_BOUNTY_REFRESH = "BOUNTY_REFRESH";
    private static final String OPT_BOUNTY_BACK = "BOUNTY_BACK";
    private static final String OPT_BOUNTY_ACCEPT_PREFIX = "BOUNTY_ACCEPT:";
    private static final String OPT_BOUNTY_DROP_PREFIX = "BOUNTY_DROP:";
    private static final String OPT_OPEN_SETTINGS = "OPEN_SETTINGS";
    private static final String OPT_OPEN_CHAT = "OPEN_CHAT";
    private static final String OPT_FRIEND_HOT_ALIGN = "FRIEND_HOT_ALIGN";
    private static final String OPT_FRIEND_QUICK_ALIGN = "FRIEND_QUICK_ALIGN";
    private static final String OPT_TOGGLE_AUTO_ALIGN = "TOGGLE_AUTO_ALIGN";
    private static final String OPT_STOP = "STOP_ALL";
    private static final String OPT_CLOSE = "CLOSE";

    private final CampaignShadowManager manager;
    private InteractionDialogAPI dialog;
    private String settingsFeedback = "";
    private boolean settingsFeedbackOk = true;
    private boolean showingBountyBoard = false;
    private int observedStateVer = -1;
    private int observedBountyVer = -1;
    private boolean observedConnected = false;

    TaskForceDialogPlugin(CampaignShadowManager manager) {
        this.manager = manager;
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        refreshMenu();
    }

    private void refreshMenu() {
        if (dialog == null) return;
        observedStateVer = manager.getStateVersion();
        observedBountyVer = manager.getSameSaveController().getBountyVersion();
        observedConnected = manager.isNetworkConnected();

        TextPanelAPI text = dialog.getTextPanel();
        OptionPanelAPI opts = dialog.getOptionPanel();
        text.clear();
        opts.clearOptions();

        MpClientConfig cfg = MpClientConfig.load();
        byte mode = manager.getMode();
        boolean connected = manager.isNetworkConnected();
        int rtt = (manager.getNetwork() != null && connected) ? manager.getNetwork().getRttMs() : -1;
        boolean hasPin = cfg.serverCertificateSha256 != null && !cfg.serverCertificateSha256.isEmpty();
        boolean hasToken = cfg.accessToken != null && !cfg.accessToken.isEmpty();
        String lastErr = (!connected && manager.getNetwork() != null) ? manager.getNetwork().getLastError() : null;

        text.addPara("SS-MP 联机控制台 · v0.3.0", Color.CYAN);
        text.addPara("服务器：" + cfg.serverHost + ":" + cfg.serverPort
                + " | 昵称：" + cfg.playerName
                + (rtt >= 0 ? " | 延迟：" + rtt + "ms" : ""));
        text.addPara("TLS 指纹：" + (hasPin ? "已固定" : "未配置(本机明文)")
                + " | 房间口令：" + (hasToken ? "已设置" : "未设")
                + " | 空闲自动热对齐：" + (cfg.autoHotAlign ? "开启" : "关闭"), Color.GRAY);
        if (lastErr != null && !lastErr.isEmpty() && mode != CampaignShadowManager.MODE_IDLE) {
            text.addPara("连接状态提示：" + lastErr, Color.ORANGE);
        }
        if (!settingsFeedback.isEmpty()) {
            text.addPara(settingsFeedback, settingsFeedbackOk ? Color.GREEN : Color.ORANGE);
            settingsFeedback = "";
        }

        if (mode == CampaignShadowManager.MODE_IDLE) {
            text.addPara("当前状态：单人离线。");
            String syncedSeed = FriendSameSaveController.readCommonMetaSeed();
            String curSeed = Global.getSector() != null && Global.getSector().getSeedString() != null
                    ? Global.getSector().getSeedString() : "";
            boolean friendDaemon = SameSaveAutoSyncBridge.isDaemonAlive("friend");
            if (friendDaemon) {
                text.addPara("后台自动同步守护：运行中（可 F7 一键拉取服务端共享存档并自动读档）", Color.GREEN);
            } else {
                text.addPara("提示：通过 start-coop-client.bat 或一键启动工具运行游戏可启用自动存档拉取守护。", Color.GRAY);
            }
            if (!syncedSeed.isEmpty() && syncedSeed.equals(curSeed)) {
                text.addPara("检测到当前存档与服务端共享存档种子一致！点击下方「接入 v0.3 专用无头服务端联机」即可立即加入。", Color.GREEN);
            } else {
                text.addPara("首次加入或服务端开新档后，请先点击下方「一键拉取服务端最新共享存档」自动同步并读档。", Color.GRAY);
            }
            opts.addOption("一键拉取服务端最新共享存档（自动同步并打开读档）", OPT_FRIEND_AUTO_PULL);
            opts.addOption("接入 v0.3 专用无头服务端联机", OPT_FRIEND_JOIN);
            opts.addOption("联机设置面板（修改服务器 / 昵称 / 指纹 / 口令）", OPT_OPEN_SETTINGS);
            opts.addOption("关闭", OPT_CLOSE);
            return;
        }

        if (manager.isFriendSameSaveActive()) {
            FriendSameSaveController sameSave = manager.getSameSaveController();
            ShadowCampaignState.ShadowTickData tick = sameSave.getLastTick();
            boolean indepWallet = sameSave.isIndependentWalletMode();
            text.addPara("当前身份：v0.3 专用无头服务端联机（" + (indepWallet ? "独立钱包" : "共享星币")
                    + " | 强攻中立：" + (sameSave.isServerAllowAttackNeutral() ? "允许" : "禁止")
                    + "） | 连接状态：" + (connected ? "已连入服务器" : "连接中..."),
                    connected ? Color.GREEN : Color.YELLOW);
            if (tick != null) {
                text.addPara("所在星域：" + sameSave.getCurrentLocationName()
                        + " | 服务端星历：" + tick.dateText
                        + " | 星币：" + Math.round(tick.credits) + " C");
                if (sameSave.hasTaskForce() && Global.getSector() != null && Global.getSector().getPlayerFleet() != null) {
                    text.addPara("特遣队状态：原生全星域自由驾驶 | 舰船："
                            + Global.getSector().getPlayerFleet().getFleetData().getNumMembers()
                            + " 艘 | 补给：" + (int) Global.getSector().getPlayerFleet().getCargo().getSupplies()
                            + " | 燃料：" + (int) Global.getSector().getPlayerFleet().getCargo().getFuel(), Color.CYAN);
                } else {
                    text.addPara("当前处于观战编队，正在等待服务端初始化特遣队。", Color.ORANGE);
                }
            } else {
                text.addPara("正在同步服务端实时宇宙状态与周边舰队...", Color.ORANGE);
            }
            text.addPara("操作提示：可100%使用原版大地图飞行、星门探索与跃迁、超空间滑流与 R 改装；点击敌对红名舰队可发起并发实时战局（不冻结大地图）；按 F6 可发聊天与 /bounty /who /battles /pay /respawn 指令。", Color.GRAY);
            String hostFp = sameSave.getHostWorldFp();
            String localFp = sameSave.getOrComputeLocalWorldFp(Global.getSector());
            String fpDiff = WorldFingerprint.diffSummary(hostFp, localFp);
            String hardDiff = sameSave.getLastHostWorldHardDrift(Global.getSector());
            boolean hasHardDrift = !hardDiff.isEmpty();
            boolean hasDrift = WorldFingerprint.hasStructuralDrift(hostFp, localFp);
            if (!hostFp.isEmpty() || !localFp.isEmpty()) {
                text.addPara("服务端世界指纹：" + (hostFp.isEmpty() ? "等待广播" : hostFp), Color.GRAY);
                text.addPara("本机世界指纹：" + (localFp.isEmpty() ? "计算中" : localFp), Color.GRAY);
                text.addPara("世界状态核对：" + fpDiff + " | 实时自动同步：市场 " + sameSave.getEconSyncCount()
                        + " 次 / 外交 " + sameSave.getRelSyncCount() + " 次",
                        hasHardDrift ? Color.ORANGE : (hasDrift ? Color.YELLOW : Color.CYAN));
            }
            if (showingBountyBoard) {
                text.addPara("服务端全服权威悬赏板（全服共享 · 击毁全额赏金 / 协战队友 +25% 奖励）", Color.ORANGE);
                List<FriendSameSaveController.BountyEntry> bounties = sameSave.getServerBounties();
                if (bounties.isEmpty()) {
                    text.addPara("当前暂无在榜悬赏目标，可点击下方刷新重新检索星域敌对舰队。", Color.GRAY);
                } else {
                    for (FriendSameSaveController.BountyEntry b : bounties) {
                        String statusTag = b.acceptedByMe ? " [已接取]" : "";
                        text.addPara("#" + b.bountyId + " " + b.targetName + statusTag
                                + " | 星域：" + b.locationName + " (" + Math.round(b.x) + ", " + Math.round(b.y) + ")"
                                + " | 规模：" + b.shipCount + " 舰 | 赏金：" + b.rewardCredits + " C"
                                + (b.acceptedCount > 0 ? (" | 接取人数：" + b.acceptedCount) : ""),
                                b.acceptedByMe ? Color.GREEN : Color.CYAN);
                        if (b.acceptedByMe) {
                            opts.addOption("放弃悬赏 #" + b.bountyId + "：" + b.targetName,
                                    OPT_BOUNTY_DROP_PREFIX + b.bountyId);
                        } else {
                            opts.addOption("接取悬赏 #" + b.bountyId + "：" + b.targetName + "（" + b.rewardCredits + " C）",
                                    OPT_BOUNTY_ACCEPT_PREFIX + b.bountyId);
                        }
                    }
                }
                opts.addOption("刷新全服悬赏目标与实时坐标", OPT_BOUNTY_REFRESH);
                opts.addOption("返回联机控制台", OPT_BOUNTY_BACK);
                return;
            }
            if (sameSave.isBgSaveDownloaded()) {
                text.addPara("【热对齐就绪】服务端最新共享存档（" + sameSave.getLatestHostSaveKb() + " KB）已后台自动下载到位，无需等待，点击下方即可立即读档重同步！", Color.GREEN);
            } else if (sameSave.hasNewHostSaveReady()) {
                text.addPara("【热对齐就绪】服务端刚刚发布了最新共享存档（" + sameSave.getLatestHostSaveKb() + " KB），点击下方即可直接拉取并读档！", Color.GREEN);
            } else if (hasHardDrift) {
                text.addPara("【需要对齐】检测到星域重大变更（" + hardDiff + "），可由服务端执行 campaign save 推送后热对齐。", Color.ORANGE);
            }
            List<FriendSameSaveController.BattleInviteEntry> invites = sameSave.getActiveInvites();
            if (invites.size() > 1) {
                text.addPara("当前共有 " + invites.size() + " 场并行的联机战局正在进行：", Color.ORANGE);
                for (FriendSameSaveController.BattleInviteEntry inv : invites) {
                    String roleSuffix = inv.mode == 1 ? "（我方发起）" : "（友军战局）";
                    opts.addOption("切入战局 #" + inv.encounterId + "：" + inv.title + roleSuffix,
                            OPT_FRIEND_JOIN_BATTLE_PREFIX + inv.encounterId);
                }
            } else if (sameSave.hasPendingBattleInvite()) {
                text.addPara("待命联机战局：" + sameSave.getPendingInviteTitle(), Color.ORANGE);
                opts.addOption("切入当前联机战场：" + sameSave.getPendingInviteTitle(), OPT_FRIEND_JOIN_BATTLE);
            }
            List<FriendSameSaveController.BountyEntry> bounties = sameSave.getServerBounties();
            int acceptedCount = sameSave.getAcceptedBountyCount();
            opts.addOption("服务端全服悬赏板（" + bounties.size() + " 项权威委托"
                    + (acceptedCount > 0 ? (" | 已接 " + acceptedCount + " 项") : "") + "）",
                    OPT_OPEN_BOUNTY_BOARD);
            if (sameSave.isBgSaveDownloaded() && manager.canSafeQuickLoadCoopSlot(Global.getSector())) {
                opts.addOption("【推荐】立即快速热对齐读档（一步到位，读完自动重连）", OPT_FRIEND_QUICK_ALIGN);
            }
            opts.addOption((sameSave.hasNewHostSaveReady() || hasHardDrift)
                    ? "【推荐】一键拉取服务端最新存档并打开读档界面"
                    : "手动拉取服务端最新存档并打开读档界面（仅在殖民/掉线重齐时需使用）", OPT_FRIEND_HOT_ALIGN);
            opts.addOption(cfg.autoHotAlign
                    ? "热对齐策略：当前【后台下完后空闲自动读档】（点击切换）"
                    : "热对齐策略：当前【后台自动下载 + 弹窗引导】（点击切换）", OPT_TOGGLE_AUTO_ALIGN);
            opts.addOption("全服聊天与斜杠指令 [F6]", OPT_OPEN_CHAT);
            opts.addOption("联机设置面板（修改服务器 / 昵称 / 指纹 / 口令）", OPT_OPEN_SETTINGS);
            opts.addOption("断开无头服务端联机", OPT_STOP);
            opts.addOption("返回大地图", OPT_CLOSE);
            return;
        }

        text.addPara("正在连接服务端并校验存档一致性...", Color.YELLOW);
        text.addPara("校验通过后将自动进入 v0.3 无头服务端全星域联机模式；若存档不一致请拉取服务端最新共享存档。", Color.GRAY);
        opts.addOption("取消连接", OPT_STOP);
        opts.addOption("返回", OPT_CLOSE);
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (optionData == null) return;
        String cmd = String.valueOf(optionData);
        if (OPT_OPEN_BOUNTY_BOARD.equals(cmd) && manager.isFriendSameSaveActive()) {
            showingBountyBoard = true;
            manager.getSameSaveController().sendBountyAction((byte) 0, 0);
            refreshMenu();
            return;
        }
        if (OPT_BOUNTY_BACK.equals(cmd)) {
            showingBountyBoard = false;
            refreshMenu();
            return;
        }
        if (OPT_BOUNTY_REFRESH.equals(cmd) && manager.isFriendSameSaveActive()) {
            manager.getSameSaveController().sendBountyAction((byte) 0, 0);
            refreshMenu();
            return;
        }
        if (cmd.startsWith(OPT_BOUNTY_ACCEPT_PREFIX) && manager.isFriendSameSaveActive()) {
            int bId = parseIntSafe(cmd.substring(OPT_BOUNTY_ACCEPT_PREFIX.length()), -1);
            if (bId > 0) manager.getSameSaveController().sendBountyAction((byte) 1, bId);
            refreshMenu();
            return;
        }
        if (cmd.startsWith(OPT_BOUNTY_DROP_PREFIX) && manager.isFriendSameSaveActive()) {
            int bId = parseIntSafe(cmd.substring(OPT_BOUNTY_DROP_PREFIX.length()), -1);
            if (bId > 0) manager.getSameSaveController().sendBountyAction((byte) 2, bId);
            refreshMenu();
            return;
        }
        if (OPT_OPEN_SETTINGS.equals(cmd)) {
            openSettingsDialog();
            return;
        }
        if (OPT_OPEN_CHAT.equals(cmd)) {
            openChatDialog();
            return;
        }
        if (OPT_FRIEND_QUICK_ALIGN.equals(cmd)) {
            String seed = manager.getSameSaveController().getBgDownloadedSeed();
            if (seed == null || seed.isEmpty()) {
                seed = FriendSameSaveController.readCommonMetaSeed();
            }
            manager.getSameSaveController().clearNewHostSaveReady();
            manager.prepareBeforeHotAlignLoad(Global.getSector());
            SameSaveAutoSyncBridge.armAutoJoinAfterLoad(seed);
            dialog.dismiss();
            if (Global.getSector() != null && Global.getSector().getCampaignUI() != null) {
                Global.getSector().getCampaignUI().quickLoad();
            }
            return;
        }
        if (OPT_FRIEND_HOT_ALIGN.equals(cmd)) {
            manager.getSameSaveController().clearNewHostSaveReady();
            manager.prepareBeforeHotAlignLoad(Global.getSector());
            manager.requestFriendAutoDownload();
            dialog.dismiss();
            return;
        }
        if (OPT_TOGGLE_AUTO_ALIGN.equals(cmd)) {
            boolean next = !MpClientConfig.load().autoHotAlign;
            MpClientConfig.saveAutoHotAlign(next);
            settingsFeedback = next
                    ? "已切换为【后台下载后空闲自动热对齐读档】。"
                    : "已切换为【后台自动下载 + 弹窗引导读档】。";
            settingsFeedbackOk = true;
            refreshMenu();
            return;
        }
        if (OPT_CLOSE.equals(cmd)) {
            dialog.dismiss();
            return;
        }
        if (OPT_FRIEND_AUTO_PULL.equals(cmd)) {
            manager.requestFriendAutoDownload();
            dialog.dismiss();
            return;
        }
        if (OPT_FRIEND_JOIN.equals(cmd)) {
            manager.startFriendMode();
            refreshMenu();
            return;
        }
        if (OPT_STOP.equals(cmd)) {
            showingBountyBoard = false;
            manager.stopMode();
            refreshMenu();
            return;
        }
        if (cmd.startsWith(OPT_FRIEND_JOIN_BATTLE_PREFIX) && manager.isFriendSameSaveActive()) {
            int encId = parseIntSafe(cmd.substring(OPT_FRIEND_JOIN_BATTLE_PREFIX.length()), -1);
            if (encId <= 0) return;
            FriendSameSaveController sameSave = manager.getSameSaveController();
            String title = sameSave.getPendingInviteTitle();
            boolean abortable = false;
            for (FriendSameSaveController.BattleInviteEntry inv : sameSave.getActiveInvites()) {
                if (inv.encounterId == encId) {
                    title = inv.title;
                    abortable = (inv.mode == 1);
                    break;
                }
            }
            ShadowBattleLauncherDialogPlugin next = new ShadowBattleLauncherDialogPlugin(
                    manager,
                    title,
                    "点击下方按钮切入场次 #" + encId + " 联机战场，战斗结束后自动回到大地图。",
                    encId,
                    abortable
            );
            dialog.setPlugin(next);
            next.init(dialog);
            return;
        }
        if (OPT_FRIEND_JOIN_BATTLE.equals(cmd) && manager.isFriendSameSaveActive()) {
            FriendSameSaveController sameSave = manager.getSameSaveController();
            String title = sameSave.getPendingInviteTitle();
            int encId = sameSave.getPendingInviteEncounterId();
            boolean abortable = sameSave.isPendingInviteAbortable();
            ShadowBattleLauncherDialogPlugin next = new ShadowBattleLauncherDialogPlugin(
                    manager,
                    title,
                    "点击下方按钮切入当前联机战场，战斗结束后自动回到大地图。",
                    encId,
                    abortable
            );
            dialog.setPlugin(next);
            next.init(dialog);
        }
    }

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void openSettingsDialog() {
        float w = 600f;
        float h = 540f;
        dialog.showCustomDialog(w, h, new MpSettingsDialogDelegate(w, h, (saved, feedback) -> {
            if (feedback != null && !feedback.isEmpty()) {
                settingsFeedback = feedback;
                settingsFeedbackOk = saved;
            }
            refreshMenu();
        }));
    }

    private void openChatDialog() {
        float w = 620f;
        float h = 500f;
        dialog.showCustomDialog(w, h, new CampaignChatDialogDelegate(manager, w, h, this::refreshMenu));
    }

    @Override
    public void optionMousedOver(String optionText, Object optionData) {}

    @Override
    public void advance(float amount) {
        if (dialog == null || manager == null) return;
        int curStateVer = manager.getStateVersion();
        int curBountyVer = manager.getSameSaveController().getBountyVersion();
        boolean curConn = manager.isNetworkConnected();
        if (curStateVer != observedStateVer || curConn != observedConnected
                || (showingBountyBoard && curBountyVer != observedBountyVer)) {
            refreshMenu();
        }
    }

    @Override
    public void backFromEngagement(EngagementResultAPI result) {}

    @Override
    public Object getContext() {
        return null;
    }

    @Override
    public Map<String, MemoryAPI> getMemoryMap() {
        return null;
    }
}

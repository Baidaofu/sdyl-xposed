package com.sdyl.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 全部业务交互弹窗：
 * 1) 取消领取任务（长按 待检 / 进行中 / 已检）
 * 2) 设置本地实际开始时间（长按 开始，严禁上传）
 * 3) 设置本地实际结束时间（长按 结束，可选上传 + 二次确认）
 * 4) 巡检点完整编辑面板（长按任务窗口任意巡检点卡片：巡检人 / 六列滚轮时间 / IMEI / 刷卡或手工签到 / 正常或异常或未检 / 是否上传）
 * 5) 单条巡检项编辑面板（长按巡检项页卡片）
 * 6) 整单时间总览与一键随机排时间（长按任务窗口顶部计划时间）
 * 7) 纯本地上传载荷 JSON 预览
 */
public final class PatrolDialogs {
    private PatrolDialogs() {}

    // -------------------------------------------------------------------------
    // 1. 取消领取任务
    // -------------------------------------------------------------------------

    public static void showCancelClaimDialog(final Context ctx, final ClassLoader cl, final Object task) {
        if (ctx == null || task == null) return;
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final String taskId = PatrolBridge.str(task, "id");
        final String stateLabel = PatrolBridge.idValueText(task, "taskState");
        final long planStart = PatrolBridge.longField(task, "startTime");
        final long planEnd = PatrolBridge.longField(task, "endTime");

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        String info = "单号：" + tableNo
                + "\n任务 ID：" + (taskId.isEmpty() ? "--" : taskId)
                + "\n当前状态：" + (stateLabel.isEmpty() ? "--" : stateLabel)
                + "\n计划时间：" + TimeRules.formatShort(planStart) + " ~ " + TimeRules.formatShort(planEnd);
        body.addView(UiKit.banner(ctx, info, UiKit.COLOR_CARD_BG, UiKit.COLOR_TEXT));

        body.addView(UiKit.banner(
                ctx,
                "取消领取会把任务退回「未领取（NOT_ISSUED）」状态，退回后他人可重新领取。",
                UiKit.COLOR_WARN_SOFT,
                UiKit.COLOR_WARN));

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "取消领取任务",
                PatrolBridge.str(task, "taskName"),
                body,
                "取消领取",
                UiKit.COLOR_DANGER,
                v -> {
                    Runnable execute = () -> {
                        if (holder[0] != null) holder[0].dismiss();
                        PatrolBridge.cancelClaimTask(cl, task, true, (ok, msg) -> UiKit.toast(ctx, msg));
                    };
                    if (!ModuleConfig.isSafeMode()) {
                        UiKit.showConfirm(
                                ctx,
                                "上传确认",
                                "取消领取将真实请求服务端把该任务退回未领取，服务端会记录「最后修改时间」（无法本地覆盖）。确认继续？",
                                "确认退回未领取",
                                UiKit.COLOR_DANGER,
                                execute);
                    } else {
                        execute.run();
                    }
                },
                "仅移出本地缓存",
                v -> UiKit.showConfirm(
                        ctx,
                        "移除本地缓存",
                        "仅删除本机数据库里的该条任务缓存，不向服务器发送任何请求。确定？",
                        "移除本地",
                        UiKit.COLOR_PRIMARY,
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                            UiKit.toast(ctx, PatrolBridge.deleteLocalTask(cl, task));
                        })
        );
    }

    // -------------------------------------------------------------------------
    // 2. 设置本地实际开始时间（严禁单独上传）
    // -------------------------------------------------------------------------

    public static void showStartTimeDialog(final Context ctx, final ClassLoader cl, final Object task) {
        if (ctx == null || task == null) return;
        UiKit.syncHostColors(ctx);
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object target = dbTask != null ? dbTask : task;

        final long planStart = PatrolBridge.longField(target, "startTime");
        final long planEnd = PatrolBridge.longField(target, "endTime");
        final long existingStart = PatrolBridge.longField(target, "actualStartTime");
        final long existingEnd = PatrolBridge.longField(target, "actualEndTime");
        final long initMs = TimeRules.suggestStartTime(
                existingStart, planStart, planEnd, System.currentTimeMillis());

        final boolean[] clearDelay = {false};

        // 默认开始人：优先已有 executeUser / 日志开始人，其次当前登录账号
        StaffDirectory.StaffInfo initStarter = resolveInitialStarter(cl, target);
        final String[] starterId = {initStarter.staffId};
        final String[] starterName = {initStarter.name};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView serverCard = buildTaskServerCard(ctx, ServerSnapshotStore.get(tableNo), true);
        body.addView(serverCard);
        ServerSnapshotStore.fetchTaskSnapshotAsync(cl, target,
                snap -> updateTaskServerCard(serverCard, snap, true));

        body.addView(UiKit.banner(
                ctx,
                "重大安全规则：实际开始时间仅写入本地，绝不单独上传！\n（单独上传开始时间会被服务器当前时钟覆盖并锁死，需全部完成后随整单离线包上传。）",
                UiKit.COLOR_WARN_SOFT,
                UiKit.COLOR_WARN));

        body.addView(UiKit.helperText(
                ctx,
                "计划时间：" + TimeRules.formatFull(planStart) + " ~ " + TimeRules.formatFull(planEnd)
                        + "\n当前本地实际开始：" + TimeRules.formatFull(existingStart),
                UiKit.COLOR_MUTED));

        body.addView(UiKit.sectionLabel(ctx, "本地实际开始时间"));
        final TextView checkBanner = UiKit.banner(ctx, "", UiKit.COLOR_SUCCESS_SOFT, UiKit.COLOR_SUCCESS);
        final UiKit.DateTimeControl timeControl = new UiKit.DateTimeControl(ctx, initMs, pickedMs ->
                renderTimeCheck(checkBanner, TimeRules.check(
                        planStart, planEnd, pickedMs, existingEnd,
                        PatrolBridge.collectAreaTimePoints(cl, tableNo, null))));
        body.addView(timeControl.root);
        body.addView(checkBanner);
        renderTimeCheck(checkBanner, TimeRules.check(
                planStart, planEnd, timeControl.getMillis(), existingEnd,
                PatrolBridge.collectAreaTimePoints(cl, tableNo, null)));

        body.addView(UiKit.sectionLabel(ctx, "状态变更人（开始人）"));
        final TextView starterDisplay = buildStaffRow(ctx, starterId[0], starterName[0], null);
        starterDisplay.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, starterId[0], starterName[0],
                picked -> {
                    starterId[0] = picked.staffId;
                    starterName[0] = picked.name;
                    starterDisplay.setText(formatStaffLabel(picked.name, picked.staffId));
                }));
        body.addView(starterDisplay);
        body.addView(UiKit.helperText(
                ctx,
                "写入本地执行人与上传操作日志（log）；待检任务保存后自动置为「进行中」，进行中修改则保持原状态",
                UiKit.COLOR_HINT));

        body.addView(UiKit.switchCard(
                ctx,
                "清空本地延迟开始原因",
                "把 delayedStartReason 置空字符串",
                false,
                checked -> clearDelay[0] = checked));

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "设置本地实际开始时间",
                tableNo,
                body,
                "仅保存到本地",
                UiKit.COLOR_PRIMARY,
                v -> {
                    String msg = PatrolBridge.saveLocalStartTime(
                            cl, target, timeControl.getMillis(), clearDelay[0],
                            starterId[0], starterName[0]);
                    if (holder[0] != null) holder[0].dismiss();
                    UiKit.toast(ctx, msg);
                },
                "整单时间排布",
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showScheduleOverviewDialog(ctx, cl, target);
                }
        );
    }

    // -------------------------------------------------------------------------
    // 3. 设置本地实际结束时间（进行中长按「结束」，可选上传 + 二次确认）
    // -------------------------------------------------------------------------

    public static void showEndTimeDialog(final Context ctx, final ClassLoader cl, final Object task) {
        if (ctx == null || task == null) return;
        UiKit.syncHostColors(ctx);
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object target = dbTask != null ? dbTask : task;

        final long planStart = PatrolBridge.longField(target, "startTime");
        final long planEnd = PatrolBridge.longField(target, "endTime");
        final long existingStart = PatrolBridge.longField(target, "actualStartTime");
        final long existingEnd = PatrolBridge.longField(target, "actualEndTime");
        final long initMs = TimeRules.suggestEndTime(
                existingEnd, planStart, planEnd, System.currentTimeMillis());

        final boolean[] markCompleted = {true};
        final boolean[] clearDelayEnd = {false};
        final boolean[] uploadNow = {false};
        final boolean[] uploadFullTask = {false};

        StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
        final String[] staffId = {
                !TextUtils.isEmpty(PatrolBridge.str(target, "completeStaff"))
                        ? PatrolBridge.str(target, "completeStaff") : me.staffId
        };
        final String[] staffName = {
                !TextUtils.isEmpty(PatrolBridge.str(target, "completeStaffName"))
                        ? PatrolBridge.str(target, "completeStaffName") : me.name
        };

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView serverCard = buildTaskServerCard(ctx, ServerSnapshotStore.get(tableNo), false);
        body.addView(serverCard);
        ServerSnapshotStore.fetchTaskSnapshotAsync(cl, target,
                snap -> updateTaskServerCard(serverCard, snap, false));

        body.addView(UiKit.helperText(
                ctx,
                "计划时间：" + TimeRules.formatFull(planStart) + " ~ " + TimeRules.formatFull(planEnd)
                        + "\n本地实际开始：" + TimeRules.formatFull(existingStart)
                        + "\n本地实际结束：" + TimeRules.formatFull(existingEnd),
                UiKit.COLOR_MUTED));

        body.addView(UiKit.sectionLabel(ctx, "本地实际结束时间"));
        final TextView checkBanner = UiKit.banner(ctx, "", UiKit.COLOR_SUCCESS_SOFT, UiKit.COLOR_SUCCESS);
        final UiKit.DateTimeControl timeControl = new UiKit.DateTimeControl(ctx, initMs, pickedMs ->
                renderTimeCheck(checkBanner, TimeRules.check(
                        planStart, planEnd, existingStart, pickedMs,
                        PatrolBridge.collectAreaTimePoints(cl, tableNo, null))));
        body.addView(timeControl.root);
        body.addView(checkBanner);
        renderTimeCheck(checkBanner, TimeRules.check(
                planStart, planEnd, existingStart, timeControl.getMillis(),
                PatrolBridge.collectAreaTimePoints(cl, tableNo, null)));

        // 完成人选择
        body.addView(UiKit.sectionLabel(ctx, "任务完成人"));
        final TextView staffDisplay = buildStaffRow(ctx, staffId[0], staffName[0], null);
        final SignatureAttachHelper signHelper = new SignatureAttachHelper(ctx, cl, target);
        staffDisplay.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, staffId[0], staffName[0],
                picked -> {
                    staffId[0] = picked.staffId;
                    staffName[0] = picked.name;
                    staffDisplay.setText(formatStaffLabel(picked.name, picked.staffId));
                    signHelper.verifyFor(staffId[0], staffName[0]);
                }));
        body.addView(staffDisplay);

        body.addView(UiKit.switchCard(
                ctx,
                "将本地任务状态置为「已检」",
                "关闭自动上传后可在巡检管理右下角「上传任务」整单补传",
                true,
                checked -> markCompleted[0] = checked));
        body.addView(signHelper.root);
        signHelper.verifyFor(staffId[0], staffName[0]);

        body.addView(UiKit.switchCard(
                ctx,
                "清空延迟结束原因",
                "覆盖 delayedEndReason 为空字符串",
                false,
                checked -> clearDelayEnd[0] = checked));

        final LinearLayout uploadModeBox = new LinearLayout(ctx);
        uploadModeBox.setOrientation(LinearLayout.VERTICAL);
        uploadModeBox.setVisibility(View.GONE);
        uploadModeBox.addView(UiKit.sectionLabel(ctx, "上传内容范围"));
        uploadModeBox.addView(UiKit.segmentedPills(
                ctx,
                new String[]{"仅上传结束时间", "整单打包上传（含开始与各点）"},
                0,
                idx -> uploadFullTask[0] = (idx == 1)));
        uploadModeBox.addView(UiKit.banner(
                ctx,
                "上传结束时间前请确保服务器已有该任务的「实际开始时间」（整单离线补传除外）。上传后服务器「最后修改时间」不可覆盖。",
                UiKit.COLOR_DANGER_SOFT,
                UiKit.COLOR_DANGER));

        body.addView(UiKit.switchCard(
                ctx,
                "保存后立即上传到服务端",
                "默认关闭（只写本地）；受安全模式总闸门约束",
                false,
                checked -> {
                    uploadNow[0] = checked;
                    uploadModeBox.setVisibility(checked ? View.VISIBLE : View.GONE);
                }));
        body.addView(uploadModeBox);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "设置本地实际结束时间",
                tableNo,
                body,
                "保存",
                UiKit.COLOR_PRIMARY,
                v -> {
                    final long endMs = timeControl.getMillis();
                    if (!uploadNow[0]) {
                        if (markCompleted[0]) signHelper.applyIfEnabled(staffId[0]);
                        String msg = PatrolBridge.saveLocalEndTime(
                                cl, target, endMs, markCompleted[0], clearDelayEnd[0], staffId[0], staffName[0]);
                        if (holder[0] != null) holder[0].dismiss();
                        UiKit.toast(ctx, msg + "（未上传）");
                        return;
                    }
                    String confirmMsg = uploadFullTask[0]
                            ? "将把整单（实际开始 + 所有已签到巡检点 + 实际结束）打包上传。\n\n"
                              + "• 实际开始时间一旦上传，后台记录后不可覆盖更改；\n"
                              + "• 上传后服务器会记录「最后修改时间」，无法本地覆盖。\n\n确认继续？"
                            : "将只上报「实际结束时间」（不覆盖开始时间与各巡检点）。\n\n"
                              + "• 请先确认服务器已有该任务的「实际开始时间」，否则可能失败；\n"
                              + "• 上传后服务器会记录「最后修改时间」，无法本地覆盖。\n\n确认继续？";
                    UiKit.showConfirm(
                            ctx,
                            "上传二次确认",
                            confirmMsg,
                            "确认保存并上传",
                            UiKit.COLOR_DANGER,
                            () -> {
                                if (markCompleted[0]) signHelper.applyIfEnabled(staffId[0]);
                                PatrolBridge.saveLocalEndTime(
                                        cl, target, endMs, markCompleted[0], clearDelayEnd[0], staffId[0], staffName[0]);
                                String r = PatrolBridge.uploadTaskOrArea(
                                        cl, target, null,
                                        uploadFullTask[0] ? PatrolBridge.UploadMode.FULL_TASK : PatrolBridge.UploadMode.END_ONLY,
                                        clearDelayEnd[0]);
                                if (holder[0] != null) holder[0].dismiss();
                                UiKit.toast(ctx, r);
                            });
                },
                "预览 JSON",
                v -> showJsonPreviewDialog(
                        ctx,
                        "待上传载荷预览（" + tableNo + "）",
                        PatrolBridge.buildPreviewJson(
                                cl, target, null,
                                uploadNow[0] && !uploadFullTask[0]
                                        ? PatrolBridge.UploadMode.END_ONLY
                                        : PatrolBridge.UploadMode.FULL_TASK))
        );
    }

    // -------------------------------------------------------------------------
    // 3B. 已检任务：同时编辑本地实际开始与结束时间（长按「已检」，实时校验完整时间链）
    // -------------------------------------------------------------------------

    public static void showCompletedStartEndDialog(final Context ctx, final ClassLoader cl, final Object task) {
        if (ctx == null || task == null) return;
        UiKit.syncHostColors(ctx);
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object target = dbTask != null ? dbTask : task;

        final long planStart = PatrolBridge.longField(target, "startTime");
        final long planEnd = PatrolBridge.longField(target, "endTime");
        final long existingStart = PatrolBridge.longField(target, "actualStartTime");
        final long existingEnd = PatrolBridge.longField(target, "actualEndTime");
        final long now = System.currentTimeMillis();
        final long initStartMs = TimeRules.suggestStartTime(existingStart, planStart, planEnd, now);
        final long initEndMs = TimeRules.suggestEndTime(existingEnd, planStart, planEnd, now);

        StaffDirectory.StaffInfo initStarter = resolveInitialStarter(cl, target);
        final String[] starterId = {initStarter.staffId};
        final String[] starterName = {initStarter.name};

        StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
        final String[] finisherId = {
                !TextUtils.isEmpty(PatrolBridge.str(target, "completeStaff"))
                        ? PatrolBridge.str(target, "completeStaff") : me.staffId
        };
        final String[] finisherName = {
                !TextUtils.isEmpty(PatrolBridge.str(target, "completeStaffName"))
                        ? PatrolBridge.str(target, "completeStaffName") : me.name
        };

        final boolean[] clearDelayStart = {false};
        final boolean[] clearDelayEnd = {false};
        final boolean[] uploadNow = {false};
        final boolean[] uploadFullTask = {false};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView serverCard = buildTaskServerCard(ctx, ServerSnapshotStore.get(tableNo), true);
        body.addView(serverCard);
        ServerSnapshotStore.fetchTaskSnapshotAsync(cl, target,
                snap -> updateTaskServerCard(serverCard, snap, true));

        body.addView(UiKit.helperText(
                ctx,
                "计划时间：" + TimeRules.formatFull(planStart) + " ~ " + TimeRules.formatFull(planEnd)
                        + "\n当前本地开始：" + TimeRules.formatFull(existingStart)
                        + "\n当前本地结束：" + TimeRules.formatFull(existingEnd),
                UiKit.COLOR_MUTED));

        final TextView checkBanner = UiKit.banner(ctx, "", UiKit.COLOR_SUCCESS_SOFT, UiKit.COLOR_SUCCESS);
        final UiKit.DateTimeControl[] startHolder = new UiKit.DateTimeControl[1];
        final UiKit.DateTimeControl[] endHolder = new UiKit.DateTimeControl[1];

        Runnable revalidate = () -> {
            long sMs = startHolder[0] != null ? startHolder[0].getMillis() : initStartMs;
            long eMs = endHolder[0] != null ? endHolder[0].getMillis() : initEndMs;
            renderTimeCheck(checkBanner, TimeRules.check(
                    planStart, planEnd, sMs, eMs,
                    PatrolBridge.collectAreaTimePoints(cl, tableNo, null)));
        };

        body.addView(UiKit.sectionLabel(ctx, "本地实际开始时间"));
        startHolder[0] = new UiKit.DateTimeControl(ctx, initStartMs, pickedMs -> revalidate.run());
        body.addView(startHolder[0].root);

        body.addView(UiKit.sectionLabel(ctx, "状态变更人（开始人）"));
        final TextView starterDisplay = buildStaffRow(ctx, starterId[0], starterName[0], null);
        starterDisplay.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, starterId[0], starterName[0],
                picked -> {
                    starterId[0] = picked.staffId;
                    starterName[0] = picked.name;
                    starterDisplay.setText(formatStaffLabel(picked.name, picked.staffId));
                }));
        body.addView(starterDisplay);

        body.addView(UiKit.sectionLabel(ctx, "本地实际结束时间"));
        endHolder[0] = new UiKit.DateTimeControl(ctx, initEndMs, pickedMs -> revalidate.run());
        body.addView(endHolder[0].root);

        body.addView(UiKit.sectionLabel(ctx, "任务完成人"));
        final TextView finisherDisplay = buildStaffRow(ctx, finisherId[0], finisherName[0], null);
        final SignatureAttachHelper signHelper = new SignatureAttachHelper(ctx, cl, target);
        finisherDisplay.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, finisherId[0], finisherName[0],
                picked -> {
                    finisherId[0] = picked.staffId;
                    finisherName[0] = picked.name;
                    finisherDisplay.setText(formatStaffLabel(picked.name, picked.staffId));
                    signHelper.verifyFor(finisherId[0], finisherName[0]);
                }));
        body.addView(finisherDisplay);
        body.addView(signHelper.root);
        signHelper.verifyFor(finisherId[0], finisherName[0]);

        body.addView(checkBanner);
        revalidate.run();

        body.addView(UiKit.switchCard(
                ctx,
                "清空延迟开始原因",
                "把 delayedStartReason 置空字符串",
                false,
                checked -> clearDelayStart[0] = checked));

        body.addView(UiKit.switchCard(
                ctx,
                "清空延迟结束原因",
                "把 delayedEndReason 置空字符串",
                false,
                checked -> clearDelayEnd[0] = checked));

        final LinearLayout uploadModeBox = new LinearLayout(ctx);
        uploadModeBox.setOrientation(LinearLayout.VERTICAL);
        uploadModeBox.setVisibility(View.GONE);
        uploadModeBox.addView(UiKit.sectionLabel(ctx, "上传内容范围"));
        uploadModeBox.addView(UiKit.segmentedPills(
                ctx,
                new String[]{"仅上传结束时间", "整单打包上传（含开始与各点）"},
                0,
                idx -> uploadFullTask[0] = (idx == 1)));
        uploadModeBox.addView(UiKit.banner(
                ctx,
                "注意：若服务器已记录实际开始时间，仅可覆盖结束时间；整单离线补传适用于未上传过开始时间的任务。",
                UiKit.COLOR_DANGER_SOFT,
                UiKit.COLOR_DANGER));

        body.addView(UiKit.switchCard(
                ctx,
                "保存后立即上传到服务端",
                "默认关闭（只写本地）；受安全模式总闸门约束",
                false,
                checked -> {
                    uploadNow[0] = checked;
                    uploadModeBox.setVisibility(checked ? View.VISIBLE : View.GONE);
                }));
        body.addView(uploadModeBox);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "编辑开始与结束时间（已检）",
                tableNo,
                body,
                "保存",
                UiKit.COLOR_PRIMARY,
                v -> {
                    final long sMs = startHolder[0].getMillis();
                    final long eMs = endHolder[0].getMillis();
                    if (!uploadNow[0]) {
                        signHelper.applyIfEnabled(finisherId[0]);
                        String msg = PatrolBridge.saveLocalStartAndEndTime(
                                cl, target,
                                sMs, starterId[0], starterName[0], clearDelayStart[0],
                                eMs, finisherId[0], finisherName[0], clearDelayEnd[0]);
                        if (holder[0] != null) holder[0].dismiss();
                        UiKit.toast(ctx, msg + "（未上传）");
                        return;
                    }
                    String confirmMsg = uploadFullTask[0]
                            ? "将把整单（实际开始 + 所有已签到巡检点 + 实际结束）打包上传。\n\n"
                              + "• 若服务器此前已记录实际开始时间，后台可能无法覆盖；\n"
                              + "• 上传后服务器会记录「最后修改时间」，无法本地覆盖。\n\n确认继续？"
                            : "将只上报「实际结束时间」（不覆盖开始时间与各巡检点）。\n\n"
                              + "• 上传后服务器会记录「最后修改时间」，无法本地覆盖。\n\n确认继续？";
                    UiKit.showConfirm(
                            ctx,
                            "上传二次确认",
                            confirmMsg,
                            "确认保存并上传",
                            UiKit.COLOR_DANGER,
                            () -> {
                                signHelper.applyIfEnabled(finisherId[0]);
                                PatrolBridge.saveLocalStartAndEndTime(
                                        cl, target,
                                        sMs, starterId[0], starterName[0], clearDelayStart[0],
                                        eMs, finisherId[0], finisherName[0], clearDelayEnd[0]);
                                String r = PatrolBridge.uploadTaskOrArea(
                                        cl, target, null,
                                        uploadFullTask[0] ? PatrolBridge.UploadMode.FULL_TASK : PatrolBridge.UploadMode.END_ONLY,
                                        clearDelayEnd[0]);
                                if (holder[0] != null) holder[0].dismiss();
                                UiKit.toast(ctx, r);
                            });
                },
                "预览 JSON",
                v -> showJsonPreviewDialog(
                        ctx,
                        "待上传载荷预览（" + tableNo + "）",
                        PatrolBridge.buildPreviewJson(
                                cl, target, null,
                                uploadNow[0] && !uploadFullTask[0]
                                        ? PatrolBridge.UploadMode.END_ONLY
                                        : PatrolBridge.UploadMode.FULL_TASK))
        );
    }

    // -------------------------------------------------------------------------
    // 4. 巡检点完整编辑面板（长按任务窗口的巡检点卡片！）
    // -------------------------------------------------------------------------

    public static void showAreaEditDialog(
            final Context ctx,
            final ClassLoader cl,
            final Object task,
            final Object area
    ) {
        if (ctx == null || area == null) return;
        final String tableNo = PatrolBridge.str(area, "tableNo");
        final String areaId = PatrolBridge.str(area, "id");
        final Object dbTask = task != null ? task : PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object dbArea = PatrolBridge.getTaskArea(cl, tableNo, areaId);
        final Object targetArea = dbArea != null ? dbArea : area;

        final String areaName = PatrolBridge.str(targetArea, "name");
        final long planStart = PatrolBridge.longField(dbTask, "startTime");
        final long planEnd = PatrolBridge.longField(dbTask, "endTime");
        final long actualStart = PatrolBridge.longField(dbTask, "actualStartTime");
        final long existingCardTime = PatrolBridge.longField(targetArea, "cardTime");

        // 计算其它巡检点最晚签到时间，用来给未签到点推荐一个合理默认时间
        List<TimeRules.NamedPoint> otherPoints = PatrolBridge.collectAreaTimePoints(cl, tableNo, areaId);
        long latestOther = 0L;
        for (TimeRules.NamedPoint p : otherPoints) {
            if (p.time > latestOther) latestOther = p.time;
        }
        final long initTime = TimeRules.suggestPointTime(
                existingCardTime, planStart, planEnd, actualStart, latestOther, System.currentTimeMillis());

        // 初始巡检人：优先当前区域已签到人，其次当前登录人
        StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
        String initStaffId = PatrolBridge.str(targetArea, "signStaffId");
        String initStaffName = PatrolBridge.str(targetArea, "signStaffName");
        if (initStaffId.isEmpty()) initStaffId = me.staffId;
        if (initStaffName.isEmpty()) initStaffName = me.name;

        final String[] staffId = {initStaffId};
        final String[] staffName = {initStaffName};

        // 初始签到方式：默认刷卡签到 (NFC)！只有已保存为手工签到时才默认选手工
        final boolean[] isManual = {
                PatrolBridge.PAY_MANUAL.equals(PatrolBridge.idValueId(targetArea, "payCardType"))
        };
        final List<StaffDirectory.CodeOption> manualReasons = StaffDirectory.manualSignReasons(cl);
        String existingReasonId = "";
        try {
            Object sr = de.robv.android.xposed.XposedHelpers.getObjectField(targetArea, "signInReason");
            if (sr != null) existingReasonId = PatrolBridge.str(sr, "id");
        } catch (Throwable ignored) {}
        int initReasonIdx = 0;
        for (int i = 0; i < manualReasons.size(); i++) {
            if (manualReasons.get(i).id.equals(existingReasonId)) {
                initReasonIdx = i;
                break;
            }
        }
        final int[] reasonIdx = {initReasonIdx};

        // 初始结果状态
        int abnormalNum = PatrolBridge.intField(targetArea, "abnormalNum");
        final int[] resultMode = {abnormalNum > 0 ? PatrolBridge.RESULT_ABNORMAL : PatrolBridge.RESULT_NORMAL};
        final boolean[] uploadNow = {false};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        // 计划时间参考条 + 本巡检点服务器记录
        body.addView(UiKit.helperText(
                ctx,
                "任务计划：" + TimeRules.formatShort(planStart) + " ~ " + TimeRules.formatShort(planEnd)
                        + " · 进度 " + PatrolBridge.intField(targetArea, "finishNum")
                        + "/" + PatrolBridge.intField(targetArea, "totalNum"),
                UiKit.COLOR_MUTED));
        final TextView areaServerCard = buildAreaServerCard(ctx, ServerSnapshotStore.get(tableNo), areaId);
        body.addView(areaServerCard);
        if (dbTask != null) {
            ServerSnapshotStore.fetchTaskSnapshotAsync(cl, dbTask,
                    snap -> updateAreaServerCard(areaServerCard, snap, areaId));
        }

        // 1. 巡检结果（已检·正常 / 已检·异常 / 未检重置）
        body.addView(UiKit.sectionLabel(ctx, "巡检状态与结论"));
        final LinearLayout checkedSection = new LinearLayout(ctx);
        checkedSection.setOrientation(LinearLayout.VERTICAL);

        final LinearLayout abnormalBox = new LinearLayout(ctx);
        abnormalBox.setOrientation(LinearLayout.VERTICAL);
        abnormalBox.setVisibility(resultMode[0] == PatrolBridge.RESULT_ABNORMAL ? View.VISIBLE : View.GONE);
        abnormalBox.addView(UiKit.sectionLabel(ctx, "异常原因说明"));
        final EditText etAbnormal = UiKit.styledInput(ctx, "输入异常现象描述（可选）", "");
        abnormalBox.addView(etAbnormal);

        body.addView(UiKit.segmentedPills(
                ctx,
                new String[]{"已检 · 正常", "已检 · 异常", "未检 (重置)"},
                resultMode[0],
                idx -> {
                    resultMode[0] = idx;
                    checkedSection.setVisibility(idx == PatrolBridge.RESULT_UNCHECK ? View.GONE : View.VISIBLE);
                    abnormalBox.setVisibility(idx == PatrolBridge.RESULT_ABNORMAL ? View.VISIBLE : View.GONE);
                }));
        body.addView(abnormalBox);

        // 2. 巡检人（可视化人员选择器）
        checkedSection.addView(UiKit.sectionLabel(ctx, "巡检人"));
        final TextView tvStaff = buildStaffRow(ctx, staffId[0], staffName[0], null);
        tvStaff.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, dbTask, staffId[0], staffName[0],
                picked -> {
                    staffId[0] = picked.staffId;
                    staffName[0] = picked.name;
                    tvStaff.setText(formatStaffLabel(picked.name, picked.staffId));
                }));
        checkedSection.addView(tvStaff);

        // 3. 巡检 / 签到时间（六列滚轮 + 实时时间规则检查）
        checkedSection.addView(UiKit.sectionLabel(ctx, "巡检 / 签到时间"));
        final TextView checkBanner = UiKit.banner(ctx, "", UiKit.COLOR_SUCCESS_SOFT, UiKit.COLOR_SUCCESS);
        final UiKit.DateTimeControl timeControl = new UiKit.DateTimeControl(ctx, initTime, pickedMs -> {
            List<TimeRules.NamedPoint> pts = new ArrayList<>(otherPoints);
            pts.add(new TimeRules.NamedPoint(pickedMs, areaName.isEmpty() ? "本巡检点" : areaName));
            // 对齐 sdyl-patrol 2026-10-16 规则：单巡检点只校验计划窗口与相邻巡检点 2 分钟间隔
            renderTimeCheck(checkBanner, TimeRules.check(planStart, planEnd, 0L, 0L, pts));
        });
        checkedSection.addView(timeControl.root);
        checkedSection.addView(checkBanner);
        {
            List<TimeRules.NamedPoint> pts = new ArrayList<>(otherPoints);
            pts.add(new TimeRules.NamedPoint(timeControl.getMillis(), areaName.isEmpty() ? "本巡检点" : areaName));
            renderTimeCheck(checkBanner, TimeRules.check(planStart, planEnd, 0L, 0L, pts));
        }

        // 4. 签到方式（刷卡签到 NFC / 手工签到 + 原因字典）
        checkedSection.addView(UiKit.sectionLabel(ctx, "签到方式"));
        final LinearLayout manualBox = new LinearLayout(ctx);
        manualBox.setOrientation(LinearLayout.VERTICAL);
        manualBox.setVisibility(isManual[0] ? View.VISIBLE : View.GONE);

        manualBox.addView(UiKit.sectionLabel(ctx, "手工签到原因"));
        String[] reasonLabels = new String[manualReasons.size()];
        for (int i = 0; i < manualReasons.size(); i++) reasonLabels[i] = manualReasons.get(i).value;
        manualBox.addView(UiKit.segmentedPills(ctx, reasonLabels, reasonIdx[0], idx -> reasonIdx[0] = idx));

        manualBox.addView(UiKit.sectionLabel(ctx, "签到备注（可选）"));
        final EditText etRemark = UiKit.styledInput(ctx, "输入备注", PatrolBridge.str(targetArea, "remark"));
        manualBox.addView(etRemark);

        checkedSection.addView(UiKit.segmentedPills(
                ctx,
                new String[]{"刷卡签到 (NFC)", "手工签到"},
                isManual[0] ? 1 : 0,
                idx -> {
                    isManual[0] = (idx == 1);
                    manualBox.setVisibility(isManual[0] ? View.VISIBLE : View.GONE);
                }));
        checkedSection.addView(manualBox);

        // 5. 设备 IMEI
        checkedSection.addView(UiKit.sectionLabel(ctx, "设备 IMEI（可选自定义）"));
        String savedImei = ModuleConfig.getAreaImei(tableNo, areaId);
        String fallbackImei = ModuleConfig.getDefaultImei();
        if (fallbackImei.isEmpty()) fallbackImei = PatrolBridge.currentDeviceImei(cl, ctx);
        final EditText etImei = UiKit.styledInput(
                ctx,
                fallbackImei.isEmpty() ? "留空则使用原版设置 IMEI" : ("默认：" + fallbackImei),
                savedImei);
        checkedSection.addView(etImei);
        checkedSection.addView(UiKit.helperText(
                ctx,
                "填写后将持久化绑定本巡检点，打包上传时自动替换 XJUploadWorkBO.imei",
                UiKit.COLOR_MUTED));

        // 6. 是否立即上传本巡检点
        checkedSection.addView(UiKit.switchCard(
                ctx,
                "保存后立即上传本巡检点",
                "默认关闭（只写本地）；单独上传时会自动剥离任务开始/结束时间，不污染主任务时间",
                false,
                checked -> uploadNow[0] = checked));

        body.addView(checkedSection);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                areaName.isEmpty() ? "编辑巡检点" : areaName,
                "巡检点编辑 · " + tableNo,
                body,
                "保存",
                UiKit.COLOR_PRIMARY,
                v -> {
                    final PatrolBridge.AreaEditRequest req = new PatrolBridge.AreaEditRequest();
                    req.staffId = staffId[0];
                    req.staffName = staffName[0];
                    req.cardTime = timeControl.getMillis();
                    req.imei = etImei.getText().toString().trim();
                    req.manualSign = isManual[0];
                    req.signReasonId = manualReasons.isEmpty() ? "" : manualReasons.get(reasonIdx[0]).id;
                    req.signRemark = etRemark.getText().toString().trim();
                    req.resultMode = resultMode[0];
                    req.abnormalReason = etAbnormal.getText().toString().trim();

                    if (req.resultMode != PatrolBridge.RESULT_UNCHECK && TextUtils.isEmpty(req.staffName)) {
                        UiKit.toast(ctx, "请先选择巡检人");
                        return;
                    }

                    final boolean doUpload = uploadNow[0] && req.resultMode != PatrolBridge.RESULT_UNCHECK;
                    if (!doUpload) {
                        String msg = PatrolBridge.saveAreaPoint(cl, dbTask, targetArea, req);
                        if (holder[0] != null) holder[0].dismiss();
                        UiKit.toast(ctx, msg);
                        return;
                    }

                    UiKit.showConfirm(
                            ctx,
                            "上传确认",
                            "上传后，服务器会记录本区域任务和巡检任务的「最后修改时间」，此时间无法在本地修改覆盖。\n\n确认保存并上传本巡检点？",
                            "确认上传",
                            UiKit.COLOR_DANGER,
                            () -> {
                                String saveMsg = PatrolBridge.saveAreaPoint(cl, dbTask, targetArea, req);
                                String upMsg = PatrolBridge.uploadTaskOrArea(
                                        cl, dbTask, areaId, PatrolBridge.UploadMode.AREA_ONLY, false);
                                if (holder[0] != null) holder[0].dismiss();
                                UiKit.toast(ctx, saveMsg + "\n" + upMsg);
                            });
                },
                "预览 JSON",
                v -> showJsonPreviewDialog(
                        ctx,
                        "本巡检点上传预览",
                        PatrolBridge.buildPreviewJson(cl, dbTask, areaId, PatrolBridge.UploadMode.AREA_ONLY))
        );
    }

    // -------------------------------------------------------------------------
    // 5. 单条巡检项编辑面板（巡检项子页长按）
    // -------------------------------------------------------------------------

    public static void showWorkItemEditDialog(final Context ctx, final ClassLoader cl, final Object work) {
        if (ctx == null || work == null) return;
        final String tableNo = PatrolBridge.str(work, "tableNo");
        final String areaId = PatrolBridge.str(work, "areaId");
        final String workId = PatrolBridge.str(work, "id");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);

        StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
        final String[] staffId = {
                !TextUtils.isEmpty(PatrolBridge.str(work, "completeUser"))
                        ? PatrolBridge.str(work, "completeUser") : me.staffId
        };
        final String[] staffName = {
                !TextUtils.isEmpty(PatrolBridge.str(work, "completeUserName"))
                        ? PatrolBridge.str(work, "completeUserName") : me.name
        };

        long initTs = PatrolBridge.longField(work, "completeDate");
        if (initTs <= 0L) {
            Object area = PatrolBridge.getTaskArea(cl, tableNo, areaId);
            initTs = PatrolBridge.longField(area, "cardTime");
        }
        if (initTs <= 0L) initTs = System.currentTimeMillis();

        int initMode = PatrolBridge.RESULT_NORMAL;
        String state = PatrolBridge.str(work, "taskDetailState");
        if (PatrolBridge.WORK_SKIP.equals(state)) initMode = PatrolBridge.RESULT_SKIP;
        else if (PatrolBridge.WORK_UNCHECK.equals(state)) initMode = PatrolBridge.RESULT_UNCHECK;
        else if (PatrolBridge.CONC_ABNORMAL.equals(PatrolBridge.str(work, "realValue"))) {
            initMode = PatrolBridge.RESULT_ABNORMAL;
        }
        final int[] mode = {initMode};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        String content = PatrolBridge.str(work, "content");
        if (!content.isEmpty()) {
            body.addView(UiKit.banner(ctx, content, UiKit.COLOR_CARD_BG, UiKit.COLOR_TEXT));
        }

        body.addView(UiKit.sectionLabel(ctx, "巡检项状态"));
        int segInit = initMode == PatrolBridge.RESULT_NORMAL ? 0
                : initMode == PatrolBridge.RESULT_ABNORMAL ? 1
                : initMode == PatrolBridge.RESULT_SKIP ? 2 : 3;
        body.addView(UiKit.segmentedPills(
                ctx,
                new String[]{"正常", "异常", "跳过", "未检"},
                segInit,
                idx -> mode[0] = idx == 0 ? PatrolBridge.RESULT_NORMAL
                        : idx == 1 ? PatrolBridge.RESULT_ABNORMAL
                        : idx == 2 ? PatrolBridge.RESULT_SKIP : PatrolBridge.RESULT_UNCHECK));

        body.addView(UiKit.sectionLabel(ctx, "巡检人"));
        final TextView tvStaff = buildStaffRow(ctx, staffId[0], staffName[0], null);
        tvStaff.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, dbTask, staffId[0], staffName[0],
                picked -> {
                    staffId[0] = picked.staffId;
                    staffName[0] = picked.name;
                    tvStaff.setText(formatStaffLabel(picked.name, picked.staffId));
                }));
        body.addView(tvStaff);

        body.addView(UiKit.sectionLabel(ctx, "完成时间"));
        final UiKit.DateTimeControl timeControl = new UiKit.DateTimeControl(ctx, initTs, null);
        body.addView(timeControl.root);

        body.addView(UiKit.sectionLabel(ctx, "实测值 / 结论文本（留空自动填 是/否/正常/异常）"));
        final EditText etVal = UiKit.styledInput(ctx, "如 是 / 否 / 数值", PatrolBridge.str(work, "concluse"));
        body.addView(etVal);

        body.addView(UiKit.sectionLabel(ctx, "自定义 IMEI（留空继承巡检点或全局设置）"));
        final EditText etImei = UiKit.styledInput(ctx, "设备 IMEI", ModuleConfig.getWorkImei(tableNo, workId));
        body.addView(etImei);

        body.addView(UiKit.sectionLabel(ctx, "异常原因 / 备注（可选）"));
        final EditText etReason = UiKit.styledInput(ctx, "异常说明或备注", PatrolBridge.str(work, "reason"));
        body.addView(etReason);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "编辑单条巡检项",
                tableNo + " · 项 " + workId,
                body,
                "保存到本地",
                UiKit.COLOR_PRIMARY,
                v -> {
                    PatrolBridge.WorkEditRequest req = new PatrolBridge.WorkEditRequest();
                    req.staffId = staffId[0];
                    req.staffName = staffName[0];
                    req.completeDate = timeControl.getMillis();
                    req.imei = etImei.getText().toString().trim();
                    req.resultMode = mode[0];
                    req.customValue = etVal.getText().toString().trim();
                    req.abnormalReason = etReason.getText().toString().trim();
                    req.remark = etReason.getText().toString().trim();
                    String msg = PatrolBridge.saveSingleWorkItem(cl, work, req);
                    if (holder[0] != null) holder[0].dismiss();
                    UiKit.toast(ctx, msg);
                },
                null, null
        );
    }

    // -------------------------------------------------------------------------
    // 6. 整单时间总览 & 一键随机排时间（长按任务窗口计划时间）
    // -------------------------------------------------------------------------

    public static void showScheduleOverviewDialog(final Context ctx, final ClassLoader cl, final Object task) {
        if (ctx == null || task == null) return;
        UiKit.syncHostColors(ctx);
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object target = dbTask != null ? dbTask : task;

        final long planStart = PatrolBridge.longField(target, "startTime");
        final long planEnd = PatrolBridge.longField(target, "endTime");
        final long actualStart = PatrolBridge.longField(target, "actualStartTime");
        final long actualEnd = PatrolBridge.longField(target, "actualEndTime");
        final String routeName = PatrolBridge.resolveRouteName(target);
        final List<Object> originalAreas = PatrolBridge.getTaskAreas(cl, tableNo);
        final RouteOrderRules.NameExtractor<Object> areaNameFn = a -> PatrolBridge.str(a, "name");
        final List<Object> areas = new ArrayList<>(RouteOrderRules.applySavedOrder(
                originalAreas, ModuleConfig.getRouteAreaOrder(routeName), areaNameFn));

        StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
        final String[] staffId = {me.staffId};
        final String[] staffName = {me.name};
        final TimeRules.GeneratedSchedule[] previewSched = {null};
        final boolean[] capToNow = {ModuleConfig.isRandomCapNow()};
        final boolean[] lockServerStart = {ModuleConfig.isRandomLockServerStart()};
        final boolean[] useMinRandomStart = {false};
        final boolean[] autoComplete = {false};
        final boolean[] signVerified = {false};
        final String[] verifiedSignStaffId = {""};
        final String[] verifiedSignPath = {""};
        final int[] verifySeq = {0};
        final ServerSnapshotStore.TaskSnapshot[] latestSnap = {ServerSnapshotStore.get(tableNo)};
        final List<ConflictRules.Interval> peerIntervals = new ArrayList<>();

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView serverCard = buildOverviewServerCard(ctx, latestSnap[0]);
        body.addView(serverCard);
        ServerSnapshotStore.fetchTaskSnapshotAsync(cl, target, snap -> {
            if (snap != null) latestSnap[0] = snap;
            updateOverviewServerCard(serverCard, snap);
        });

        final TextView summaryView = UiKit.banner(ctx, "", UiKit.COLOR_CARD_BG, UiKit.COLOR_TEXT);
        summaryView.setTypeface(Typeface.MONOSPACE);
        body.addView(summaryView);

        final TextView checkBanner = UiKit.banner(ctx, "", UiKit.COLOR_SUCCESS_SOFT, UiKit.COLOR_SUCCESS);
        body.addView(checkBanner);

        Runnable styleNormalPreview = () -> {
            summaryView.setTextColor(UiKit.COLOR_TEXT);
            summaryView.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_BORDER, 1));
        };
        Runnable styleErrorPreview = () -> {
            summaryView.setTextColor(UiKit.COLOR_DANGER);
            summaryView.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_DANGER_SOFT, 6, UiKit.COLOR_DANGER, 2));
        };

        Runnable showCurrent = () -> {
            styleNormalPreview.run();
            StringBuilder sb = new StringBuilder();
            sb.append("计划：").append(TimeRules.formatShort(planStart))
                    .append(" ~ ").append(TimeRules.formatShort(planEnd)).append("\n");
            sb.append("开始：").append(TimeRules.formatFull(actualStart)).append("\n");
            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int i = 0; i < areas.size(); i++) {
                Object a = areas.get(i);
                long ct = PatrolBridge.longField(a, "cardTime");
                String n = PatrolBridge.str(a, "name");
                sb.append("点").append(i + 1).append("  ：").append(TimeRules.formatFull(ct))
                        .append("  ").append(n).append("\n");
                if (PatrolBridge.boolField(a, "isSigned") && ct > 0L) {
                    pts.add(new TimeRules.NamedPoint(ct, n));
                }
            }
            sb.append("结束：").append(TimeRules.formatFull(actualEnd));
            summaryView.setText(sb.toString());
            renderTimeCheck(checkBanner, TimeRules.check(planStart, planEnd, actualStart, actualEnd, pts));
        };
        showCurrent.run();

        final UiKit.DateTimeControl[] minStartControlRef = new UiKit.DateTimeControl[1];
        final UiKit.SwitchCardHandle[] minStartSwitchRef = new UiKit.SwitchCardHandle[1];
        final LinearLayout[] minStartBoxRef = new LinearLayout[1];

        TextView btnGen = UiKit.pillButton(ctx, "🎲 随机生成一组合理时间（预览）", false, UiKit.COLOR_PRIMARY);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = UiKit.dp(ctx, 10);
        glp.bottomMargin = UiKit.dp(ctx, 4);
        btnGen.setLayoutParams(glp);
        btnGen.setOnClickListener(v -> {
            long nowMs = System.currentTimeMillis();
            ServerSnapshotStore.TaskSnapshot curSnap =
                    latestSnap[0] != null ? latestSnap[0] : ServerSnapshotStore.get(tableNo);
            long serverStartMs = (curSnap != null && curSnap.hasServerStart()) ? curSnap.actualStartTime : 0L;
            long fixedStartMs = lockServerStart[0] ? serverStartMs : 0L;
            long minStartMs = (useMinRandomStart[0] && minStartControlRef[0] != null)
                    ? minStartControlRef[0].getMillis() : 0L;
            TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                    planStart, planEnd, areas.size(), nowMs, capToNow[0], fixedStartMs, minStartMs);
            if (!res.isOk()) {
                previewSched[0] = null;
                styleErrorPreview.run();
                StringBuilder errSb = new StringBuilder();
                errSb.append("⚠ 无法生成合理随机时间\n").append(res.errorMessage)
                        .append("\n\n• 计划窗口：").append(TimeRules.formatShort(planStart))
                        .append(" ~ ").append(TimeRules.formatShort(planEnd));
                if (fixedStartMs > 0L) {
                    errSb.append("\n• 服务器开始：").append(TimeRules.formatFull(fixedStartMs));
                }
                if (minStartMs > 0L) {
                    errSb.append("\n• 随机起始下限：").append(TimeRules.formatFull(minStartMs));
                }
                errSb.append("\n• 当前时间：").append(TimeRules.formatFull(nowMs))
                        .append("\n• 巡检点数：").append(areas.size()).append(" 个（每相邻两点间隔需 ≥ 2 分钟）");
                summaryView.setText(errSb.toString());
                checkBanner.setText("✕ " + res.errorMessage);
                checkBanner.setTextColor(UiKit.COLOR_DANGER);
                checkBanner.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_DANGER_SOFT, 10, UiKit.COLOR_DANGER, 1));
                return;
            }
            TimeRules.GeneratedSchedule sched = res.schedule;
            previewSched[0] = sched;
            styleNormalPreview.run();
            StringBuilder sb = new StringBuilder("【待写入预览");
            if (fixedStartMs > 0L) sb.append(" · 跟随服务器开始");
            if (minStartMs > 0L) sb.append(" · > ").append(TimeRules.formatClock(minStartMs));
            if (capToNow[0]) sb.append(" · ≤ 当前时间");
            if (RouteOrderRules.isDifferentOrder(originalAreas, areas)) sb.append(" · 自定义顺序");
            sb.append(" · 刷卡签到 · 全部正常】\n");
            sb.append("开始：").append(TimeRules.formatFull(sched.start)).append("\n");
            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int i = 0; i < areas.size() && i < sched.points.size(); i++) {
                String n = PatrolBridge.str(areas.get(i), "name");
                long t = sched.points.get(i);
                sb.append("点").append(i + 1).append("  ：").append(TimeRules.formatFull(t))
                        .append("  ").append(n).append("\n");
                pts.add(new TimeRules.NamedPoint(t, n));
            }
            sb.append("结束：").append(TimeRules.formatFull(sched.end));
            summaryView.setText(sb.toString());

            List<String> issues = new ArrayList<>(TimeRules.check(planStart, planEnd, sched.start, sched.end, pts));
            long workStart = ConflictRules.effectiveWorkStart(sched, fixedStartMs > 0L);
            List<ConflictRules.Interval> overlaps = ConflictRules.findOverlaps(workStart, sched.end, peerIntervals);
            for (ConflictRules.Interval ov : overlaps) {
                issues.add("与同时段同人任务「" + ov.shortName() + "」（"
                        + TimeRules.formatClock(ov.startMs) + "~" + TimeRules.formatClock(ov.endMs) + "）时间重叠");
            }
            renderTimeCheck(checkBanner, issues);
        });
        body.addView(btnGen);

        // 同时段 + 同人 已有任务提示条（点击可直接将最晚结束时间设为随机起始下限）
        final TextView peerBanner = UiKit.banner(ctx, "", UiKit.COLOR_WARN_SOFT, UiKit.COLOR_WARN);
        peerBanner.setVisibility(View.GONE);
        body.addView(peerBanner);

        final Runnable refreshPeerIntervals = () -> {
            peerIntervals.clear();
            peerIntervals.addAll(PatrolBridge.collectSameSlotPeerIntervals(cl, target, staffId[0], staffName[0]));
            if (peerIntervals.isEmpty()) {
                peerBanner.setVisibility(View.GONE);
                peerBanner.setOnClickListener(null);
                return;
            }
            StringBuilder psb = new StringBuilder("⏱ 同时段同人已有任务（");
            psb.append(peerIntervals.size()).append(" 条）：");
            int limit = Math.min(3, peerIntervals.size());
            for (int i = 0; i < limit; i++) {
                ConflictRules.Interval iv = peerIntervals.get(i);
                psb.append("\n• ").append(iv.shortName()).append("：")
                        .append(TimeRules.formatClock(iv.startMs)).append(" ~ ")
                        .append(TimeRules.formatClock(iv.endMs));
            }
            if (peerIntervals.size() > limit) {
                psb.append("\n… 还有 ").append(peerIntervals.size() - limit).append(" 条");
            }
            final long latestEnd = ConflictRules.latestPeerEnd(peerIntervals);
            if (latestEnd > planStart && latestEnd < planEnd) {
                psb.append("\n点击此处将随机起始下限设为 ").append(TimeRules.formatClock(latestEnd));
                peerBanner.setOnClickListener(v -> {
                    useMinRandomStart[0] = true;
                    if (minStartControlRef[0] != null) minStartControlRef[0].setMillis(latestEnd);
                    if (minStartSwitchRef[0] != null) minStartSwitchRef[0].setChecked(true);
                    if (minStartBoxRef[0] != null) minStartBoxRef[0].setVisibility(View.VISIBLE);
                    UiKit.toast(ctx, "已将随机起始下限设为 " + TimeRules.formatClock(latestEnd));
                });
            } else {
                peerBanner.setOnClickListener(null);
            }
            peerBanner.setText(psb.toString());
            peerBanner.setVisibility(View.VISIBLE);
        };

        body.addView(UiKit.sectionLabel(ctx, "一键排时间巡检人（默认当前账号，可切换）"));
        final TextView tvStaff = buildStaffRow(ctx, staffId[0], staffName[0], null);
        final Runnable[] refreshSignCheckRef = new Runnable[1];
        tvStaff.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, staffId[0], staffName[0],
                picked -> {
                    staffId[0] = picked.staffId;
                    staffName[0] = picked.name;
                    tvStaff.setText(formatStaffLabel(picked.name, picked.staffId));
                    refreshPeerIntervals.run();
                    if (refreshSignCheckRef[0] != null) refreshSignCheckRef[0].run();
                }));
        body.addView(tvStaff);

        // 巡检路线长期巡检点顺序入口
        if (areas.size() >= 2) {
            body.addView(UiKit.sectionLabel(ctx, "路线巡检点顺序（同路线长期生效）"));
            final TextView routeOrderRow = buildStaffRow(ctx, "", "", null);
            Runnable refreshOrderLabel = () -> {
                boolean custom = RouteOrderRules.isDifferentOrder(originalAreas, areas);
                routeOrderRow.setText(custom
                        ? ("已自定义顺序（" + areas.size() + " 个点 · 点击调整 ›）")
                        : ("默认顺序（" + areas.size() + " 个点 · 点击调整 ›）"));
                routeOrderRow.setTextColor(custom ? UiKit.COLOR_PRIMARY : UiKit.COLOR_TEXT);
            };
            refreshOrderLabel.run();
            routeOrderRow.setOnClickListener(v -> showRouteOrderDialog(
                    ctx, routeName, originalAreas, areas, areaNameFn, newOrdered -> {
                        areas.clear();
                        areas.addAll(newOrdered);
                        previewSched[0] = null;
                        refreshOrderLabel.run();
                        showCurrent.run();
                    }));
            body.addView(routeOrderRow);
        }

        body.addView(UiKit.switchCard(
                ctx,
                "随机结束时间不超过当前系统时间",
                "开启后所有随机时间均 ≤ 当前时刻；若时间不足以按 2 分钟间隔排布，预览框将标红提示",
                capToNow[0],
                checked -> {
                    capToNow[0] = checked;
                    ModuleConfig.setRandomCapNow(checked);
                }));

        body.addView(UiKit.switchCard(
                ctx,
                "跟随服务器已有开始时间",
                "若服务器已有开始时间，固定开始时间并在其之后排布",
                lockServerStart[0],
                checked -> {
                    lockServerStart[0] = checked;
                    ModuleConfig.setRandomLockServerStart(checked);
                }));

        // 随机起始时间下限（默认关闭；开启后展开六列滚轮，优先预填同时段同人最晚结束或上次结束时间）
        refreshPeerIntervals.run();
        long peerLatest = ConflictRules.latestPeerEnd(peerIntervals);
        long lastEnd = ModuleConfig.getLastAppliedEndMs();
        long initMinStart;
        if (peerLatest > planStart && peerLatest < planEnd) {
            initMinStart = peerLatest;
        } else if (lastEnd > planStart && lastEnd < planEnd) {
            initMinStart = lastEnd;
        } else {
            initMinStart = TimeRules.suggestStartTime(0L, planStart, planEnd, System.currentTimeMillis());
        }
        final LinearLayout minStartBox = new LinearLayout(ctx);
        minStartBox.setOrientation(LinearLayout.VERTICAL);
        minStartBox.setVisibility(View.GONE);
        minStartBox.addView(UiKit.sectionLabel(ctx, "随机起始时间（所有随机时间点排布在此之后）"));
        final UiKit.DateTimeControl minStartControl = new UiKit.DateTimeControl(ctx, initMinStart, null);
        minStartControlRef[0] = minStartControl;
        minStartBoxRef[0] = minStartBox;
        minStartBox.addView(minStartControl.root);

        UiKit.SwitchCardHandle minStartSwitch = UiKit.switchCardControllable(
                ctx,
                "限制随机起始时间",
                "指定时间下限，避免与前序已完成任务时间重叠",
                false,
                checked -> {
                    useMinRandomStart[0] = checked;
                    minStartBox.setVisibility(checked ? View.VISIBLE : View.GONE);
                });
        minStartSwitchRef[0] = minStartSwitch;
        body.addView(minStartSwitch.root);
        body.addView(minStartBox);

        final UiKit.SwitchCardHandle autoCompleteCard = UiKit.switchCardControllable(
                ctx,
                "排布后自动将任务置为「已检」",
                "正在核验该账户的服务器签名…",
                false,
                checked -> {
                    autoComplete[0] = checked;
                    ModuleConfig.setRandomAutoComplete(checked);
                });
        autoCompleteCard.setEnabled(false, "正在核验该账户的服务器签名，请稍候");
        body.addView(autoCompleteCard.root);

        refreshSignCheckRef[0] = () -> {
            final int seq = ++verifySeq[0];
            final String targetSid = staffId[0];
            final String targetSname = TextUtils.isEmpty(staffName[0]) ? targetSid : staffName[0];
            signVerified[0] = false;
            verifiedSignStaffId[0] = "";
            verifiedSignPath[0] = "";
            autoComplete[0] = false;
            autoCompleteCard.setChecked(false);
            autoCompleteCard.setEnabled(false, "正在向服务器核验「" + targetSname + "」的签名，请稍候");
            autoCompleteCard.setSubtitle("正在核验「" + targetSname + "」的服务器签名…", UiKit.COLOR_HINT);

            AccountSignatureStore.verifyForStaffAsync(cl, targetSid, res -> {
                if (seq != verifySeq[0]) return;
                if (res != null && res.isVerified()
                        && SignatureRules.isAutoCompleteAllowed(true, res.staffId, staffId[0], res.localPath, true)) {
                    signVerified[0] = true;
                    verifiedSignStaffId[0] = res.staffId;
                    verifiedSignPath[0] = res.localPath;
                    boolean wantOn = ModuleConfig.isRandomAutoComplete();
                    autoComplete[0] = wantOn;
                    autoCompleteCard.setEnabled(true, "");
                    autoCompleteCard.setChecked(wantOn);
                    String srcTag = res.status == AccountSignatureStore.Status.VERIFIED_CACHED
                            ? "（已沿用该账户已核验签名）" : "";
                    autoCompleteCard.setSubtitle(
                            "已确认「" + targetSname + "」有服务器签名" + srcTag + "，上传时自动使用该签名",
                            UiKit.COLOR_SUCCESS);
                } else if (res != null && res.status == AccountSignatureStore.Status.NO_SIGNATURE) {
                    signVerified[0] = false;
                    autoComplete[0] = false;
                    autoCompleteCard.setChecked(false);
                    autoCompleteCard.setEnabled(false,
                            "「" + targetSname + "」尚未设置服务器签名，请先在「我的 → 设置 → 签名设置」配置或手动结束签字");
                    autoCompleteCard.setSubtitle(
                            "「" + targetSname + "」无服务器签名，无法开启（需手动结束签字）",
                            UiKit.COLOR_DANGER);
                } else {
                    signVerified[0] = false;
                    autoComplete[0] = false;
                    autoCompleteCard.setChecked(false);
                    autoCompleteCard.setEnabled(false,
                            "当前无法联网核验「" + targetSname + "」的服务器签名，暂不可开启");
                    autoCompleteCard.setSubtitle(
                            "未联网且无「" + targetSname + "」已核验签名缓存，无法开启",
                            UiKit.COLOR_WARN);
                }
            });
        };
        refreshSignCheckRef[0].run();

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "整单时间总览与智能排布",
                tableNo + "（纯本地写入，不上传）",
                body,
                "应用到本地",
                UiKit.COLOR_PRIMARY,
                v -> {
                    if (previewSched[0] == null) {
                        UiKit.toast(ctx, "请先生成一组通过校验的随机时间方案");
                        return;
                    }
                    boolean canAutoComplete = autoComplete[0]
                            && SignatureRules.isAutoCompleteAllowed(
                                    signVerified[0],
                                    verifiedSignStaffId[0],
                                    staffId[0],
                                    verifiedSignPath[0],
                                    AccountSignatureStore.isValidImageFile(verifiedSignPath[0]));
                    String msg = PatrolBridge.applyScheduleToTask(
                            cl, target, areas, previewSched[0], staffId[0], staffName[0],
                            false, null, canAutoComplete, canAutoComplete ? verifiedSignPath[0] : null);
                    if (holder[0] != null) holder[0].dismiss();
                    UiKit.toast(ctx, msg);
                },
                "预览整单 JSON",
                v -> showJsonPreviewDialog(
                        ctx,
                        "整单上传 JSON 预览（未上传）",
                        PatrolBridge.buildPreviewJson(cl, target, null, PatrolBridge.UploadMode.FULL_TASK))
        );
    }

    // -------------------------------------------------------------------------
    // 7. JSON 载荷预览弹窗
    // -------------------------------------------------------------------------

    public static void showJsonPreviewDialog(Context ctx, String title, String json) {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView tv = new TextView(ctx);
        tv.setText(prettyJson(json));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTextColor(UiKit.COLOR_TEXT);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 10, UiKit.COLOR_BORDER, 1));
        tv.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10));
        body.addView(tv);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                title,
                "纯本地装配，未联网 · 共 " + (json == null ? 0 : json.length()) + " 字符",
                body,
                "关闭",
                UiKit.COLOR_PRIMARY,
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                },
                null, null
        );
    }

    // -------------------------------------------------------------------------
    // 内部小组件：人员选择 & 服务器记录卡片
    // -------------------------------------------------------------------------

    private static StaffDirectory.StaffInfo resolveInitialStarter(ClassLoader cl, Object target) {
        String execId = PatrolBridge.readExecuteUserId(target);
        if (!TextUtils.isEmpty(execId)) {
            StaffDirectory.StaffInfo hit = StaffDirectory.findById(cl, execId);
            if (hit != null && !hit.name.isEmpty()) return hit;
        }
        TaskLogRules.LogInfo logInfo = TaskLogRules.parseLog(PatrolBridge.str(target, "log"));
        if (!logInfo.starterName.isEmpty()) {
            List<StaffDirectory.StaffInfo> hits = StaffDirectory.search(cl, logInfo.starterName, 3);
            for (StaffDirectory.StaffInfo h : hits) {
                if (logInfo.starterName.equals(h.name)) return h;
            }
            return new StaffDirectory.StaffInfo(execId, logInfo.starterName, "", "", "");
        }
        return StaffDirectory.currentAccount(cl);
    }

    private static TextView buildTaskServerCard(
            Context ctx,
            ServerSnapshotStore.TaskSnapshot snap,
            boolean emphasizeStartLock
    ) {
        TextView tv = UiKit.banner(ctx, "", UiKit.COLOR_CARD_BG, UiKit.COLOR_MUTED);
        updateTaskServerCard(tv, snap, emphasizeStartLock);
        return tv;
    }

    private static void updateTaskServerCard(
            TextView tv,
            ServerSnapshotStore.TaskSnapshot snap,
            boolean emphasizeStartLock
    ) {
        if (tv == null) return;
        Context ctx = tv.getContext();
        if (snap == null) {
            tv.setText("☁ 服务器记录：暂未同步（联网刷新任务列表或打开任务后自动显示）");
            tv.setTextColor(UiKit.COLOR_HINT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_DIVIDER, 1));
            return;
        }

        boolean lockedStart = snap.hasServerStart();
        StringBuilder sb = new StringBuilder();
        if (lockedStart && emphasizeStartLock) {
            sb.append("⚠ 服务器已记录实际开始时间（已锁定，本地修改通常无法覆盖）");
        } else {
            sb.append("☁ 服务器记录");
            if (!snap.stateLabel.isEmpty()) sb.append(" · ").append(snap.stateLabel);
        }

        String claimer = snap.bestClaimerSummary();
        if (!claimer.isEmpty()) {
            sb.append("\n• 领取：").append(claimer);
        }
        if (lockedStart) {
            sb.append("\n• 开始：").append(TimeRules.formatFull(snap.actualStartTime));
            String starter = snap.bestStarterName();
            if (!starter.isEmpty()) sb.append(" · ").append(starter);
        } else {
            sb.append("\n• 开始：暂未记录");
        }
        if (snap.hasServerEnd()) {
            sb.append("\n• 结束：").append(TimeRules.formatFull(snap.actualEndTime));
            String finisher = snap.bestFinisherName();
            if (!finisher.isEmpty()) sb.append(" · ").append(finisher);
        } else {
            sb.append("\n• 结束：暂未记录");
        }

        tv.setText(sb.toString());
        if (lockedStart && emphasizeStartLock) {
            tv.setTextColor(UiKit.COLOR_DANGER);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_DANGER_SOFT, 6, UiKit.COLOR_DANGER, 1));
        } else {
            tv.setTextColor(UiKit.COLOR_TEXT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PRIMARY_SOFT, 6, UiKit.COLOR_BORDER, 1));
        }
    }

    private static TextView buildAreaServerCard(
            Context ctx,
            ServerSnapshotStore.TaskSnapshot snap,
            String areaId
    ) {
        TextView tv = UiKit.banner(ctx, "", UiKit.COLOR_CARD_BG, UiKit.COLOR_MUTED);
        updateAreaServerCard(tv, snap, areaId);
        return tv;
    }

    private static void updateAreaServerCard(
            TextView tv,
            ServerSnapshotStore.TaskSnapshot snap,
            String areaId
    ) {
        if (tv == null) return;
        Context ctx = tv.getContext();
        if (snap == null) {
            tv.setText("☁ 服务器记录（本点）：暂未同步");
            tv.setTextColor(UiKit.COLOR_HINT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_DIVIDER, 1));
            return;
        }
        ServerSnapshotStore.AreaRecord ar = snap.areas.get(areaId);
        StringBuilder sb = new StringBuilder();
        if (ar != null && (ar.signed || ar.cardTime > 0L)) {
            sb.append("☁ 服务器记录（本点）：");
            if (!ar.signStaffName.isEmpty()) sb.append(ar.signStaffName).append(" · ");
            sb.append(TimeRules.formatFull(ar.cardTime));
            if (!ar.payCardLabel.isEmpty()) sb.append("（").append(ar.payCardLabel).append("）");
            if (ar.totalNum > 0) sb.append(" · ").append(ar.finishNum).append("/").append(ar.totalNum);
            tv.setTextColor(UiKit.COLOR_TEXT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PRIMARY_SOFT, 6, UiKit.COLOR_BORDER, 1));
        } else if (!snap.areas.isEmpty()) {
            sb.append("☁ 服务器记录（本点）：暂未签到");
            tv.setTextColor(UiKit.COLOR_MUTED);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_DIVIDER, 1));
        } else {
            sb.append("☁ 服务器记录（本点）：尚未拉取站点明细");
            tv.setTextColor(UiKit.COLOR_HINT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_DIVIDER, 1));
        }
        if (snap.hasServerStart()) {
            sb.append("\n• 服务器任务开始：").append(TimeRules.formatFull(snap.actualStartTime));
            String starter = snap.bestStarterName();
            if (!starter.isEmpty()) sb.append(" · ").append(starter);
        }
        tv.setText(sb.toString());
    }

    private static TextView buildOverviewServerCard(Context ctx, ServerSnapshotStore.TaskSnapshot snap) {
        TextView tv = UiKit.banner(ctx, "", UiKit.COLOR_CARD_BG, UiKit.COLOR_MUTED);
        updateOverviewServerCard(tv, snap);
        return tv;
    }

    private static void updateOverviewServerCard(TextView tv, ServerSnapshotStore.TaskSnapshot snap) {
        if (tv == null) return;
        Context ctx = tv.getContext();
        if (snap == null) {
            tv.setText("☁ 服务器当前记录：暂未同步（联网后自动更新）");
            tv.setTextColor(UiKit.COLOR_HINT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_DIVIDER, 1));
            return;
        }
        StringBuilder sb = new StringBuilder("☁ 服务器当前记录");
        if (!snap.stateLabel.isEmpty()) sb.append("（").append(snap.stateLabel).append("）");
        String claimer = snap.bestClaimerSummary();
        if (!claimer.isEmpty()) sb.append("\n• 领取：").append(claimer);
        if (snap.hasServerStart()) {
            sb.append("\n• 开始：").append(TimeRules.formatFull(snap.actualStartTime));
            String starter = snap.bestStarterName();
            if (!starter.isEmpty()) sb.append(" · ").append(starter);
            sb.append("（已锁定）");
        } else {
            sb.append("\n• 开始：暂未记录");
        }
        if (snap.hasServerEnd()) {
            sb.append("\n• 结束：").append(TimeRules.formatFull(snap.actualEndTime));
            String finisher = snap.bestFinisherName();
            if (!finisher.isEmpty()) sb.append(" · ").append(finisher);
        }
        int signedCnt = snap.signedAreaCount();
        if (signedCnt > 0) {
            sb.append("\n• 已签到站点（").append(signedCnt).append("/").append(snap.areas.size()).append("）：");
            int shown = 0;
            for (ServerSnapshotStore.AreaRecord ar : snap.areas.values()) {
                if (!ar.signed && ar.cardTime <= 0L) continue;
                if (shown >= 6) {
                    sb.append("\n  … 还有 ").append(signedCnt - shown).append(" 个站点");
                    break;
                }
                sb.append("\n  - ").append(ar.areaName.isEmpty() ? ar.areaId : ar.areaName)
                        .append("：").append(TimeRules.formatClock(ar.cardTime));
                if (!ar.signStaffName.isEmpty()) sb.append(" ").append(ar.signStaffName);
                shown++;
            }
        }
        tv.setText(sb.toString());
        if (snap.hasServerStart()) {
            tv.setTextColor(UiKit.COLOR_WARN);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_WARN_SOFT, 6, UiKit.COLOR_WARN, 1));
        } else {
            tv.setTextColor(UiKit.COLOR_TEXT);
            tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PRIMARY_SOFT, 6, UiKit.COLOR_BORDER, 1));
        }
    }

    private static TextView buildStaffRow(Context ctx, String staffId, String staffName, String hint) {
        TextView tv = new TextView(ctx);
        tv.setText(formatStaffLabel(staffName, staffId));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setTextColor(UiKit.COLOR_TEXT);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SURFACE, 6, UiKit.COLOR_BORDER, 1));
        tv.setPadding(UiKit.dp(ctx, 11), UiKit.dp(ctx, 10), UiKit.dp(ctx, 11), UiKit.dp(ctx, 10));
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return tv;
    }

    private static String formatStaffLabel(String name, String id) {
        if (TextUtils.isEmpty(name) && TextUtils.isEmpty(id)) return "点击从通讯录选择巡检人 ›";
        if (TextUtils.isEmpty(id)) return name + "   （点击切换 ›）";
        return name + "（ID " + id + "）   切换 ›";
    }

    private static void renderTimeCheck(TextView banner, List<String> issues) {
        Context ctx = banner.getContext();
        if (issues == null || issues.isEmpty()) {
            banner.setText("✓ 时间规则检查通过（计划窗口与相邻 2 分钟间隔均合理）");
            banner.setTextColor(UiKit.COLOR_SUCCESS);
            banner.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SUCCESS_SOFT, 10, 0, 0));
        } else {
            StringBuilder sb = new StringBuilder("⚠ 时间提醒（仅提醒，不阻止保存）：");
            int limit = Math.min(4, issues.size());
            for (int i = 0; i < limit; i++) {
                sb.append("\n• ").append(issues.get(i));
            }
            if (issues.size() > limit) {
                sb.append("\n… 还有 ").append(issues.size() - limit).append(" 条");
            }
            banner.setText(sb.toString());
            banner.setTextColor(UiKit.COLOR_DANGER);
            banner.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_DANGER_SOFT, 10, 0, 0));
        }
    }

    private interface OnRouteOrderSaved {
        void onSaved(List<Object> orderedAreas);
    }

    /**
     * 二级弹窗：针对巡检路线名称持久化调整巡检点顺序（上移 / 下移 / 一键倒序 / 恢复默认）。
     * 保存后对该路线后续时段与次日同路线任务长期生效。
     */
    private static void showRouteOrderDialog(
            final Context ctx,
            final String routeName,
            final List<Object> originalAreas,
            final List<Object> currentOrdered,
            final RouteOrderRules.NameExtractor<Object> nameFn,
            final OnRouteOrderSaved onSaved
    ) {
        UiKit.syncHostColors(ctx);
        final List<Object> working = new ArrayList<>(currentOrdered);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        // 顶部快捷操作栏：一键倒序 / 恢复默认
        LinearLayout quickRow = new LinearLayout(ctx);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.bottomMargin = UiKit.dp(ctx, 8);
        quickRow.setLayoutParams(qlp);

        TextView btnReverse = UiKit.pillButton(ctx, "⇅ 一键倒序", true, UiKit.COLOR_PRIMARY);
        LinearLayout.LayoutParams blp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp1.rightMargin = UiKit.dp(ctx, 6);
        btnReverse.setLayoutParams(blp1);

        TextView btnReset = UiKit.pillButton(ctx, "↺ 恢复默认", true, UiKit.COLOR_MUTED);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp2.leftMargin = UiKit.dp(ctx, 6);
        btnReset.setLayoutParams(blp2);

        quickRow.addView(btnReverse);
        quickRow.addView(btnReset);
        body.addView(quickRow);

        final LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(listBox);

        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = () -> {
            listBox.removeAllViews();
            for (int i = 0; i < working.size(); i++) {
                final int idx = i;
                String name = nameFn.extractName(working.get(i));
                if (TextUtils.isEmpty(name)) name = "巡检点 " + (i + 1);

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SURFACE, 6, UiKit.COLOR_BORDER, 1));
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 8), UiKit.dp(ctx, 8));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = UiKit.dp(ctx, 6);
                row.setLayoutParams(rlp);

                TextView tvIndex = new TextView(ctx);
                tvIndex.setText(String.valueOf(i + 1));
                tvIndex.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tvIndex.setTypeface(Typeface.DEFAULT_BOLD);
                tvIndex.setTextColor(UiKit.COLOR_PRIMARY);
                tvIndex.setGravity(Gravity.CENTER);
                tvIndex.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PRIMARY_SOFT, 12, 0, 0));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiKit.dp(ctx, 24), UiKit.dp(ctx, 24));
                ilp.rightMargin = UiKit.dp(ctx, 8);
                tvIndex.setLayoutParams(ilp);
                row.addView(tvIndex);

                TextView tvName = new TextView(ctx);
                tvName.setText(name);
                tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                tvName.setTextColor(UiKit.COLOR_TEXT);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(tvName);

                TextView btnUp = makeOrderActionBtn(ctx, "↑", idx > 0);
                btnUp.setOnClickListener(v -> {
                    if (idx > 0) {
                        java.util.Collections.swap(working, idx, idx - 1);
                        renderRef[0].run();
                    }
                });
                row.addView(btnUp);

                TextView btnDown = makeOrderActionBtn(ctx, "↓", idx < working.size() - 1);
                LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) btnDown.getLayoutParams();
                dlp.leftMargin = UiKit.dp(ctx, 6);
                btnDown.setLayoutParams(dlp);
                btnDown.setOnClickListener(v -> {
                    if (idx < working.size() - 1) {
                        java.util.Collections.swap(working, idx, idx + 1);
                        renderRef[0].run();
                    }
                });
                row.addView(btnDown);

                listBox.addView(row);
            }
        };

        btnReverse.setOnClickListener(v -> {
            java.util.Collections.reverse(working);
            renderRef[0].run();
        });
        btnReset.setOnClickListener(v -> {
            working.clear();
            working.addAll(originalAreas);
            renderRef[0].run();
        });
        renderRef[0].run();

        final Dialog[] dlgHolder = new Dialog[1];
        dlgHolder[0] = UiKit.showCardDialog(
                ctx,
                "设置路线巡检点顺序",
                TextUtils.isEmpty(routeName) ? "按顺序生成各点时间" : ("路线：" + routeName + "（同路线长期生效）"),
                body,
                "保存路线顺序",
                UiKit.COLOR_PRIMARY,
                v -> {
                    if (RouteOrderRules.isDifferentOrder(originalAreas, working)) {
                        List<String> keys = RouteOrderRules.buildAreaKeys(working, nameFn);
                        ModuleConfig.setRouteAreaOrder(routeName, keys);
                    } else {
                        ModuleConfig.setRouteAreaOrder(routeName, null);
                    }
                    if (onSaved != null) onSaved.onSaved(new ArrayList<>(working));
                    if (dlgHolder[0] != null) dlgHolder[0].dismiss();
                    UiKit.toast(ctx, "已保存该路线的巡检点顺序");
                },
                null,
                null
        );
    }

    private static TextView makeOrderActionBtn(Context ctx, String label, boolean enabled) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(enabled ? UiKit.COLOR_PRIMARY : UiKit.COLOR_HINT);
        tv.setBackground(UiKit.roundedRect(
                ctx,
                enabled ? UiKit.COLOR_PRIMARY_SOFT : UiKit.COLOR_CARD_BG,
                6,
                enabled ? 0 : UiKit.COLOR_DIVIDER,
                enabled ? 0 : 1));
        tv.setAlpha(enabled ? 1.0f : 0.45f);
        tv.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(ctx, 32), UiKit.dp(ctx, 30)));
        return tv;
    }

    /**
     * 供「设置结束时间」与「编辑开始与结束时间」复用的签名状态条 + 核验附带开关。
     */
    private static final class SignatureAttachHelper {
        final LinearLayout root;
        private final ClassLoader cl;
        private final Object task;
        private final boolean hasLocalManualSign;
        private final UiKit.SwitchCardHandle switchCard;
        private boolean wantAttach = true;
        private boolean verified = false;
        private String verifiedStaffId = "";
        private String verifiedPath = "";
        private int seq = 0;

        SignatureAttachHelper(Context ctx, ClassLoader cl, Object task) {
            this.cl = cl;
            this.task = task;
            this.root = new LinearLayout(ctx);
            this.root.setOrientation(LinearLayout.VERTICAL);

            String existingSign = PatrolBridge.str(task, "signPicPath");
            this.hasLocalManualSign = AccountSignatureStore.isValidImageFile(existingSign);
            if (hasLocalManualSign) {
                this.switchCard = null;
                this.root.addView(UiKit.banner(
                        ctx,
                        "✓ 本地任务已有有效签名文件（上传时将自动携带）",
                        UiKit.COLOR_SUCCESS_SOFT,
                        UiKit.COLOR_SUCCESS));
            } else {
                this.switchCard = UiKit.switchCardControllable(
                        ctx,
                        "自动附带完成人服务器签名",
                        "正在核验完成人的服务器签名…",
                        false,
                        checked -> wantAttach = checked);
                this.switchCard.setEnabled(false, "正在核验完成人的服务器签名，请稍候");
                this.root.addView(this.switchCard.root);
            }
        }

        void verifyFor(final String staffId, final String staffName) {
            if (hasLocalManualSign || switchCard == null) return;
            final int curSeq = ++seq;
            final String display = TextUtils.isEmpty(staffName) ? staffId : staffName;
            verified = false;
            verifiedStaffId = "";
            verifiedPath = "";
            wantAttach = false;
            switchCard.setChecked(false);
            switchCard.setEnabled(false, "正在核验「" + display + "」的服务器签名，请稍候");
            switchCard.setSubtitle("正在核验「" + display + "」的服务器签名…", UiKit.COLOR_HINT);

            AccountSignatureStore.verifyForStaffAsync(cl, staffId, res -> {
                if (curSeq != seq) return;
                if (res != null && res.isVerified()
                        && SignatureRules.isAutoCompleteAllowed(true, res.staffId, staffId, res.localPath, true)) {
                    verified = true;
                    verifiedStaffId = res.staffId;
                    verifiedPath = res.localPath;
                    wantAttach = true;
                    switchCard.setEnabled(true, "");
                    switchCard.setChecked(true);
                    switchCard.setSubtitle("已确认「" + display + "」有服务器签名，保存为已检时自动附带", UiKit.COLOR_SUCCESS);
                } else if (res != null && res.status == AccountSignatureStore.Status.NO_SIGNATURE) {
                    verified = false;
                    wantAttach = false;
                    switchCard.setChecked(false);
                    switchCard.setEnabled(false, "「" + display + "」无服务器签名，请手动结束签字");
                    switchCard.setSubtitle("「" + display + "」无服务器签名（上传前请手动签字）", UiKit.COLOR_DANGER);
                } else {
                    verified = false;
                    wantAttach = false;
                    switchCard.setChecked(false);
                    switchCard.setEnabled(false, "未联网且无「" + display + "」已核验签名缓存");
                    switchCard.setSubtitle("未联网且无「" + display + "」已核验签名缓存", UiKit.COLOR_WARN);
                }
            });
        }

        void applyIfEnabled(String selectedStaffId) {
            if (hasLocalManualSign || !wantAttach) return;
            if (!SignatureRules.isAutoCompleteAllowed(
                    verified, verifiedStaffId, selectedStaffId, verifiedPath,
                    AccountSignatureStore.isValidImageFile(verifiedPath))) {
                return;
            }
            PatrolBridge.attachVerifiedSignIfMissing(cl, task, selectedStaffId, verifiedPath);
        }
    }

    private static String prettyJson(String raw) {
        if (raw == null) return "";
        try {
            if (raw.trim().startsWith("{")) {
                return new org.json.JSONObject(raw).toString(2);
            }
            if (raw.trim().startsWith("[")) {
                return new org.json.JSONArray(raw).toString(2);
            }
        } catch (Throwable ignored) {}
        return raw;
    }
}

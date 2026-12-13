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
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object target = dbTask != null ? dbTask : task;

        final long planStart = PatrolBridge.longField(target, "startTime");
        final long planEnd = PatrolBridge.longField(target, "endTime");
        final long existingStart = PatrolBridge.longField(target, "actualStartTime");
        final long existingEnd = PatrolBridge.longField(target, "actualEndTime");
        final long initMs = TimeRules.suggestStartTime(
                existingStart, planStart, planEnd, System.currentTimeMillis());

        final boolean[] markRunning = {PatrolBridge.STATE_ISSUED.equals(PatrolBridge.idValueId(target, "taskState"))};
        final boolean[] clearDelay = {false};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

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

        body.addView(UiKit.switchCard(
                ctx,
                "将本地任务状态置为「进行中」",
                "方便本地继续操作各巡检点（绝不上传状态）",
                markRunning[0],
                checked -> markRunning[0] = checked));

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
                            cl, target, timeControl.getMillis(), markRunning[0], clearDelay[0]);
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
    // 3. 设置本地实际结束时间（可选上传，二次确认）
    // -------------------------------------------------------------------------

    public static void showEndTimeDialog(final Context ctx, final ClassLoader cl, final Object task) {
        if (ctx == null || task == null) return;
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
        staffDisplay.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, staffId[0], staffName[0],
                picked -> {
                    staffId[0] = picked.staffId;
                    staffName[0] = picked.name;
                    staffDisplay.setText(formatStaffLabel(picked.name, picked.staffId));
                }));
        body.addView(staffDisplay);

        body.addView(UiKit.switchCard(
                ctx,
                "将本地任务状态置为「已检」",
                "关闭自动上传后可在巡检管理右下角「上传任务」整单补传",
                true,
                checked -> markCompleted[0] = checked));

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

        // 计划时间参考条
        body.addView(UiKit.helperText(
                ctx,
                "任务计划：" + TimeRules.formatShort(planStart) + " ~ " + TimeRules.formatShort(planEnd)
                        + " · 进度 " + PatrolBridge.intField(targetArea, "finishNum")
                        + "/" + PatrolBridge.intField(targetArea, "totalNum"),
                UiKit.COLOR_MUTED));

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
        final String tableNo = PatrolBridge.str(task, "tableNo");
        final Object dbTask = PatrolBridge.getTaskByTableNo(cl, tableNo);
        final Object target = dbTask != null ? dbTask : task;

        final long planStart = PatrolBridge.longField(target, "startTime");
        final long planEnd = PatrolBridge.longField(target, "endTime");
        final long actualStart = PatrolBridge.longField(target, "actualStartTime");
        final long actualEnd = PatrolBridge.longField(target, "actualEndTime");
        final List<Object> areas = PatrolBridge.getTaskAreas(cl, tableNo);

        StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
        final String[] staffId = {me.staffId};
        final String[] staffName = {me.name};
        final TimeRules.GeneratedSchedule[] previewSched = {null};

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView summaryView = UiKit.banner(ctx, "", UiKit.COLOR_CARD_BG, UiKit.COLOR_TEXT);
        summaryView.setTypeface(Typeface.MONOSPACE);
        body.addView(summaryView);

        final TextView checkBanner = UiKit.banner(ctx, "", UiKit.COLOR_SUCCESS_SOFT, UiKit.COLOR_SUCCESS);
        body.addView(checkBanner);

        Runnable showCurrent = () -> {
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

        body.addView(UiKit.sectionLabel(ctx, "一键排时间巡检人（默认当前账号，可切换）"));
        final TextView tvStaff = buildStaffRow(ctx, staffId[0], staffName[0], null);
        tvStaff.setOnClickListener(v -> StaffPickerDialog.show(
                ctx, cl, target, staffId[0], staffName[0],
                picked -> {
                    staffId[0] = picked.staffId;
                    staffName[0] = picked.name;
                    tvStaff.setText(formatStaffLabel(picked.name, picked.staffId));
                }));
        body.addView(tvStaff);

        TextView btnGen = UiKit.pillButton(ctx, "🎲 随机生成一组合理时间（预览）", false, UiKit.COLOR_PRIMARY);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = UiKit.dp(ctx, 12);
        btnGen.setLayoutParams(glp);
        btnGen.setOnClickListener(v -> {
            TimeRules.GeneratedSchedule sched = TimeRules.generateSchedule(planStart, planEnd, areas.size());
            if (sched == null) {
                UiKit.toast(ctx, "计划窗口太窄，无法排下 " + areas.size() + " 个巡检点（每点间隔需 ≥ 2 分钟）");
                return;
            }
            previewSched[0] = sched;
            StringBuilder sb = new StringBuilder("【待写入预览 · 刷卡签到 · 全部正常】\n");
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
            renderTimeCheck(checkBanner, TimeRules.check(planStart, planEnd, sched.start, sched.end, pts));
        });
        body.addView(btnGen);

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
                        UiKit.toast(ctx, "请先点击「随机生成一组合理时间」查看方案");
                        return;
                    }
                    String msg = PatrolBridge.applyScheduleToTask(
                            cl, target, previewSched[0], staffId[0], staffName[0], false, null);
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
    // 内部小组件
    // -------------------------------------------------------------------------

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

package com.sdyl.xposed;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.XposedHelpers;

/**
 * 原版巡检数据与流程桥接层：全部走原版 XJCacheUtil / XJUploadTasksController / XJCommonHttpClient，
 * 确保表结构、GreenDAO 转换器、序列化字段名与原版 100% 同形。
 */
public final class PatrolBridge {

    public static final String CLS_APP = "com.supcon.mes.middleware.SupPlantApplication";
    public static final String CLS_CACHE = "com.supcon.mes.module_patrol_common.util.XJCacheUtil";
    public static final String CLS_COMMON_HTTP = "com.supcon.mes.module_patrol_common.network.XJCommonHttpClient";
    public static final String CLS_UPLOAD_CTRL = "com.supcon.mes.module_xj.controller.XJUploadTasksController";
    public static final String CLS_UPDATE_STATE_CTRL = "com.supcon.mes.module_patrol_common.controller.XJUpdateTaskStateController";
    public static final String CLS_UPLOAD_BOS = "com.supcon.mes.module_patrol_common.bean.bo.XJUploadDataBOS";
    public static final String CLS_GSON = "com.supcon.mes.mbap.utils.GsonUtil";
    public static final String CLS_BASE_ID_VALUE = "com.supcon.mes.middleware.model.bean.BaseIdValueEntity";
    public static final String CLS_STRING_ID = "com.supcon.mes.module_patrol_common.bean.entity.StringIdEntity";
    public static final String CLS_EVENT_BUS = "org.greenrobot.eventbus.EventBus";
    public static final String CLS_BASE_EVENT = "com.supcon.mes.module_patrol_common.event.XJBaseDataEvent";
    public static final String CLS_LOG_BO = "com.supcon.mes.module_patrol_common.bean.bo.XJLogBO";
    public static final String CLS_DEVICE_INFO = "com.supcon.mes.middleware.util.DeviceInfoUtil";

    public static final String STATE_NOT_ISSUED = "PATROL_taskState/notIssued";
    public static final String STATE_ISSUED = "PATROL_taskState/issued";
    public static final String STATE_RUNNING = "PATROL_taskState/running";
    public static final String STATE_COMPLETED = "PATROL_taskState/completed";

    public static final String WORK_CHECKED = "PATROL_taskDetailState/checked";
    public static final String WORK_UNCHECK = "PATROL_taskDetailState/uncheck";
    public static final String WORK_SKIP = "PATROL_taskDetailState/skip";

    public static final String CONC_NORMAL = "PATROL_realValue/normal";
    public static final String CONC_ABNORMAL = "PATROL_realValue/abnormal";

    public static final String PAY_CARD = "PATROL_payCardType/card";
    public static final String PAY_MANUAL = "PATROL_payCardType/signIn";
    public static final String EDIT_WHETHER = "PATROL_editType/whether";

    public static final int RESULT_NORMAL = 0;
    public static final int RESULT_ABNORMAL = 1;
    public static final int RESULT_UNCHECK = 2;
    public static final int RESULT_SKIP = 3;

    public enum UploadMode {
        FULL_TASK,
        AREA_ONLY,
        END_ONLY
    }

    public static final class AreaEditRequest {
        public String staffId;
        public String staffName;
        public long cardTime;
        public String imei;
        public boolean manualSign;
        public String signReasonId;
        public String signRemark;
        public int resultMode; // RESULT_NORMAL / RESULT_ABNORMAL / RESULT_UNCHECK
        public String abnormalReason;
    }

    public static final class WorkEditRequest {
        public String staffId;
        public String staffName;
        public long completeDate;
        public String imei;
        public int resultMode; // RESULT_NORMAL / RESULT_ABNORMAL / RESULT_SKIP / RESULT_UNCHECK
        public String customValue;
        public String abnormalReason;
        public String remark;
    }

    public interface ActionCallback {
        void onDone(boolean ok, String message);
    }

    private static volatile WeakReference<Object> lastUploadController = new WeakReference<>(null);
    private static volatile WeakReference<Activity> lastTaskAreaActivity = new WeakReference<>(null);
    private static volatile WeakReference<Activity> lastHomeActivity = new WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private PatrolBridge() {}

    public static void rememberUploadController(Object ctrl) {
        if (ctrl != null) lastUploadController = new WeakReference<>(ctrl);
    }

    public static Object getUploadController() {
        return lastUploadController.get();
    }

    public static void rememberTaskAreaActivity(Activity act) {
        if (act != null) lastTaskAreaActivity = new WeakReference<>(act);
    }

    public static void rememberHomeActivity(Activity act) {
        if (act != null) lastHomeActivity = new WeakReference<>(act);
    }

    public static Class<?> cls(ClassLoader cl, String name) {
        return XposedHelpers.findClass(name, cl);
    }

    @SuppressWarnings("unchecked")
    public static List<Object> allTasks(ClassLoader cl) {
        try {
            Class<?> cache = cls(cl, CLS_CACHE);
            List<Object> list = (List<Object>) XposedHelpers.callStaticMethod(cache, "getAllTasksByIp");
            return list == null ? new ArrayList<Object>() : list;
        } catch (Throwable t) {
            XLog.e("bridge", "allTasks failed", t);
            return new ArrayList<>();
        }
    }

    public static Object getTaskByTableNo(ClassLoader cl, String tableNo) {
        if (TextUtils.isEmpty(tableNo)) return null;
        try {
            return XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "getTaskByTableNo", tableNo);
        } catch (Throwable t) {
            XLog.e("bridge", "getTaskByTableNo failed: " + tableNo, t);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static List<Object> getTaskAreas(ClassLoader cl, String tableNo) {
        if (TextUtils.isEmpty(tableNo)) return new ArrayList<>();
        try {
            List<Object> list = (List<Object>) XposedHelpers.callStaticMethod(
                    cls(cl, CLS_CACHE), "getTaskAreas", tableNo);
            return list == null ? new ArrayList<Object>() : list;
        } catch (Throwable t) {
            XLog.e("bridge", "getTaskAreas failed: " + tableNo, t);
            return new ArrayList<>();
        }
    }

    public static Object getTaskArea(ClassLoader cl, String tableNo, String areaId) {
        if (TextUtils.isEmpty(tableNo) || TextUtils.isEmpty(areaId)) return null;
        try {
            return XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "getTaskArea", tableNo, areaId);
        } catch (Throwable t) {
            XLog.e("bridge", "getTaskArea failed", t);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static List<Object> getTaskWorks(ClassLoader cl, String tableNo, String areaId) {
        try {
            List<Object> list = (List<Object>) XposedHelpers.callStaticMethod(
                    cls(cl, CLS_CACHE), "getTaskWorks", tableNo, areaId, null);
            return list == null ? new ArrayList<Object>() : list;
        } catch (Throwable t) {
            XLog.e("bridge", "getTaskWorks failed", t);
            return new ArrayList<>();
        }
    }

    public static List<Object> ensureAreaWorksInitialized(ClassLoader cl, Object task, String areaId) {
        String tableNo = str(task, "tableNo");
        List<Object> existing = getTaskWorks(cl, tableNo, areaId);
        if (!existing.isEmpty()) return existing;
        try {
            XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "insertTaskAreaWorks", task, areaId);
            existing = getTaskWorks(cl, tableNo, areaId);
            XLog.i("bridge", "auto-initialized works for " + tableNo + "/" + areaId + " count=" + existing.size());
        } catch (Throwable t) {
            XLog.e("bridge", "insertTaskAreaWorks failed", t);
        }
        return existing;
    }

    /** 读取原版当前生效的 IMEI（DeviceInfoUtil.getImeiWithManual），供表单显示占位 */
    public static String currentDeviceImei(ClassLoader cl, Context ctx) {
        try {
            Object inst = XposedHelpers.callStaticMethod(cls(cl, CLS_DEVICE_INFO), "getInstance");
            Object res = XposedHelpers.callMethod(inst, "getImeiWithManual", ctx.getApplicationContext());
            return res == null ? "" : String.valueOf(res);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 收集该任务下所有巡检点的时间列表（供 TimeRules 校验用）。
     */
    public static List<TimeRules.NamedPoint> collectAreaTimePoints(
            ClassLoader cl,
            String tableNo,
            String excludeAreaId
    ) {
        List<TimeRules.NamedPoint> pts = new ArrayList<>();
        for (Object a : getTaskAreas(cl, tableNo)) {
            String aid = str(a, "id");
            if (excludeAreaId != null && excludeAreaId.equals(aid)) continue;
            long cardTime = longField(a, "cardTime");
            boolean signed = boolField(a, "isSigned");
            if (signed && cardTime > 0L) {
                pts.add(new TimeRules.NamedPoint(cardTime, str(a, "name")));
            }
        }
        return pts;
    }

    /**
     * 保存巡检点（Area）全部编辑内容：
     * 1) 自动初始化缺失的巡检项 XJTASK_WORK_DTO
     * 2) 批量更新该区域所有巡检项（taskDetailState / realValue / concluse / completeDate / completeUser / isFinished）
     * 3) 更新区域签到信息 XJTaskAreaDTO（isSigned / signStaffId / signStaffName / payCardType / cardTime / signInReason / finishNum / abnormalNum）
     * 4) 持久化该巡检点的自定义 IMEI（上传打包时由 PayloadHook 注入 XJUploadWorkBO.imei）
     * 5) 刷新任务详情 UI
     */
    public static String saveAreaPoint(ClassLoader cl, Object task, Object area, AreaEditRequest req) {
        try {
            String tableNo = str(task, "tableNo");
            String areaId = str(area, "id");
            // 始终重新取一次数据库最新对象，避免 ViewHolder 复用拿到旧引用
            Object dbArea = getTaskArea(cl, tableNo, areaId);
            if (dbArea == null) dbArea = area;
            Object dbTask = getTaskByTableNo(cl, tableNo);
            if (dbTask == null) dbTask = task;

            List<Object> works = ensureAreaWorksInitialized(cl, dbTask, areaId);
            Class<?> cache = cls(cl, CLS_CACHE);

            if (req.resultMode == RESULT_UNCHECK) {
                for (Object w : works) {
                    XposedHelpers.setObjectField(w, "taskDetailState", WORK_UNCHECK);
                    XposedHelpers.setObjectField(w, "realValue", null);
                    XposedHelpers.setObjectField(w, "concluse", null);
                    XposedHelpers.setObjectField(w, "completeDate", null);
                    XposedHelpers.setObjectField(w, "completeUser", null);
                    XposedHelpers.setObjectField(w, "completeUserName", null);
                    XposedHelpers.setObjectField(w, "reason", null);
                    XposedHelpers.setObjectField(w, "abnormalReason", null);
                    XposedHelpers.setObjectField(w, "isFinished", false);
                    XposedHelpers.setObjectField(w, "isUpload", false);
                    XposedHelpers.callStaticMethod(cache, "updateTaskWork", w);
                }
                XposedHelpers.setObjectField(dbArea, "isSigned", false);
                XposedHelpers.setObjectField(dbArea, "signStaffId", null);
                XposedHelpers.setObjectField(dbArea, "signStaffName", null);
                XposedHelpers.setObjectField(dbArea, "payCardType", null);
                XposedHelpers.setObjectField(dbArea, "cardTime", null);
                XposedHelpers.setObjectField(dbArea, "signInReason", null);
                XposedHelpers.setObjectField(dbArea, "remark", null);
                XposedHelpers.setIntField(dbArea, "finishNum", 0);
                XposedHelpers.setIntField(dbArea, "abnormalNum", 0);
                if (!works.isEmpty()) {
                    XposedHelpers.setIntField(dbArea, "totalNum", works.size());
                }
                XposedHelpers.setBooleanField(dbArea, "isUpload", false);
                XposedHelpers.callStaticMethod(cache, "updateTaskArea", dbArea);
                ModuleConfig.setAreaImei(tableNo, areaId, "");
                refreshTaskAreaScreen(cl);
                XLog.i("bridge", "reset area to uncheck: " + tableNo + "/" + areaId);
                return "已重置该巡检点为未签到 / 未检";
            }

            boolean isNormal = req.resultMode == RESULT_NORMAL;
            int abnormalCount = 0;
            for (Object w : works) {
                String concluseVal = resolveConcluseText(w, isNormal, null);
                XposedHelpers.setObjectField(w, "taskDetailState", WORK_CHECKED);
                XposedHelpers.setObjectField(w, "realValue", isNormal ? CONC_NORMAL : CONC_ABNORMAL);
                XposedHelpers.setObjectField(w, "concluse", concluseVal);
                XposedHelpers.setObjectField(w, "completeDate", Long.valueOf(req.cardTime));
                XposedHelpers.setObjectField(w, "completeUser", req.staffId);
                XposedHelpers.setObjectField(w, "completeUserName", req.staffName);
                XposedHelpers.setObjectField(w, "reason", isNormal ? null : emptyToNull(req.abnormalReason));
                if (isNormal) {
                    XposedHelpers.setObjectField(w, "abnormalReason", null);
                }
                XposedHelpers.setBooleanField(w, "isFinished", true);
                XposedHelpers.setBooleanField(w, "isUpload", false);
                XposedHelpers.callStaticMethod(cache, "updateTaskWork", w);
                if (!isNormal) abnormalCount++;
            }

            Object payCard = XposedHelpers.newInstance(
                    cls(cl, CLS_BASE_ID_VALUE),
                    req.manualSign ? PAY_MANUAL : PAY_CARD,
                    req.manualSign ? "手工签到" : "刷卡签到"
            );
            Object signReasonObj = (req.manualSign && !TextUtils.isEmpty(req.signReasonId))
                    ? XposedHelpers.newInstance(cls(cl, CLS_STRING_ID), req.signReasonId)
                    : null;

            XposedHelpers.setObjectField(dbArea, "signStaffId", req.staffId);
            XposedHelpers.setObjectField(dbArea, "signStaffName", req.staffName);
            XposedHelpers.setObjectField(dbArea, "cardTime", Long.valueOf(req.cardTime));
            XposedHelpers.setObjectField(dbArea, "payCardType", payCard);
            XposedHelpers.setObjectField(dbArea, "signInReason", signReasonObj);
            XposedHelpers.setObjectField(dbArea, "remark", emptyToNull(req.signRemark));
            if (TextUtils.isEmpty(str(dbArea, "clockCoordinate"))) {
                XposedHelpers.setObjectField(dbArea, "clockCoordinate", "{\"lat\":0.0,\"lon\":0.0}");
            }
            XposedHelpers.setBooleanField(dbArea, "isSigned", true);
            XposedHelpers.setBooleanField(dbArea, "isUpload", false);
            int total = works.isEmpty() ? Math.max(1, intField(dbArea, "totalNum")) : works.size();
            XposedHelpers.setIntField(dbArea, "totalNum", total);
            XposedHelpers.setIntField(dbArea, "finishNum", total);
            XposedHelpers.setIntField(dbArea, "abnormalNum", abnormalCount);

            XposedHelpers.callStaticMethod(cache, "updateTaskArea", dbArea);
            ModuleConfig.setAreaImei(tableNo, areaId, req.imei);
            CompletedArchiveHook.syncIfArchived(cl, dbTask, getTaskAreas(cl, tableNo));

            refreshTaskAreaScreen(cl);
            XLog.i("bridge", "saved area " + tableNo + "/" + areaId
                    + " staff=" + req.staffName + " time=" + TimeRules.formatFull(req.cardTime)
                    + " manual=" + req.manualSign + " normal=" + isNormal
                    + " imei=" + (req.imei == null ? "" : req.imei));
            return "已保存到本地：" + str(dbArea, "name") + "（" + total + "/" + total + "）";
        } catch (Throwable t) {
            XLog.e("bridge", "saveAreaPoint failed", t);
            return "保存失败：" + t.getMessage();
        }
    }

    /**
     * 保存单条巡检项（XJTaskWorkDTO），并重新统计所属区域的完成数与异常数。
     */
    public static String saveSingleWorkItem(ClassLoader cl, Object work, WorkEditRequest req) {
        try {
            String tableNo = str(work, "tableNo");
            String areaId = str(work, "areaId");
            String workId = str(work, "id");
            Class<?> cache = cls(cl, CLS_CACHE);

            if (req.resultMode == RESULT_UNCHECK) {
                XposedHelpers.setObjectField(work, "taskDetailState", WORK_UNCHECK);
                XposedHelpers.setObjectField(work, "realValue", null);
                XposedHelpers.setObjectField(work, "concluse", null);
                XposedHelpers.setObjectField(work, "completeDate", null);
                XposedHelpers.setObjectField(work, "completeUser", null);
                XposedHelpers.setObjectField(work, "completeUserName", null);
                XposedHelpers.setObjectField(work, "reason", null);
                XposedHelpers.setObjectField(work, "abnormalReason", null);
                XposedHelpers.setBooleanField(work, "isFinished", false);
                XposedHelpers.setBooleanField(work, "isUpload", false);
            } else if (req.resultMode == RESULT_SKIP) {
                XposedHelpers.setObjectField(work, "taskDetailState", WORK_SKIP);
                XposedHelpers.setObjectField(work, "realValue", null);
                XposedHelpers.setObjectField(work, "concluse", null);
                XposedHelpers.setObjectField(work, "completeDate", Long.valueOf(req.completeDate));
                XposedHelpers.setObjectField(work, "completeUser", req.staffId);
                XposedHelpers.setObjectField(work, "completeUserName", req.staffName);
                XposedHelpers.setObjectField(work, "skipReason", emptyToNull(req.remark));
                XposedHelpers.setBooleanField(work, "isFinished", true);
                XposedHelpers.setBooleanField(work, "isUpload", false);
            } else {
                boolean isNormal = req.resultMode == RESULT_NORMAL;
                String concluseVal = resolveConcluseText(work, isNormal, req.customValue);
                XposedHelpers.setObjectField(work, "taskDetailState", WORK_CHECKED);
                XposedHelpers.setObjectField(work, "realValue", isNormal ? CONC_NORMAL : CONC_ABNORMAL);
                XposedHelpers.setObjectField(work, "concluse", concluseVal);
                XposedHelpers.setObjectField(work, "completeDate", Long.valueOf(req.completeDate));
                XposedHelpers.setObjectField(work, "completeUser", req.staffId);
                XposedHelpers.setObjectField(work, "completeUserName", req.staffName);
                XposedHelpers.setObjectField(work, "reason", isNormal ? null : emptyToNull(req.abnormalReason));
                XposedHelpers.setObjectField(work, "remark", emptyToNull(req.remark));
                if (isNormal) {
                    XposedHelpers.setObjectField(work, "abnormalReason", null);
                }
                XposedHelpers.setBooleanField(work, "isFinished", true);
                XposedHelpers.setBooleanField(work, "isUpload", false);
            }
            XposedHelpers.callStaticMethod(cache, "updateTaskWork", work);
            ModuleConfig.setWorkImei(tableNo, workId, req.imei);

            // 回算区域 finishNum / abnormalNum
            Object area = getTaskArea(cl, tableNo, areaId);
            if (area != null) {
                List<Object> allWorks = getTaskWorks(cl, tableNo, areaId);
                int finished = 0;
                int abnormal = 0;
                for (Object w : allWorks) {
                    boolean f = Boolean.TRUE.equals(XposedHelpers.callMethod(w, "getIsFinished"));
                    if (f) {
                        finished++;
                        if (CONC_ABNORMAL.equals(str(w, "realValue"))) abnormal++;
                    }
                }
                XposedHelpers.setIntField(area, "totalNum", allWorks.size());
                XposedHelpers.setIntField(area, "finishNum", finished);
                XposedHelpers.setIntField(area, "abnormalNum", abnormal);
                XposedHelpers.setBooleanField(area, "isUpload", false);
                XposedHelpers.callStaticMethod(cache, "updateTaskArea", area);
            }
            refreshTaskAreaScreen(cl);
            return "巡检项已保存到本地";
        } catch (Throwable t) {
            XLog.e("bridge", "saveSingleWorkItem failed", t);
            return "保存巡检项失败：" + t.getMessage();
        }
    }

    /** 读取 XJTaskDTO.executeUser.id（本地记录的开始执行人 ID） */
    public static String readExecuteUserId(Object task) {
        if (task == null) return "";
        try {
            Object exec = XposedHelpers.getObjectField(task, "executeUser");
            if (exec != null) return str(exec, "id");
        } catch (Throwable ignored) {}
        return "";
    }

    /**
     * 设置本地实际开始时间（严禁单独上传服务器）。
     * 状态策略：待检 → 自动置为「进行中」；进行中 / 已检 → 保持当前状态不变。
     * 同时更新本地 executeUser 与操作日志 log 中的「开始任务」时间与人员姓名（就地覆盖，不重复堆叠）。
     */
    public static String saveLocalStartTime(
            ClassLoader cl,
            Object task,
            long startTimeMs,
            boolean clearDelayReason,
            String starterStaffId,
            String starterStaffName
    ) {
        try {
            String tableNo = str(task, "tableNo");
            Object dbTask = getTaskByTableNo(cl, tableNo);
            if (dbTask == null) dbTask = task;

            StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
            String sid = !TextUtils.isEmpty(starterStaffId) ? starterStaffId.trim() : me.staffId;
            String sname = !TextUtils.isEmpty(starterStaffName) ? starterStaffName.trim() : me.name;

            XposedHelpers.setObjectField(dbTask, "actualStartTime", Long.valueOf(startTimeMs));
            if (clearDelayReason) {
                XposedHelpers.setObjectField(dbTask, "delayedStartReason", "");
            }

            String curState = idValueId(dbTask, "taskState");
            if (TextUtils.isEmpty(curState) || STATE_ISSUED.equals(curState)) {
                Object state = XposedHelpers.newInstance(
                        cls(cl, CLS_BASE_ID_VALUE), STATE_RUNNING, "进行中");
                XposedHelpers.setObjectField(dbTask, "taskState", state);
            }
            if (!TextUtils.isEmpty(sid)) {
                Object exec = XposedHelpers.newInstance(cls(cl, CLS_STRING_ID), sid);
                XposedHelpers.setObjectField(dbTask, "executeUser", exec);
            }
            String nextLog = TaskLogRules.upsertLogEntry(
                    str(dbTask, "log"), startTimeMs, sname, "开始任务", "开始任务");
            XposedHelpers.setObjectField(dbTask, "log", nextLog);

            XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "updateTask", dbTask);
            CompletedArchiveHook.syncIfArchived(cl, dbTask, getTaskAreas(cl, tableNo));
            refreshTaskHeaderAndAreas(cl);
            XLog.i("bridge", "saved local startTime=" + TimeRules.formatFull(startTimeMs)
                    + " tableNo=" + tableNo + " starter=" + sname + "(" + sid + ")");
            return "已写入本地实际开始时间（绝不上传）：" + TimeRules.formatFull(startTimeMs);
        } catch (Throwable t) {
            XLog.e("bridge", "saveLocalStartTime failed", t);
            return "写入开始时间失败：" + t.getMessage();
        }
    }

    /**
     * 设置本地实际结束时间（仅写本地；如需上传，由调用方在二次确认后单独调用 uploadTaskOrArea）。
     */
    public static String saveLocalEndTime(
            ClassLoader cl,
            Object task,
            long endTimeMs,
            boolean markCompleted,
            boolean clearDelayReason,
            String staffId,
            String staffName
    ) {
        try {
            String tableNo = str(task, "tableNo");
            Object dbTask = getTaskByTableNo(cl, tableNo);
            if (dbTask == null) dbTask = task;

            StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
            String sid = !TextUtils.isEmpty(staffId) ? staffId.trim() : me.staffId;
            String sname = !TextUtils.isEmpty(staffName) ? staffName.trim() : me.name;

            XposedHelpers.setObjectField(dbTask, "actualEndTime", Long.valueOf(endTimeMs));
            if (clearDelayReason) {
                XposedHelpers.setObjectField(dbTask, "delayedEndReason", "");
            }
            if (!TextUtils.isEmpty(sid)) {
                XposedHelpers.setObjectField(dbTask, "completeStaff", sid);
            }
            if (!TextUtils.isEmpty(sname)) {
                XposedHelpers.setObjectField(dbTask, "completeStaffName", sname);
            }
            if (markCompleted) {
                Object state = XposedHelpers.newInstance(
                        cls(cl, CLS_BASE_ID_VALUE), STATE_COMPLETED, "已检");
                XposedHelpers.setObjectField(dbTask, "taskState", state);
                XposedHelpers.setBooleanField(dbTask, "isFinished", true);
                String nextLog = TaskLogRules.upsertLogEntry(
                        str(dbTask, "log"), endTimeMs, sname, "结束任务", "结束任务");
                XposedHelpers.setObjectField(dbTask, "log", nextLog);
            }
            XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "updateTask", dbTask);
            ModuleConfig.setLastAppliedEndMs(endTimeMs);
            CompletedArchiveHook.syncIfArchived(cl, dbTask, getTaskAreas(cl, tableNo));
            refreshTaskHeaderAndAreas(cl);
            XLog.i("bridge", "saved local endTime=" + TimeRules.formatFull(endTimeMs)
                    + " tableNo=" + tableNo + " markCompleted=" + markCompleted);
            return "已写入本地实际结束时间：" + TimeRules.formatFull(endTimeMs);
        } catch (Throwable t) {
            XLog.e("bridge", "saveLocalEndTime failed", t);
            return "写入结束时间失败：" + t.getMessage();
        }
    }

    /**
     * 已检任务同时保存本地实际开始时间 + 实际结束时间（及开始人 / 完成人），纯本地写入。
     */
    public static String saveLocalStartAndEndTime(
            ClassLoader cl,
            Object task,
            long startTimeMs,
            String starterStaffId,
            String starterStaffName,
            boolean clearDelayStart,
            long endTimeMs,
            String finisherStaffId,
            String finisherStaffName,
            boolean clearDelayEnd
    ) {
        try {
            String tableNo = str(task, "tableNo");
            Object dbTask = getTaskByTableNo(cl, tableNo);
            if (dbTask == null) dbTask = task;

            StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
            String sId = !TextUtils.isEmpty(starterStaffId) ? starterStaffId.trim() : me.staffId;
            String sName = !TextUtils.isEmpty(starterStaffName) ? starterStaffName.trim() : me.name;
            String fId = !TextUtils.isEmpty(finisherStaffId) ? finisherStaffId.trim() : me.staffId;
            String fName = !TextUtils.isEmpty(finisherStaffName) ? finisherStaffName.trim() : me.name;

            if (startTimeMs > 0L) {
                XposedHelpers.setObjectField(dbTask, "actualStartTime", Long.valueOf(startTimeMs));
                if (!TextUtils.isEmpty(sId)) {
                    XposedHelpers.setObjectField(dbTask, "executeUser",
                            XposedHelpers.newInstance(cls(cl, CLS_STRING_ID), sId));
                }
            }
            if (clearDelayStart) {
                XposedHelpers.setObjectField(dbTask, "delayedStartReason", "");
            }

            if (endTimeMs > 0L) {
                XposedHelpers.setObjectField(dbTask, "actualEndTime", Long.valueOf(endTimeMs));
            }
            if (clearDelayEnd) {
                XposedHelpers.setObjectField(dbTask, "delayedEndReason", "");
            }
            if (!TextUtils.isEmpty(fId)) {
                XposedHelpers.setObjectField(dbTask, "completeStaff", fId);
            }
            if (!TextUtils.isEmpty(fName)) {
                XposedHelpers.setObjectField(dbTask, "completeStaffName", fName);
            }

            Object state = XposedHelpers.newInstance(
                    cls(cl, CLS_BASE_ID_VALUE), STATE_COMPLETED, "已检");
            XposedHelpers.setObjectField(dbTask, "taskState", state);
            XposedHelpers.setBooleanField(dbTask, "isFinished", true);

            String log = str(dbTask, "log");
            if (startTimeMs > 0L) {
                log = TaskLogRules.upsertLogEntry(log, startTimeMs, sName, "开始任务", "开始任务");
            }
            if (endTimeMs > 0L) {
                log = TaskLogRules.upsertLogEntry(log, endTimeMs, fName, "结束任务", "结束任务");
            }
            XposedHelpers.setObjectField(dbTask, "log", log);

            XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "updateTask", dbTask);
            if (endTimeMs > 0L) ModuleConfig.setLastAppliedEndMs(endTimeMs);
            CompletedArchiveHook.syncIfArchived(cl, dbTask, getTaskAreas(cl, tableNo));
            refreshTaskHeaderAndAreas(cl);
            XLog.i("bridge", "saved local start+end tableNo=" + tableNo
                    + " start=" + TimeRules.formatFull(startTimeMs)
                    + " end=" + TimeRules.formatFull(endTimeMs));
            return "已更新本地开始与结束时间";
        } catch (Throwable t) {
            XLog.e("bridge", "saveLocalStartAndEndTime failed", t);
            return "写入开始与结束时间失败：" + t.getMessage();
        }
    }

    /** 提取巡检路线名称（优先 taskName，回退 workRoute.name）。 */
    public static String resolveRouteName(Object task) {
        if (task == null) return "";
        String tn = str(task, "taskName");
        if (!TextUtils.isEmpty(tn)) return tn;
        try {
            Object wr = XposedHelpers.getObjectField(task, "workRoute");
            if (wr != null) {
                String wn = str(wr, "name");
                if (!TextUtils.isEmpty(wn)) return wn;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /**
     * 为本地任务附带经服务端核验的签名文件（若任务本地已有有效手写签名则保留不覆盖）。
     * 返回值：1=新附带了账户签名，0=沿用已有手写签名，-1=无可用签名文件。
     */
    public static int attachVerifiedSignIfMissing(
            ClassLoader cl,
            Object task,
            String staffId,
            String verifiedAccountSignPath
    ) {
        if (task == null) return -1;
        String tableNo = str(task, "tableNo");
        Object dbTask = getTaskByTableNo(cl, tableNo);
        if (dbTask == null) dbTask = task;
        String existingSign = str(dbTask, "signPicPath");
        if (AccountSignatureStore.isValidImageFile(existingSign)) {
            return 0;
        }
        String preparedPath = AccountSignatureStore.prepareTaskSignatureFile(
                cl, tableNo, staffId, verifiedAccountSignPath);
        if (TextUtils.isEmpty(preparedPath)) {
            return -1;
        }
        XposedHelpers.setObjectField(dbTask, "signPicPath", preparedPath);
        XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "updateTask", dbTask);
        XLog.i("bridge", "attached verified account signature for " + tableNo + " -> " + preparedPath);
        return 1;
    }

    /**
     * 收集「同计划时间段 + 同巡检人」的其他任务实际执行时间区间（仅查本地库与内存快照，零网络请求）。
     */
    public static List<ConflictRules.Interval> collectSameSlotPeerIntervals(
            ClassLoader cl,
            Object currentTask,
            String staffId,
            String staffName
    ) {
        List<ConflictRules.Interval> out = new ArrayList<>();
        if (currentTask == null) return out;
        String curTableNo = str(currentTask, "tableNo");
        long planStart = longField(currentTask, "startTime");
        long planEnd = longField(currentTask, "endTime");
        if (planStart <= 0L || planEnd <= planStart) return out;

        String normSid = staffId == null ? "" : staffId.trim();
        String normName = staffName == null ? "" : staffName.trim();
        java.util.Set<String> seenTableNos = new java.util.HashSet<>();
        seenTableNos.add(curTableNo);

        // 1) 本地数据库中同计划时间段、同人的其他任务
        for (Object other : allTasks(cl)) {
            if (other == null) continue;
            String tno = str(other, "tableNo");
            if (TextUtils.isEmpty(tno) || !seenTableNos.add(tno)) continue;

            long oPlanStart = longField(other, "startTime");
            long oPlanEnd = longField(other, "endTime");
            if (!ConflictRules.planSlotsOverlap(planStart, planEnd, oPlanStart, oPlanEnd)) continue;

            long aStart = longField(other, "actualStartTime");
            long aEnd = longField(other, "actualEndTime");
            List<Object> areas = getTaskAreas(cl, tno);
            long minPt = Long.MAX_VALUE;
            long maxPt = 0L;
            boolean areaStaffMatched = false;
            for (Object a : areas) {
                if (a == null) continue;
                long ct = longField(a, "cardTime");
                if (boolField(a, "isSigned") && ct > 0L) {
                    if (ct < minPt) minPt = ct;
                    if (ct > maxPt) maxPt = ct;
                    String aSid = str(a, "signStaffId");
                    String aName = str(a, "signStaffName");
                    if ((!normSid.isEmpty() && normSid.equals(aSid))
                            || (!normName.isEmpty() && normName.equals(aName))) {
                        areaStaffMatched = true;
                    }
                }
            }
            if (minPt == Long.MAX_VALUE) minPt = 0L;

            // 判断是否属于同一人（执行人 / 完成人 / 巡检点签到人任意命中）
            String execId = readExecuteUserId(other);
            String compId = str(other, "completeStaff");
            String compName = str(other, "completeStaffName");
            boolean staffMatched = areaStaffMatched
                    || (!normSid.isEmpty() && (normSid.equals(execId) || normSid.equals(compId)))
                    || (!normName.isEmpty() && normName.equals(compName));
            if (!staffMatched) continue;

            long ivStart = aStart > 0L ? aStart : minPt;
            long ivEnd = aEnd > 0L ? aEnd : maxPt;
            if (ivStart > 0L && ivEnd > ivStart) {
                out.add(new ConflictRules.Interval(tno, resolveRouteName(other), ivStart, ivEnd));
            }
        }

        // 2) 内存中的服务端快照（涵盖已上传或已归档的同时段同人任务）
        for (ServerSnapshotStore.TaskSnapshot snap : ServerSnapshotStore.allSnapshots()) {
            if (snap == null || TextUtils.isEmpty(snap.tableNo) || !seenTableNos.add(snap.tableNo)) continue;
            long sStart = snap.actualStartTime;
            long sEnd = snap.actualEndTime;
            if (sStart <= 0L || sEnd <= sStart) continue;
            if (!ConflictRules.planSlotsOverlap(planStart, planEnd, sStart, sEnd)) continue;

            boolean matched = (!normSid.isEmpty() && (normSid.equals(snap.executeUserId) || normSid.equals(snap.completeStaffId)))
                    || (!normName.isEmpty() && (normName.equals(snap.bestStarterName()) || normName.equals(snap.bestFinisherName())));
            if (!matched) {
                for (ServerSnapshotStore.AreaRecord ar : snap.areas.values()) {
                    if (ar == null) continue;
                    if ((!normSid.isEmpty() && normSid.equals(ar.signStaffId))
                            || (!normName.isEmpty() && normName.equals(ar.signStaffName))) {
                        matched = true;
                        break;
                    }
                }
            }
            if (matched) {
                out.add(new ConflictRules.Interval(snap.tableNo, snap.tableNo, sStart, sEnd));
            }
        }

        return out;
    }

    /**
     * 一键应用整单随机时间到本地（开始时间 + 所有巡检点签到/完成时间 + 结束时间），纯本地不上传。
     */
    public static String applyScheduleToTask(
            ClassLoader cl,
            Object task,
            TimeRules.GeneratedSchedule sched,
            String staffId,
            String staffName,
            boolean manualSign,
            String signReasonId
    ) {
        return applyScheduleToTask(cl, task, null, sched, staffId, staffName, manualSign, signReasonId, false, null);
    }

    /**
     * 一键应用整单随机时间到本地；支持传入自定义排序后的 orderedAreas 列表，
     * 以及当 autoMarkCompleted=true 且提供经服务端核验的签名图路径时自动置为「已检」并附带签名。
     */
    public static String applyScheduleToTask(
            ClassLoader cl,
            Object task,
            List<Object> orderedAreas,
            TimeRules.GeneratedSchedule sched,
            String staffId,
            String staffName,
            boolean manualSign,
            String signReasonId,
            boolean autoMarkCompleted,
            String verifiedAccountSignPath
    ) {
        try {
            String tableNo = str(task, "tableNo");
            List<Object> areas = (orderedAreas != null && !orderedAreas.isEmpty())
                    ? orderedAreas : getTaskAreas(cl, tableNo);
            saveLocalStartTime(cl, task, sched.start, false, staffId, staffName);
            for (int i = 0; i < areas.size() && i < sched.points.size(); i++) {
                Object area = areas.get(i);
                AreaEditRequest req = new AreaEditRequest();
                req.staffId = staffId;
                req.staffName = staffName;
                req.cardTime = sched.points.get(i);
                req.imei = ModuleConfig.getAreaImei(tableNo, str(area, "id"));
                req.manualSign = manualSign;
                req.signReasonId = signReasonId;
                req.resultMode = RESULT_NORMAL;
                saveAreaPoint(cl, task, area, req);
            }

            boolean doMarkCompleted = false;
            boolean attachedAutoSign = false;
            if (autoMarkCompleted) {
                int signRes = attachVerifiedSignIfMissing(cl, task, staffId, verifiedAccountSignPath);
                if (signRes >= 0) {
                    doMarkCompleted = true;
                    attachedAutoSign = (signRes == 1);
                } else {
                    XLog.i("bridge", "skip auto-complete for " + tableNo + ": verified signature file unavailable");
                }
            }

            saveLocalEndTime(cl, task, sched.end, doMarkCompleted, false, staffId, staffName);
            refreshTaskHeaderAndAreas(cl);
            if (doMarkCompleted) {
                return "已写入本地并置为「已检」（" + (attachedAutoSign ? "已自动附带账户签名" : "沿用已有签名")
                        + "，共 " + areas.size() + " 个巡检点），未上传";
            }
            if (autoMarkCompleted) {
                return "已写入时间与 " + areas.size() + " 个巡检点（签名文件未就绪，未自动置为已检），未上传";
            }
            return "已按规则写入本地（开始 + " + areas.size() + " 个巡检点 + 结束时间），未上传";
        } catch (Throwable t) {
            XLog.e("bridge", "applyScheduleToTask failed", t);
            return "批量写入失败：" + t.getMessage();
        }
    }

    /**
     * 触发原版离线打包上传（只传当前这 1 条任务，不乱传其它任务；严格受 UploadGateHook 闸门控制）。
     */
    public static String uploadTaskOrArea(
            ClassLoader cl,
            Object task,
            String areaId,
            UploadMode mode,
            boolean clearDelayEnd
    ) {
        try {
            String tableNo = str(task, "tableNo");
            Object dbTask = getTaskByTableNo(cl, tableNo);
            if (dbTask == null) dbTask = task;

            Object ctrl = findActiveUploadController(cl);
            if (ctrl == null) {
                return "未找到上传控制器（请在任务窗口中操作）";
            }

            PayloadHook.armNextUploadScope(tableNo, mode, clearDelayEnd);
            List<Object> single = new ArrayList<>();
            single.add(dbTask);

            XLog.i("upload", "trigger upload tableNo=" + tableNo + " areaId=" + areaId
                    + " mode=" + mode + " SAFE_MODE=" + ModuleConfig.isSafeMode());
            if (TextUtils.isEmpty(areaId)) {
                XposedHelpers.callMethod(ctrl, "uploadTasks", single);
            } else {
                XposedHelpers.callMethod(ctrl, "uploadTasks", single, areaId);
            }
            if (ModuleConfig.isSafeMode()) {
                return "安全模式已开启：上传已被闸门拦截（零外传），可在设置中查看打包预览";
            }
            return "已发起上传，请关注进度提示";
        } catch (Throwable t) {
            XLog.e("upload", "uploadTaskOrArea failed", t);
            return "发起上传失败：" + t.getMessage();
        }
    }

    /**
     * 取消领取任务（changeState = PATROL_taskState/notIssued），真正订阅 RxJava Flowable 并回传结果！
     */
    public static void cancelClaimTask(
            final ClassLoader cl,
            final Object task,
            final boolean deleteLocalOnSuccess,
            final ActionCallback cb
    ) {
        final String taskId = str(task, "id");
        final String tableNo = str(task, "tableNo");
        if (TextUtils.isEmpty(taskId)) {
            postCb(cb, false, "任务缺少服务端 ID，无法取消领取");
            return;
        }
        try {
            Map<String, Object> map = new HashMap<>();
            map.put("changeState", STATE_NOT_ISSUED);
            List<String> ids = new ArrayList<>();
            ids.add(taskId);
            map.put("idList", ids);
            try {
                Class<?> logBoCls = cls(cl, CLS_LOG_BO);
                Object logBo = XposedHelpers.newInstance(logBoCls);
                map.put("mobileVersion", XposedHelpers.getObjectField(logBo, "mobileVersion"));
                map.put("equipmentModel", XposedHelpers.getObjectField(logBo, "equipmentModel"));
                map.put("macAddress", XposedHelpers.getObjectField(logBo, "macAddress"));
            } catch (Throwable ignored) {}

            XLog.i("claim", "cancelClaim tableNo=" + tableNo + " id=" + taskId
                    + " SAFE_MODE=" + ModuleConfig.isSafeMode());
            Object flowable = XposedHelpers.callStaticMethod(
                    cls(cl, CLS_COMMON_HTTP), "updateTasksState", map);

            if (ModuleConfig.isSafeMode() || flowable == null) {
                postCb(cb, true, "安全模式已拦截取消领取请求（id=" + taskId + "，未真实外传）");
                return;
            }

            Class<?> consumerCls = cls(cl, "io.reactivex.functions.Consumer");
            Object onNext = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> {
                if ("accept".equals(method.getName()) && args != null && args.length >= 1) {
                    Object resp = args[0];
                    boolean ok = resp != null && boolField(resp, "success");
                    String msg = resp == null ? "服务端返回为空" : str(resp, "msg");
                    if (msg.isEmpty() && resp != null) msg = str(resp, "message");
                    if (ok && deleteLocalOnSuccess) {
                        deleteLocalTask(cl, task);
                    }
                    postCb(cb, ok, ok ? "已取消领取（" + tableNo + "）" : ("取消领取失败：" + msg));
                }
                return null;
            });
            Object onError = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> {
                if ("accept".equals(method.getName()) && args != null && args.length >= 1) {
                    postCb(cb, false, "取消领取网络异常：" + args[0]);
                }
                return null;
            });
            XposedHelpers.callMethod(flowable, "subscribe", onNext, onError);
        } catch (Throwable t) {
            XLog.e("claim", "cancelClaimTask failed", t);
            postCb(cb, false, "取消领取调用失败：" + t.getMessage());
        }
    }

    /** 仅删除本地缓存中的该任务（断网调试清理用，绝不联网） */
    public static String deleteLocalTask(ClassLoader cl, Object task) {
        try {
            String tableNo = str(task, "tableNo");
            Object dbTask = getTaskByTableNo(cl, tableNo);
            if (dbTask == null) dbTask = task;
            XposedHelpers.callStaticMethod(cls(cl, CLS_CACHE), "deleteTask", dbTask);
            refreshHomeScreen();
            XLog.i("bridge", "deleted local task " + tableNo);
            return "已从本地缓存移除任务：" + tableNo;
        } catch (Throwable t) {
            XLog.e("bridge", "deleteLocalTask failed", t);
            return "本地移除失败：" + t.getMessage();
        }
    }

    /** 纯本地装配上传 JSON 预览（不联网、不改库），同时落盘一份 pack_preview.json 方便 adb 核对 */
    public static String buildPreviewJson(ClassLoader cl, Object taskOrNull, String areaIdOrNull, UploadMode mode) {
        try {
            List<Object> tasks = new ArrayList<>();
            if (taskOrNull != null) {
                Object dbTask = getTaskByTableNo(cl, str(taskOrNull, "tableNo"));
                tasks.add(dbTask != null ? dbTask : taskOrNull);
            } else {
                tasks.addAll(allTasks(cl));
            }
            if (tasks.isEmpty()) return "本地暂无巡检任务数据";
            String scopeTableNo = taskOrNull != null ? str(taskOrNull, "tableNo") : null;
            if (mode != null && mode != UploadMode.FULL_TASK) {
                PayloadHook.armNextUploadScope(scopeTableNo, mode, false);
            }
            Object bos = XposedHelpers.newInstance(
                    cls(cl, CLS_UPLOAD_BOS),
                    new Class<?>[]{boolean.class, boolean.class, String.class, List.class, List.class},
                    Boolean.FALSE, Boolean.FALSE, areaIdOrNull, tasks, null
            );
            String json = (String) XposedHelpers.callStaticMethod(cls(cl, CLS_GSON), "gsonString", bos);
            savePreviewFile(json);
            return json == null ? "{}" : json;
        } catch (Throwable t) {
            XLog.e("bridge", "buildPreviewJson failed", t);
            return "预览装配失败：" + t;
        }
    }

    private static void savePreviewFile(String json) {
        if (json == null) return;
        Context ctx = ModuleConfig.appContext();
        if (ctx == null) return;
        try {
            File ext = ctx.getExternalFilesDir(null);
            if (ext == null) return;
            File dir = new File(ext, "sdyl_xposed");
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File out = new File(dir, "pack_preview.json");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
    }

    private static Object findActiveUploadController(ClassLoader cl) {
        Activity act = lastTaskAreaActivity.get();
        if (act != null && !act.isFinishing()) {
            try {
                Object ctrl = XposedHelpers.callMethod(act, "getController", cls(cl, CLS_UPLOAD_CTRL));
                if (ctrl != null) {
                    rememberUploadController(ctrl);
                    return ctrl;
                }
            } catch (Throwable ignored) {}
        }
        return lastUploadController.get();
    }

    /** 刷新任务详情页区域列表 */
    public static void refreshTaskAreaScreen(final ClassLoader cl) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Activity act = lastTaskAreaActivity.get();
                    if (act != null && !act.isFinishing()) {
                        Object refreshCtrl = XposedHelpers.getObjectField(act, "refreshListController");
                        if (refreshCtrl != null) {
                            XposedHelpers.callMethod(refreshCtrl, "refreshBegin");
                            return;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    /** 同时刷新任务详情页头部状态（开始/结束按钮、状态标签）和区域列表 */
    public static void refreshTaskHeaderAndAreas(final ClassLoader cl) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                try {
                    // 发送 XJUpdateTaskStateController + Boolean.TRUE：
                    // XJUpdateTaskInfoController.onEvent 会更新头部，XJTaskAreaActivity.onEvent 会刷新列表（不触发自动上传/关闭）
                    Object ev = XposedHelpers.newInstance(
                            cls(cl, CLS_BASE_EVENT),
                            new Class<?>[]{Class.class, Object.class},
                            cls(cl, CLS_UPDATE_STATE_CTRL),
                            Boolean.TRUE
                    );
                    Object bus = XposedHelpers.callStaticMethod(cls(cl, CLS_EVENT_BUS), "getDefault");
                    XposedHelpers.callMethod(bus, "post", ev);
                } catch (Throwable t) {
                    XLog.e("bridge", "refreshTaskHeaderAndAreas event failed", t);
                    refreshTaskAreaScreen(cl);
                }
            }
        });
    }

    public static void refreshHomeScreen() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Activity act = lastHomeActivity.get();
                    if (act != null && !act.isFinishing()) {
                        Object refreshCtrl = XposedHelpers.getObjectField(act, "refreshListController");
                        if (refreshCtrl != null) {
                            XposedHelpers.callMethod(refreshCtrl, "refreshBegin");
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    /** 根据原版巡检项输入类型智能决定 concluse 文本（是否型→是/否，其它→默认值或正常/异常） */
    private static String resolveConcluseText(Object work, boolean isNormal, String customValue) {
        if (!TextUtils.isEmpty(customValue)) return customValue.trim();
        boolean isWhether = false;
        try {
            Object std = XposedHelpers.getObjectField(work, "inputStandardCode");
            if (std != null) {
                Object editType = XposedHelpers.getObjectField(std, "editType");
                if (editType != null && EDIT_WHETHER.equals(str(editType, "id"))) {
                    isWhether = true;
                }
                if (!isWhether) {
                    String cand = str(std, "valueName");
                    if (cand.contains("是") && cand.contains("否")) isWhether = true;
                }
            }
        } catch (Throwable ignored) {}
        String defVal = str(work, "defaultVal");
        if ("是".equals(defVal) || "否".equals(defVal)) isWhether = true;

        if (isWhether) {
            return isNormal ? "是" : "否";
        }
        if (isNormal && !TextUtils.isEmpty(defVal)) {
            return defVal;
        }
        return isNormal ? "正常" : "异常";
    }

    private static void postCb(final ActionCallback cb, final boolean ok, final String msg) {
        if (cb == null) return;
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                cb.onDone(ok, msg);
            }
        });
    }

    public static String str(Object obj, String field) {
        if (obj == null) return "";
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            if (v == null) return "";
            String s = String.valueOf(v);
            return "null".equals(s) ? "" : s;
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static long longField(Object obj, String field) {
        if (obj == null) return 0L;
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            if (v instanceof Number) return ((Number) v).longValue();
        } catch (Throwable ignored) {}
        return 0L;
    }

    public static int intField(Object obj, String field) {
        if (obj == null) return 0;
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {}
        return 0;
    }

    public static boolean boolField(Object obj, String field) {
        if (obj == null) return false;
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable ignored) {}
        return false;
    }

    public static String idValueId(Object parent, String field) {
        if (parent == null) return "";
        try {
            Object sub = XposedHelpers.getObjectField(parent, field);
            if (sub == null) return "";
            Object id = XposedHelpers.callMethod(sub, "getId");
            return id == null ? "" : String.valueOf(id);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String idValueText(Object parent, String field) {
        if (parent == null) return "";
        try {
            Object sub = XposedHelpers.getObjectField(parent, field);
            if (sub == null) return "";
            Object v = XposedHelpers.callMethod(sub, "getValue");
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String emptyToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}

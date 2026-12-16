package com.sdyl.xposed;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 服务端巡检任务/巡检点状态快照缓存（纯只读采集，绝不发起任何写入请求）：
 * - 被动拦截 XJTaskListController / CompletedArchiveHook / DateCalendarFilterHook 收到的服务端任务数据；
 * - 支持在联网打开弹窗时按单号发起一次轻量只读查询（/msService/PATROL/getMyTaskListArea），补全各巡检点服务端记录；
 * - 解析原版 log 字段（"yyyy-MM-dd HH:mm:ss 姓名 领取任务；... 开始任务；... 结束任务"），
 *   为各编辑弹窗提供「服务器已记录」的领取人、开始时间/开始人、巡检点签到人/时间、结束时间/结束人展示。
 */
public final class ServerSnapshotStore {
    private static final String FILE_NAME = "sdyl_server_snapshots.json";
    private static final int MAX_ENTRIES = 300;
    private static final long REFRESH_TTL_MS = 30_000L;

    private static final String CLS_TASK_LIST_CTRL = "com.supcon.mes.module_xj.controller.XJTaskListController";
    private static final String CLS_API = "com.supcon.mes.mbap.network.Api";
    private static final String CLS_ONLINE_API = "com.supcon.mes.module_patrol_online.network.ApiService";
    private static final String CLS_ONLINE_BO = "com.supcon.mes.module_patrol_online.bean.bo.XJGetTaskListBO";
    private static final String CLS_RX_SCHED = "com.supcon.common.com_http.util.RxSchedulers";
    private static final String CLS_CONSUMER = "io.reactivex.functions.Consumer";

    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sdyl-srv-snap");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<String, TaskSnapshot> MEM = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> LAST_FETCH_AT = new ConcurrentHashMap<>();
    private static volatile boolean loaded = false;

    private ServerSnapshotStore() {}

    public static final class AreaRecord {
        public final String areaId;
        public final String areaName;
        public final boolean signed;
        public final long cardTime;
        public final String signStaffId;
        public final String signStaffName;
        public final String payCardLabel;
        public final int finishNum;
        public final int totalNum;

        public AreaRecord(String areaId, String areaName, boolean signed, long cardTime,
                          String signStaffId, String signStaffName, String payCardLabel,
                          int finishNum, int totalNum) {
            this.areaId = safe(areaId);
            this.areaName = safe(areaName);
            this.signed = signed;
            this.cardTime = cardTime;
            this.signStaffId = safe(signStaffId);
            this.signStaffName = safe(signStaffName);
            this.payCardLabel = safe(payCardLabel);
            this.finishNum = finishNum;
            this.totalNum = totalNum;
        }
    }

    public static final class TaskSnapshot {
        public final String tableNo;
        public final String stateId;
        public final String stateLabel;
        public final long actualStartTime;
        public final long actualEndTime;
        public final String executeUserId;
        public final String executeUserName;
        public final String completeStaffId;
        public final String completeStaffName;
        public final String rawLog;
        public final TaskLogRules.LogInfo logInfo;
        public final Map<String, AreaRecord> areas;
        public final long syncedAt;

        public TaskSnapshot(String tableNo, String stateId, String stateLabel,
                            long actualStartTime, long actualEndTime,
                            String executeUserId, String executeUserName,
                            String completeStaffId, String completeStaffName,
                            String rawLog, Map<String, AreaRecord> areas, long syncedAt) {
            this.tableNo = safe(tableNo);
            this.stateId = safe(stateId);
            this.stateLabel = safe(stateLabel);
            this.actualStartTime = actualStartTime;
            this.actualEndTime = actualEndTime;
            this.executeUserId = safe(executeUserId);
            this.executeUserName = safe(executeUserName);
            this.completeStaffId = safe(completeStaffId);
            this.completeStaffName = safe(completeStaffName);
            this.rawLog = safe(rawLog);
            this.logInfo = TaskLogRules.parseLog(this.rawLog);
            this.areas = areas == null
                    ? Collections.<String, AreaRecord>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(areas));
            this.syncedAt = syncedAt;
        }

        public boolean hasServerStart() {
            return actualStartTime > 0L;
        }

        public boolean hasServerEnd() {
            return actualEndTime > 0L;
        }

        public String bestStarterName() {
            if (!logInfo.starterName.isEmpty()) return logInfo.starterName;
            if (!executeUserName.isEmpty()) return executeUserName;
            return executeUserId;
        }

        public String bestFinisherName() {
            if (!completeStaffName.isEmpty()) return completeStaffName;
            if (!logInfo.finisherName.isEmpty()) return logInfo.finisherName;
            return completeStaffId;
        }

        public String bestClaimerSummary() {
            if (logInfo.claimerName.isEmpty() && logInfo.claimTime.isEmpty()) return "";
            if (!logInfo.claimerName.isEmpty() && !logInfo.claimTime.isEmpty()) {
                return logInfo.claimerName + "（" + compactDateTime(logInfo.claimTime) + "）";
            }
            return !logInfo.claimerName.isEmpty() ? logInfo.claimerName : compactDateTime(logInfo.claimTime);
        }

        public int signedAreaCount() {
            int c = 0;
            for (AreaRecord r : areas.values()) {
                if (r.signed || r.cardTime > 0L) c++;
            }
            return c;
        }
    }

    public interface OnSnapshotUpdated {
        void onUpdated(TaskSnapshot snapshot);
    }

    private static String compactDateTime(String full) {
        if (full == null) return "";
        String s = full.trim();
        return s.length() >= 19 ? s.substring(5) : s;
    }

    private static String safe(String s) {
        if (s == null) return "";
        String t = s.trim();
        return "null".equalsIgnoreCase(t) ? "" : t;
    }

    // -------------------------------------------------------------------------
    // Hook 安装与被动采集
    // -------------------------------------------------------------------------

    public static void install(final ClassLoader cl) {
        preloadAsync();
        try {
            Class<?> ctrlCls = XposedHelpers.findClass(CLS_TASK_LIST_CTRL, cl);
            XposedBridge.hookAllMethods(ctrlCls, "getTaskListSuccess", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                        String listType = PatrolBridge.str(p.thisObject, "listType");
                        // UPLOAD 列表来自本地数据库，不是服务端返回
                        if ("XJ_UPLOAD".equals(listType)) return;
                        if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                        Object res = XposedHelpers.getObjectField(p.args[0], "result");
                        if (res instanceof List) {
                            captureServerTasks(cl, (List<?>) res);
                        }
                    } catch (Throwable t) {
                        XLog.e("srvsnap", "capture getTaskListSuccess failed", t);
                    }
                }
            });
            XLog.i("srvsnap", "服务端记录快照采集 hook 已安装");
        } catch (Throwable t) {
            XLog.e("srvsnap", "install ServerSnapshotStore hook failed", t);
        }
    }

    private static void preloadAsync() {
        if (loaded) return;
        IO_EXEC.execute(() -> {
            try {
                Context ctx = ModuleConfig.appContext();
                if (ctx != null) loadFromDisk(ctx);
            } catch (Throwable ignored) {
            } finally {
                loaded = true;
            }
        });
    }

    /** 从任意服务端返回的 XJTaskDTO 列表中采集最新服务端快照（合并保留已有的巡检点明细） */
    public static void captureServerTasks(final ClassLoader cl, List<?> tasks) {
        if (tasks == null || tasks.isEmpty()) return;
        final long now = System.currentTimeMillis();
        boolean changed = false;

        for (Object dto : tasks) {
            if (dto == null) continue;
            TaskSnapshot snap = extractSnapshot(cl, dto, now);
            if (snap == null || snap.tableNo.isEmpty()) continue;

            TaskSnapshot prev = MEM.get(snap.tableNo);
            TaskSnapshot merged = mergeSnapshots(prev, snap);
            MEM.put(merged.tableNo, merged);
            changed = true;
        }

        if (changed) {
            scheduleFlush();
        }
    }

    public static TaskSnapshot get(String tableNo) {
        if (tableNo == null || tableNo.isEmpty()) return null;
        return MEM.get(tableNo);
    }

    public static List<TaskSnapshot> allSnapshots() {
        return new ArrayList<>(MEM.values());
    }

    /**
     * 联网时发起一次轻量只读查询（/msService/PATROL/getMyTaskListArea），补全当前任务最新的服务端状态与各巡检点记录；
     * 断网或接口不可用时静默返回缓存值，绝不写服务端、绝不卡主线程。
     */
    public static void fetchTaskSnapshotAsync(
            final ClassLoader cl,
            final Object taskDto,
            final OnSnapshotUpdated cb
    ) {
        if (cl == null || taskDto == null) return;
        final String tableNo = PatrolBridge.str(taskDto, "tableNo");
        if (tableNo.isEmpty()) return;

        long now = System.currentTimeMillis();
        Long last = LAST_FETCH_AT.get(tableNo);
        TaskSnapshot existing = MEM.get(tableNo);
        if (last != null && now - last < REFRESH_TTL_MS && existing != null && !existing.areas.isEmpty()) {
            return;
        }
        LAST_FETCH_AT.put(tableNo, now);

        try {
            long planStart = PatrolBridge.longField(taskDto, "startTime");
            long planEnd = PatrolBridge.longField(taskDto, "endTime");
            long qStart = planStart > 0L ? planStart - 60_000L : (now - 24L * 3600_000L);
            long qEnd = planEnd > 0L ? planEnd + 60_000L : (now + 24L * 3600_000L);

            Object api = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_API), "getInstance");
            Object retrofit = XposedHelpers.getObjectField(api, "retrofit");
            Object service = XposedHelpers.callMethod(retrofit, "create", PatrolBridge.cls(cl, CLS_ONLINE_API));

            Object bo = XposedHelpers.newInstance(PatrolBridge.cls(cl, CLS_ONLINE_BO));
            Object account = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_APP), "getAccountInfo");
            if (account == null) return;
            XposedHelpers.setObjectField(bo, "staffId", XposedHelpers.callMethod(account, "getStaffId"));
            XposedHelpers.setObjectField(bo, "taskStates",
                    PatrolBridge.STATE_ISSUED + "," + PatrolBridge.STATE_RUNNING + "," + PatrolBridge.STATE_COMPLETED);
            XposedHelpers.setObjectField(bo, "startTime", String.valueOf(qStart));
            XposedHelpers.setObjectField(bo, "endTime", String.valueOf(qEnd));
            XposedHelpers.setIntField(bo, "pageNo", 1);
            XposedHelpers.setIntField(bo, "pageSize", 200);
            XposedHelpers.setBooleanField(bo, "paging", true);

            Object flowable = XposedHelpers.callMethod(service, "getTaskList", bo);
            Object transformer = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_RX_SCHED), "io_main");
            flowable = XposedHelpers.callMethod(flowable, "compose", transformer);

            Class<?> consumerCls = PatrolBridge.cls(cl, CLS_CONSUMER);
            Object onNext = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> {
                if ("accept".equals(method.getName()) && args != null && args.length >= 1) {
                    try {
                        Object entity = args[0];
                        if (entity == null) return null;
                        Object data = XposedHelpers.getObjectField(entity, "data");
                        if (data == null) return null;
                        Object result = XposedHelpers.callMethod(data, "getResult");
                        if (result instanceof List) {
                            captureServerTasks(cl, (List<?>) result);
                            TaskSnapshot updated = MEM.get(tableNo);
                            if (updated != null && cb != null) {
                                MAIN.post(() -> cb.onUpdated(updated));
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                return null;
            });
            Object onError = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> null);
            XposedHelpers.callMethod(flowable, "subscribe", onNext, onError);
        } catch (Throwable ignored) {
            // 断网或在线服务不可用时静默跳过
        }
    }

    private static TaskSnapshot extractSnapshot(ClassLoader cl, Object dto, long now) {
        String tableNo = PatrolBridge.str(dto, "tableNo");
        if (tableNo.isEmpty()) return null;

        String stateId = PatrolBridge.idValueId(dto, "taskState");
        String stateLabel = PatrolBridge.idValueText(dto, "taskState");
        long actStart = PatrolBridge.longField(dto, "actualStartTime");
        long actEnd = PatrolBridge.longField(dto, "actualEndTime");

        String execId = "";
        try {
            Object execObj = XposedHelpers.getObjectField(dto, "executeUser");
            if (execObj != null) execId = PatrolBridge.str(execObj, "id");
        } catch (Throwable ignored) {}
        String execName = "";
        if (!execId.isEmpty()) {
            StaffDirectory.StaffInfo s = StaffDirectory.findById(cl, execId);
            if (s != null && !s.name.isEmpty()) execName = s.name;
        }

        String compId = PatrolBridge.str(dto, "completeStaff");
        String compName = PatrolBridge.str(dto, "completeStaffName");
        if (compName.isEmpty() && !compId.isEmpty()) {
            StaffDirectory.StaffInfo s = StaffDirectory.findById(cl, compId);
            if (s != null && !s.name.isEmpty()) compName = s.name;
        }

        String rawLog = PatrolBridge.str(dto, "log");

        Map<String, AreaRecord> areaMap = new LinkedHashMap<>();
        try {
            Object taObj = XposedHelpers.getObjectField(dto, "taskArea");
            if (taObj instanceof List) {
                for (Object a : (List<?>) taObj) {
                    if (a == null) continue;
                    String aid = PatrolBridge.str(a, "id");
                    if (aid.isEmpty()) continue;
                    long ct = PatrolBridge.longField(a, "cardTime");
                    String sid = PatrolBridge.str(a, "signStaffId");
                    String sname = PatrolBridge.str(a, "signStaffName");
                    if (sname.isEmpty() && !sid.isEmpty()) {
                        StaffDirectory.StaffInfo s = StaffDirectory.findById(cl, sid);
                        if (s != null && !s.name.isEmpty()) sname = s.name;
                    }
                    String payLabel = PatrolBridge.idValueText(a, "payCardType");
                    if (payLabel.isEmpty()) {
                        String payId = PatrolBridge.idValueId(a, "payCardType");
                        if (PatrolBridge.PAY_CARD.equals(payId)) payLabel = "刷卡签到";
                        else if (PatrolBridge.PAY_MANUAL.equals(payId)) payLabel = "手工签到";
                    }
                    boolean signed = PatrolBridge.boolField(a, "isSigned") || (ct > 0L && !sid.isEmpty());
                    areaMap.put(aid, new AreaRecord(
                            aid,
                            PatrolBridge.str(a, "name"),
                            signed,
                            ct,
                            sid,
                            sname,
                            payLabel,
                            PatrolBridge.intField(a, "finishNum"),
                            PatrolBridge.intField(a, "totalNum")
                    ));
                }
            }
        } catch (Throwable ignored) {}

        return new TaskSnapshot(
                tableNo, stateId, stateLabel,
                actStart, actEnd,
                execId, execName,
                compId, compName,
                rawLog, areaMap, now
        );
    }

    private static TaskSnapshot mergeSnapshots(TaskSnapshot prev, TaskSnapshot incoming) {
        if (prev == null) return incoming;
        Map<String, AreaRecord> areas = !incoming.areas.isEmpty() ? incoming.areas : prev.areas;
        String log = !incoming.rawLog.isEmpty() ? incoming.rawLog : prev.rawLog;
        String execId = !incoming.executeUserId.isEmpty() ? incoming.executeUserId : prev.executeUserId;
        String execName = !incoming.executeUserName.isEmpty() ? incoming.executeUserName : prev.executeUserName;
        String compId = !incoming.completeStaffId.isEmpty() ? incoming.completeStaffId : prev.completeStaffId;
        String compName = !incoming.completeStaffName.isEmpty() ? incoming.completeStaffName : prev.completeStaffName;
        long actStart = incoming.actualStartTime > 0L ? incoming.actualStartTime
                : (PatrolBridge.STATE_NOT_ISSUED.equals(incoming.stateId) ? 0L : prev.actualStartTime);
        long actEnd = incoming.actualEndTime > 0L ? incoming.actualEndTime
                : (PatrolBridge.STATE_NOT_ISSUED.equals(incoming.stateId) ? 0L : prev.actualEndTime);

        return new TaskSnapshot(
                incoming.tableNo,
                !incoming.stateId.isEmpty() ? incoming.stateId : prev.stateId,
                !incoming.stateLabel.isEmpty() ? incoming.stateLabel : prev.stateLabel,
                actStart, actEnd,
                execId, execName,
                compId, compName,
                log, areas, incoming.syncedAt
        );
    }

    // -------------------------------------------------------------------------
    // 异步持久化（极小 JSON，零主线程卡顿）
    // -------------------------------------------------------------------------

    private static void scheduleFlush() {
        final Context ctx = ModuleConfig.appContext();
        if (ctx == null) return;
        IO_EXEC.execute(() -> flushToDisk(ctx));
    }

    private static File storeFile(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        File dir = new File(ext != null ? ext : ctx.getFilesDir(), "sdyl_xposed");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, FILE_NAME);
    }

    private static void loadFromDisk(Context ctx) {
        File f = storeFile(ctx);
        if (!f.exists() || f.length() == 0L) return;
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) != -1) bos.write(buf, 0, r);
            JSONObject root = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String tno = keys.next();
                JSONObject o = root.optJSONObject(tno);
                if (o == null) continue;
                Map<String, AreaRecord> areas = new LinkedHashMap<>();
                JSONArray arr = o.optJSONArray("areas");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject ao = arr.optJSONObject(i);
                        if (ao == null) continue;
                        AreaRecord ar = new AreaRecord(
                                ao.optString("id"),
                                ao.optString("name"),
                                ao.optBoolean("signed"),
                                ao.optLong("cardTime"),
                                ao.optString("staffId"),
                                ao.optString("staffName"),
                                ao.optString("payCard"),
                                ao.optInt("finishNum"),
                                ao.optInt("totalNum")
                        );
                        if (!ar.areaId.isEmpty()) areas.put(ar.areaId, ar);
                    }
                }
                TaskSnapshot snap = new TaskSnapshot(
                        tno,
                        o.optString("stateId"),
                        o.optString("stateLabel"),
                        o.optLong("actualStartTime"),
                        o.optLong("actualEndTime"),
                        o.optString("execId"),
                        o.optString("execName"),
                        o.optString("compId"),
                        o.optString("compName"),
                        o.optString("log"),
                        areas,
                        o.optLong("syncedAt")
                );
                MEM.putIfAbsent(tno, snap);
            }
        } catch (Throwable t) {
            XLog.e("srvsnap", "loadFromDisk failed", t);
        }
    }

    private static void flushToDisk(Context ctx) {
        try {
            List<TaskSnapshot> all = new ArrayList<>(MEM.values());
            Collections.sort(all, (a, b) -> Long.compare(b.syncedAt, a.syncedAt));
            if (all.size() > MAX_ENTRIES) {
                for (int i = MAX_ENTRIES; i < all.size(); i++) {
                    MEM.remove(all.get(i).tableNo);
                }
                all = all.subList(0, MAX_ENTRIES);
            }
            JSONObject root = new JSONObject();
            for (TaskSnapshot s : all) {
                JSONObject o = new JSONObject();
                o.put("stateId", s.stateId);
                o.put("stateLabel", s.stateLabel);
                o.put("actualStartTime", s.actualStartTime);
                o.put("actualEndTime", s.actualEndTime);
                o.put("execId", s.executeUserId);
                o.put("execName", s.executeUserName);
                o.put("compId", s.completeStaffId);
                o.put("compName", s.completeStaffName);
                o.put("log", s.rawLog);
                o.put("syncedAt", s.syncedAt);
                if (!s.areas.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (AreaRecord ar : s.areas.values()) {
                        JSONObject ao = new JSONObject();
                        ao.put("id", ar.areaId);
                        ao.put("name", ar.areaName);
                        ao.put("signed", ar.signed);
                        ao.put("cardTime", ar.cardTime);
                        ao.put("staffId", ar.signStaffId);
                        ao.put("staffName", ar.signStaffName);
                        ao.put("payCard", ar.payCardLabel);
                        ao.put("finishNum", ar.finishNum);
                        ao.put("totalNum", ar.totalNum);
                        arr.put(ao);
                    }
                    o.put("areas", arr);
                }
                root.put(s.tableNo, o);
            }
            File target = storeFile(ctx);
            File tmp = new File(target.getParentFile(), FILE_NAME + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(root.toString().getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable t) {
            XLog.e("srvsnap", "flushToDisk failed", t);
        }
    }
}

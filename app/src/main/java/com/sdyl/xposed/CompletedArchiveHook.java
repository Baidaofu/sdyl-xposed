package com.sdyl.xposed;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 增强建议 1：已完成 / 已提交任务在「离线巡检 → 巡检管理」列表中回显。
 *
 * 设计红线（零污染原版数据库）：
 * 1) 归档数据保存在模块私有 JSON 文件（sdyl_completed_archive.json），绝不写回原版 XJTASK_DTO，
 *    避免「上传任务」待上传计数虚增或被原版误重传；
 * 2) 同时归档任务本体与各巡检点列表（task + areas），点开已归档任务时 XJTaskAreaActivity
 *    能完整显示所有巡检点，并继续支持长按「已检」改结束时间或长按巡检点二次编辑；
 * 3) 联网刷新时可选只读查询服务端当前日期窗内的已完成任务，断网时静默跳过零报错。
 */
public final class CompletedArchiveHook {
    private static final String ARCHIVE_FILE = "sdyl_completed_archive.json";
    private static final String CLS_TASK_LIST_CTRL = "com.supcon.mes.module_xj.controller.XJTaskListController";
    private static final String CLS_TASK_DTO = "com.supcon.mes.module_patrol_common.bean.dto.XJTaskDTO";
    private static final String CLS_AREA_DTO = "com.supcon.mes.module_patrol_common.bean.dto.XJTaskAreaDTO";
    private static final String CLS_BASE_ROUTE = "com.supcon.mes.module_patrol_common.bean.dto.XJBaseRouteDTO";
    private static final String CLS_DATE_UTIL = "com.supcon.mes.mbap.utils.DateUtil";
    private static final String CLS_API = "com.supcon.mes.mbap.network.Api";
    private static final String CLS_ONLINE_API = "com.supcon.mes.module_patrol_online.network.ApiService";
    private static final String CLS_ONLINE_BO = "com.supcon.mes.module_patrol_online.bean.bo.XJGetTaskListBO";
    private static final String CLS_RX_SCHED = "com.supcon.common.com_http.util.RxSchedulers";
    private static final String CLS_CONSUMER = "io.reactivex.functions.Consumer";
    private static final String DATE_PATTERN = "yyyy-MM-dd HH:mm:ss";

    private static volatile boolean inListSync = false;
    private static volatile String currentEndTime;
    private static volatile long lastFetchAt = 0L;

    private CompletedArchiveHook() {}

    public static void install(final ClassLoader cl) {
        hookArchiveBeforeDelete(cl);
        hookCaptureSyncCompleted(cl);
        hookDetailFallbacks(cl);
        hookTaskListReorganize(cl);
        XLog.i("archive", "已完成任务归档与回显 hook 已安装（SHOW_COMPLETED=" + ModuleConfig.isShowCompleted() + "）");
    }

    // -------------------------------------------------------------------------
    // 1. 删除前归档（上传完成或结束任务删除前保留副本）
    // -------------------------------------------------------------------------

    private static void hookArchiveBeforeDelete(final ClassLoader cl) {
        Class<?> cache = PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE);
        XposedBridge.hookAllMethods(cache, "deleteTask", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                    Object task = p.args != null && p.args.length > 0 ? p.args[0] : null;
                    if (task != null && isCompletedOrFinished(task)) {
                        String tableNo = PatrolBridge.str(task, "tableNo");
                        List<Object> areas = PatrolBridge.getTaskAreas(cl, tableNo);
                        archiveTask(cl, task, areas);
                    }
                } catch (Throwable t) {
                    XLog.e("archive", "deleteTask archive failed", t);
                }
            }
        });
    }

    // -------------------------------------------------------------------------
    // 2. 列表同步拦截：服务端返回的已完成任务转存归档，不进原版库
    // -------------------------------------------------------------------------

    private static void hookCaptureSyncCompleted(final ClassLoader cl) {
        Class<?> ctrlCls = PatrolBridge.cls(cl, CLS_TASK_LIST_CTRL);
        XposedBridge.hookAllMethods(ctrlCls, "getTaskListSuccess", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                inListSync = true;
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                inListSync = false;
            }
        });

        Class<?> cache = PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE);
        XposedBridge.hookAllMethods(cache, "syncUpdateTasks", new XC_MethodHook() {
            @Override
            @SuppressWarnings("unchecked")
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!inListSync || !ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isShowCompleted()) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof List)) return;
                    List<Object> list = (List<Object>) p.args[0];
                    Iterator<Object> it = list.iterator();
                    int captured = 0;
                    while (it.hasNext()) {
                        Object t = it.next();
                        if (!isCompleted(t)) continue;
                        archiveTask(cl, t, extractTaskAreasField(t));
                        it.remove();
                        captured++;
                    }
                    if (captured > 0) {
                        XLog.i("archive", "intercepted " + captured + " completed task(s) from syncUpdateTasks");
                    }
                } catch (Throwable t) {
                    XLog.e("archive", "syncUpdateTasks capture failed", t);
                }
            }
        });
    }

    // -------------------------------------------------------------------------
    // 3. 详情页查询兜底：点开已归档任务时补全 task 与 areas
    // -------------------------------------------------------------------------

    private static void hookDetailFallbacks(final ClassLoader cl) {
        Class<?> cache = PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE);

        XposedBridge.hookAllMethods(cache, "getTaskByTableNo", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.getResult() != null || !ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isShowCompleted()) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String tableNo = (String) p.args[0];
                    Object archived = findArchivedTask(cl, tableNo);
                    if (archived != null) {
                        p.setResult(archived);
                        XLog.i("archive", "served archived task to detail: " + tableNo);
                    }
                } catch (Throwable t) {
                    XLog.e("archive", "getTaskByTableNo fallback failed", t);
                }
            }
        });

        XposedBridge.hookAllMethods(cache, "getTaskAreas", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isShowCompleted()) return;
                    Object res = p.getResult();
                    if (res instanceof List && !((List<?>) res).isEmpty()) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String tableNo = (String) p.args[0];
                    List<Object> areas = findArchivedAreas(cl, tableNo);
                    if (!areas.isEmpty()) {
                        p.setResult(areas);
                    }
                } catch (Throwable t) {
                    XLog.e("archive", "getTaskAreas fallback failed", t);
                }
            }
        });

        XposedBridge.hookAllMethods(cache, "getTaskArea", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.getResult() != null || !ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isShowCompleted()) return;
                    if (p.args == null || p.args.length < 2) return;
                    String tableNo = String.valueOf(p.args[0]);
                    String areaId = String.valueOf(p.args[1]);
                    for (Object a : findArchivedAreas(cl, tableNo)) {
                        if (areaId.equals(PatrolBridge.str(a, "id"))) {
                            p.setResult(a);
                            break;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    // -------------------------------------------------------------------------
    // 4. 列表组装前追加已归档任务 + 联网时只读拉取已完成任务
    // -------------------------------------------------------------------------

    private static void hookTaskListReorganize(final ClassLoader cl) {
        Class<?> ctrlCls = PatrolBridge.cls(cl, CLS_TASK_LIST_CTRL);
        XposedBridge.hookAllMethods(ctrlCls, "reorganizeData", new XC_MethodHook() {
            @Override
            @SuppressWarnings("unchecked")
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    Object ctrl = p.thisObject;
                    String listType = PatrolBridge.str(ctrl, "listType");
                    if (!"XJ_DOING".equals(listType) || !ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isShowCompleted()) return;
                    Object tasksObj = XposedHelpers.getObjectField(ctrl, "networkTasks");
                    if (!(tasksObj instanceof List)) return;
                    List<Object> networkTasks = (List<Object>) tasksObj;

                    Object bo = XposedHelpers.getObjectField(ctrl, "getTaskListBO");
                    String endDateStr = bo == null ? null : PatrolBridge.str(bo, "endStartTime");
                    currentEndTime = endDateStr;

                    // 仅联网且非强制离线时异步只读查服务端已完成任务；断网时静默跳过
                    fetchCompletedOnlineAsync(ctrl, cl, endDateStr);

                    Long endMs = parseDate(cl, endDateStr);
                    Long dayStartMs = parseDate(cl, startOfDay(endDateStr));

                    int added = 0;
                    for (Object archived : loadAllArchivedTasks(cl)) {
                        if (withinDateRange(archived, dayStartMs, endMs) && !containsTableNo(networkTasks, archived)) {
                            networkTasks.add(archived);
                            added++;
                        }
                    }
                    if (added > 0) {
                        XLog.i("archive", "restored " + added + " completed task(s) into XJ_DOING list");
                    }
                } catch (Throwable t) {
                    XLog.e("archive", "reorganizeData hook failed", t);
                }
            }
        });
    }

    private static void fetchCompletedOnlineAsync(final Object ctrl, final ClassLoader cl, final String endDateStr) {
        long now = System.currentTimeMillis();
        if (now - lastFetchAt < 8_000L) return;
        lastFetchAt = now;
        try {
            Long endMs = parseDate(cl, endDateStr);
            Long startMs = parseDate(cl, startOfDay(endDateStr));
            if (endMs == null) {
                startMs = now - 2L * 24L * 3600L * 1000L;
                endMs = now;
            }
            if (startMs == null) {
                startMs = endMs - 24L * 3600L * 1000L;
            }

            Object api = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_API), "getInstance");
            Object retrofit = XposedHelpers.getObjectField(api, "retrofit");
            Object service = XposedHelpers.callMethod(retrofit, "create", PatrolBridge.cls(cl, CLS_ONLINE_API));

            Object bo = XposedHelpers.newInstance(PatrolBridge.cls(cl, CLS_ONLINE_BO));
            Object account = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_APP), "getAccountInfo");
            XposedHelpers.setObjectField(bo, "staffId", XposedHelpers.callMethod(account, "getStaffId"));
            XposedHelpers.setObjectField(bo, "taskStates", PatrolBridge.STATE_COMPLETED);
            XposedHelpers.setObjectField(bo, "startTime", String.valueOf(startMs));
            XposedHelpers.setObjectField(bo, "endTime", String.valueOf(endMs));
            XposedHelpers.setIntField(bo, "pageNo", 1);
            XposedHelpers.setIntField(bo, "pageSize", 200);
            XposedHelpers.setBooleanField(bo, "paging", true);

            Object flowable = XposedHelpers.callMethod(service, "getTaskList", bo);
            Object transformer = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_RX_SCHED), "io_main");
            flowable = XposedHelpers.callMethod(flowable, "compose", transformer);

            Class<?> consumerCls = PatrolBridge.cls(cl, CLS_CONSUMER);
            Object onNext = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> {
                if ("accept".equals(method.getName()) && args != null && args.length >= 1) {
                    handleOnlineCompleted(args[0], ctrl, cl);
                }
                return null;
            });
            Object onError = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> null);
            XposedHelpers.callMethod(flowable, "subscribe", onNext, onError);
        } catch (Throwable ignored) {
            // 断网或在线接口不可用时静默忽略，不影响本地列表
        }
    }

    @SuppressWarnings("unchecked")
    private static void handleOnlineCompleted(Object entity, Object ctrl, ClassLoader cl) {
        try {
            if (entity == null) return;
            Object data = XposedHelpers.getObjectField(entity, "data");
            if (data == null) return;
            Object result = XposedHelpers.callMethod(data, "getResult");
            if (!(result instanceof List)) return;
            int saved = 0;
            for (Object task : (List<Object>) result) {
                if (isCompleted(task)) {
                    archiveTask(cl, task, extractTaskAreasField(task));
                    saved++;
                }
            }
            if (saved > 0) {
                rebuildAndPostList(ctrl, cl);
            }
        } catch (Throwable t) {
            XLog.e("archive", "handleOnlineCompleted failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static void rebuildAndPostList(Object ctrl, ClassLoader cl) {
        try {
            List<Object> routes = (List<Object>) XposedHelpers.getObjectField(ctrl, "routes");
            List<Object> networkTasks = (List<Object>) XposedHelpers.getObjectField(ctrl, "networkTasks");
            Object bo = XposedHelpers.getObjectField(ctrl, "getTaskListBO");
            String date = bo == null ? null : PatrolBridge.str(bo, "endStartTime");
            List<Object> localAll = (List<Object>) XposedHelpers.callStaticMethod(
                    PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE), "getAllTasks", date);
            if (routes != null) routes.clear();
            if (networkTasks != null) {
                networkTasks.clear();
                if (localAll != null) networkTasks.addAll(localAll);
            }
            XposedHelpers.callMethod(ctrl, "reorganizeData");
            String listType = PatrolBridge.str(ctrl, "listType");
            Object ev = XposedHelpers.newInstance(
                    PatrolBridge.cls(cl, PatrolBridge.CLS_BASE_EVENT), listType, routes);
            Object bus = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_EVENT_BUS), "getDefault");
            XposedHelpers.callMethod(bus, "post", ev);
        } catch (Throwable t) {
            XLog.e("archive", "rebuildAndPostList failed", t);
        }
    }

    // -------------------------------------------------------------------------
    // 归档存储操作（同步供 PatrolBridge / SettingsUiHook 调用）
    // -------------------------------------------------------------------------

    public static synchronized void archiveTask(ClassLoader cl, Object task, List<Object> areas) {
        Context ctx = ModuleConfig.appContext();
        if (ctx == null || task == null) return;
        try {
            String tableNo = PatrolBridge.str(task, "tableNo");
            if (TextUtils.isEmpty(tableNo)) return;
            String ip = PatrolBridge.str(task, "ip");
            String key = ip + "|" + tableNo;

            Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
            String taskJson = (String) XposedHelpers.callStaticMethod(gson, "gsonString", task);

            JSONObject store = readStore(ctx);
            JSONObject entry = store.optJSONObject(key);
            if (entry == null) entry = new JSONObject();
            entry.put("task", taskJson);

            if (areas != null && !areas.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (Object a : areas) {
                    String aj = (String) XposedHelpers.callStaticMethod(gson, "gsonString", a);
                    if (!TextUtils.isEmpty(aj)) arr.put(aj);
                }
                entry.put("areas", arr);
            }
            store.put(key, entry);
            writeStore(ctx, store);
            XLog.i("archive", "archived completed task " + tableNo
                    + " (areas=" + (areas == null ? 0 : areas.size()) + ")");
        } catch (Throwable t) {
            XLog.e("archive", "archiveTask failed", t);
        }
    }

    /** 若任务已在归档中，编辑后同步刷新归档副本，避免再次点开仍是旧数据。 */
    public static synchronized void syncIfArchived(ClassLoader cl, Object task, List<Object> areas) {
        Context ctx = ModuleConfig.appContext();
        if (ctx == null || task == null) return;
        String tableNo = PatrolBridge.str(task, "tableNo");
        if (TextUtils.isEmpty(tableNo)) return;
        JSONObject store = readStore(ctx);
        String key = PatrolBridge.str(task, "ip") + "|" + tableNo;
        if (store.has(key) || isCompletedOrFinished(task)) {
            if (store.has(key)) {
                archiveTask(cl, task, areas);
            }
        }
    }

    public static synchronized int archivedCount(Context ctx) {
        if (ctx == null) return 0;
        return readStore(ctx).length();
    }

    public static synchronized void clearArchive(Context ctx) {
        if (ctx == null) return;
        File f = storeFile(ctx);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    public static synchronized Object findArchivedTask(ClassLoader cl, String tableNo) {
        Context ctx = ModuleConfig.appContext();
        if (ctx == null || TextUtils.isEmpty(tableNo)) return null;
        JSONObject store = readStore(ctx);
        Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
        Class<?> taskCls = PatrolBridge.cls(cl, CLS_TASK_DTO);
        Iterator<String> it = store.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!k.endsWith("|" + tableNo)) continue;
            JSONObject entry = store.optJSONObject(k);
            String tj = entry == null ? null : entry.optString("task", null);
            if (TextUtils.isEmpty(tj)) continue;
            try {
                Object dto = XposedHelpers.callStaticMethod(gson, "gsonToBean", tj, taskCls);
                if (dto != null && ensureWorkRoute(dto, cl)) return dto;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static synchronized List<Object> findArchivedAreas(ClassLoader cl, String tableNo) {
        List<Object> out = new ArrayList<>();
        Context ctx = ModuleConfig.appContext();
        if (ctx == null || TextUtils.isEmpty(tableNo)) return out;
        JSONObject store = readStore(ctx);
        Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
        Class<?> areaCls = PatrolBridge.cls(cl, CLS_AREA_DTO);
        Iterator<String> it = store.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!k.endsWith("|" + tableNo)) continue;
            JSONObject entry = store.optJSONObject(k);
            JSONArray arr = entry == null ? null : entry.optJSONArray("areas");
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                String aj = arr.optString(i, null);
                if (TextUtils.isEmpty(aj)) continue;
                try {
                    Object dto = XposedHelpers.callStaticMethod(gson, "gsonToBean", aj, areaCls);
                    if (dto != null) out.add(dto);
                } catch (Throwable ignored) {}
            }
            break;
        }
        return out;
    }

    private static synchronized List<Object> loadAllArchivedTasks(ClassLoader cl) {
        List<Object> out = new ArrayList<>();
        Context ctx = ModuleConfig.appContext();
        if (ctx == null) return out;
        JSONObject store = readStore(ctx);
        if (store.length() == 0) return out;
        Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
        Class<?> taskCls = PatrolBridge.cls(cl, CLS_TASK_DTO);
        Iterator<String> it = store.keys();
        while (it.hasNext()) {
            JSONObject entry = store.optJSONObject(it.next());
            String tj = entry == null ? null : entry.optString("task", null);
            if (TextUtils.isEmpty(tj)) continue;
            try {
                Object dto = XposedHelpers.callStaticMethod(gson, "gsonToBean", tj, taskCls);
                if (dto != null && ensureWorkRoute(dto, cl)) {
                    out.add(dto);
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static boolean ensureWorkRoute(Object dto, ClassLoader cl) {
        try {
            if (XposedHelpers.getObjectField(dto, "workRoute") == null) {
                String tableNo = PatrolBridge.str(dto, "tableNo");
                String groupId = PatrolBridge.str(dto, "groupId");
                String groupName = PatrolBridge.str(dto, "groupName");
                String ip = PatrolBridge.str(dto, "ip");
                Object route = XposedHelpers.newInstance(PatrolBridge.cls(cl, CLS_BASE_ROUTE));
                XposedHelpers.setObjectField(route, "id", !groupId.isEmpty() ? groupId : ("archived-" + tableNo));
                XposedHelpers.setObjectField(route, "name", groupName);
                XposedHelpers.setObjectField(route, "ip", ip);
                XposedHelpers.setObjectField(dto, "workRoute", route);
            }
            return PatrolBridge.longField(dto, "startTime") > 0L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> extractTaskAreasField(Object task) {
        try {
            Object v = XposedHelpers.getObjectField(task, "taskArea");
            if (v instanceof List) return (List<Object>) v;
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isCompleted(Object task) {
        return PatrolBridge.STATE_COMPLETED.equals(PatrolBridge.idValueId(task, "taskState"));
    }

    private static boolean isCompletedOrFinished(Object task) {
        return isCompleted(task) || PatrolBridge.boolField(task, "isFinished");
    }

    private static boolean containsTableNo(List<Object> list, Object candidate) {
        String target = PatrolBridge.str(candidate, "tableNo");
        if (target.isEmpty()) return false;
        for (Object item : list) {
            if (target.equals(PatrolBridge.str(item, "tableNo"))) return true;
        }
        return false;
    }

    private static boolean withinDateRange(Object task, Long dayStartMs, Long endMs) {
        if (endMs == null) return true;
        long start = PatrolBridge.longField(task, "startTime");
        if (start <= 0L) return true;
        if (dayStartMs != null && start < dayStartMs) return false;
        return start <= endMs;
    }

    private static String startOfDay(String dt) {
        if (dt == null || dt.length() < 10) return null;
        return dt.substring(0, 10) + " 00:00:00";
    }

    private static Long parseDate(ClassLoader cl, String text) {
        if (TextUtils.isEmpty(text)) return null;
        try {
            Object v = XposedHelpers.callStaticMethod(
                    PatrolBridge.cls(cl, CLS_DATE_UTIL), "dateFormat", text, DATE_PATTERN);
            return v instanceof Long ? (Long) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File storeFile(Context ctx) {
        return new File(ctx.getFilesDir(), ARCHIVE_FILE);
    }

    private static JSONObject readStore(Context ctx) {
        File f = storeFile(ctx);
        if (!f.exists()) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String txt = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            return txt.isEmpty() ? new JSONObject() : new JSONObject(txt);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static void writeStore(Context ctx, JSONObject obj) {
        try (FileOutputStream out = new FileOutputStream(storeFile(ctx))) {
            out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable t) {
            XLog.e("archive", "writeStore failed", t);
        }
    }
}

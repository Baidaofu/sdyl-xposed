package com.sdyl.xposed;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 增强建议 1（重构版）：已完成 / 已提交任务归档回显 + 原版同组合并 + 全异步零卡顿。
 *
 * 核心改进：
 * 1) 内存缓存 + 单线程后台 I/O：彻底移除主线程循环读盘/写盘，reorganizeData 零磁盘 I/O，只按日期窗按需反序列化；
 * 2) 原版同组合并：在 reorganizeData 前把归档/在线任务规范化（补齐 SupPlantApplication.getHost()、workRoute、attrMap、routeTypeName），
 *    并在 reorganizeData 后做同路线同日兜底合并与时间顺序排列，使「已检」与「进行中 / 待检」自然落在同一路线分组内；
 * 3) 同时为「日历查历史日期」提供内存只读详情缓存，点开任意历史日期任务可正常进入巡检点页面，绝不污染原版数据库。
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
    private static final String CLS_SP_UTILS = "com.supcon.common.view.util.SharedPreferencesUtils";
    private static final String DATE_PATTERN = "yyyy-MM-dd HH:mm:ss";
    private static final String KEY_ORDER_ASC = "XJ_IS_TASK_LIST_ORDER_ASC";

    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sdyl-archive-io");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class ArchiveRecord {
        final String key;
        final String tableNo;
        final long startTime;
        final String taskJson;
        final List<String> areaJsons;

        ArchiveRecord(String key, String tableNo, long startTime, String taskJson, List<String> areaJsons) {
            this.key = key;
            this.tableNo = tableNo;
            this.startTime = startTime;
            this.taskJson = taskJson;
            this.areaJsons = areaJsons == null ? Collections.<String>emptyList() : areaJsons;
        }
    }

    /** 持久化归档内存镜像（key = ip|tableNo） */
    private static final ConcurrentHashMap<String, ArchiveRecord> ARCHIVE_MEM = new ConcurrentHashMap<>();
    /** 历史日期在线只读任务的临时详情缓存（tableNo -> task / areas），不落盘不污染原版库 */
    private static final ConcurrentHashMap<String, Object> EPHEMERAL_TASKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, List<Object>> EPHEMERAL_AREAS = new ConcurrentHashMap<>();
    /** 路线 ID -> 最近一次见到的原版 attrMap / routeTypeName，用于给在线任务补齐完全一致的分组元数据 */
    private static final ConcurrentHashMap<String, Map<String, Object>> ROUTE_ATTR_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> ROUTE_TYPE_CACHE = new ConcurrentHashMap<>();

    private static volatile boolean storeLoaded = false;
    private static volatile boolean storeLoading = false;
    private static volatile boolean inListSync = false;
    private static volatile long lastFetchAt = 0L;
    private static volatile String lastFetchWindowKey = "";

    private CompletedArchiveHook() {}

    public static void install(final ClassLoader cl) {
        preloadStoreAsync();
        hookArchiveBeforeDelete(cl);
        hookCaptureSyncCompleted(cl);
        hookDetailFallbacks(cl);
        hookTaskListReorganize(cl);
        XLog.i("archive", "已完成任务归档与同组合并 hook 已安装（SHOW_COMPLETED=" + ModuleConfig.isShowCompleted() + "）");
    }

    private static void preloadStoreAsync() {
        if (storeLoaded || storeLoading) return;
        storeLoading = true;
        IO_EXEC.execute(() -> {
            try {
                Context ctx = ModuleConfig.appContext();
                if (ctx != null) {
                    loadStoreFromDiskIntoMemory(ctx);
                }
            } catch (Throwable t) {
                XLog.e("archive", "preload archive failed", t);
            } finally {
                storeLoaded = true;
                storeLoading = false;
            }
        });
    }

    // -------------------------------------------------------------------------
    // 1. 删除前归档（上传完成或结束任务删除前保留副本，后台落盘零卡顿）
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
                    if (!inListSync || !ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isShowCompleted()) {
                        return;
                    }
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof List)) return;
                    List<Object> list = (List<Object>) p.args[0];
                    List<Object> toArchive = new ArrayList<>();
                    Iterator<Object> it = list.iterator();
                    while (it.hasNext()) {
                        Object t = it.next();
                        if (!isCompleted(t)) continue;
                        toArchive.add(t);
                        it.remove();
                    }
                    if (!toArchive.isEmpty()) {
                        archiveBatchAsync(cl, toArchive, null);
                        XLog.i("archive", "intercepted " + toArchive.size() + " completed task(s) from syncUpdateTasks");
                    }
                } catch (Throwable t) {
                    XLog.e("archive", "syncUpdateTasks capture failed", t);
                }
            }
        });
    }

    // -------------------------------------------------------------------------
    // 3. 详情页查询兜底：点开已归档任务或日历查出的历史任务时补全 task 与 areas
    // -------------------------------------------------------------------------

    private static void hookDetailFallbacks(final ClassLoader cl) {
        Class<?> cache = PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE);

        XposedBridge.hookAllMethods(cache, "getTaskByTableNo", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.getResult() != null || !ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String tableNo = (String) p.args[0];
                    Object ephemeral = EPHEMERAL_TASKS.get(tableNo);
                    if (ephemeral != null) {
                        p.setResult(ephemeral);
                        return;
                    }
                    if (!ModuleConfig.isShowCompleted()) return;
                    Object archived = findArchivedTask(cl, tableNo);
                    if (archived != null) {
                        p.setResult(archived);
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
                    if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                    Object res = p.getResult();
                    if (res instanceof List && !((List<?>) res).isEmpty()) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String tableNo = (String) p.args[0];
                    List<Object> ephemeral = EPHEMERAL_AREAS.get(tableNo);
                    if (ephemeral != null && !ephemeral.isEmpty()) {
                        p.setResult(new ArrayList<>(ephemeral));
                        return;
                    }
                    if (!ModuleConfig.isShowCompleted()) return;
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
                    if (p.getResult() != null || !ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                    if (p.args == null || p.args.length < 2) return;
                    String tableNo = String.valueOf(p.args[0]);
                    String areaId = String.valueOf(p.args[1]);
                    List<Object> ephemeral = EPHEMERAL_AREAS.get(tableNo);
                    if (ephemeral != null) {
                        for (Object a : ephemeral) {
                            if (areaId.equals(PatrolBridge.str(a, "id"))) {
                                p.setResult(a);
                                return;
                            }
                        }
                    }
                    if (!ModuleConfig.isShowCompleted()) return;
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
    // 4. 列表组装前：注入内存归档 + 规范化同组字段 + 时间排序；组装后：同路线同日兜底合并
    // -------------------------------------------------------------------------

    private static void hookTaskListReorganize(final ClassLoader cl) {
        Class<?> ctrlCls = PatrolBridge.cls(cl, CLS_TASK_LIST_CTRL);
        XposedBridge.hookAllMethods(ctrlCls, "reorganizeData", new XC_MethodHook() {
            @Override
            @SuppressWarnings("unchecked")
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                    Object ctrl = p.thisObject;
                    Object tasksObj = XposedHelpers.getObjectField(ctrl, "networkTasks");
                    if (!(tasksObj instanceof List)) return;
                    List<Object> networkTasks = (List<Object>) tasksObj;

                    String listType = PatrolBridge.str(ctrl, "listType");
                    boolean customDayActive = DateCalendarFilterHook.hasCustomDay(ctrl);

                    if ("XJ_DOING".equals(listType) && ModuleConfig.isShowCompleted() && !customDayActive) {
                        Object bo = XposedHelpers.getObjectField(ctrl, "getTaskListBO");
                        String endDateStr = bo == null ? null : PatrolBridge.str(bo, "endStartTime");

                        // 联网时异步只读查服务端已完成任务（全异步落盘，绝不卡主线程）
                        fetchCompletedOnlineAsync(ctrl, cl, endDateStr);

                        Long endMs = parseDate(cl, endDateStr);
                        Long dayStartMs = parseDate(cl, startOfDay(endDateStr));

                        int added = 0;
                        for (Object archived : loadArchivedTasksInRangeFromMemory(cl, dayStartMs, endMs)) {
                            if (!containsTableNo(networkTasks, archived)) {
                                networkTasks.add(archived);
                                added++;
                            }
                        }
                        if (added > 0) {
                            XLog.i("archive", "restored " + added + " completed task(s) from memory into XJ_DOING");
                        }
                    }

                    // 对全部列表（含日历查历史日期）统一规范化分组键并按开始时间排序，使同路线同日合并到同一组
                    normalizeTasksForNativeGrouping(cl, networkTasks);
                } catch (Throwable t) {
                    XLog.e("archive", "reorganizeData before hook failed", t);
                }
            }

            @Override
            @SuppressWarnings("unchecked")
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                    Object ctrl = p.thisObject;
                    Object routesObj = XposedHelpers.getObjectField(ctrl, "routes");
                    if (!(routesObj instanceof List)) return;
                    mergeSameRouteGroups((List<Object>) routesObj, isOrderAsc(cl));
                } catch (Throwable t) {
                    XLog.e("archive", "reorganizeData after merge failed", t);
                }
            }
        });
    }

    /**
     * 规范化所有任务字段，使在线拉取或归档的任务与原版离线任务产生完全一致的 XJTaskRouteDTO 分组键，
     * 同时按开始时间排序以保证组内各时段顺序自然。
     */
    @SuppressWarnings("unchecked")
    public static void normalizeTasksForNativeGrouping(ClassLoader cl, List<Object> tasks) {
        if (tasks == null || tasks.isEmpty()) return;
        String hostIp = currentHostIp(cl);

        // 第一遍：收集原生离线任务已有的 workRoute / attrMap / routeTypeName 作为同路线模板
        Map<String, Object> refByRouteDate = new HashMap<>();
        Map<String, Object> refByRoute = new HashMap<>();
        for (Object t : tasks) {
            if (t == null) continue;
            String routeId = extractRouteId(t);
            if (routeId.isEmpty()) continue;
            Map<String, Object> attrMap = getAttrMap(t);
            Object rt = safeGet(t, "routeTypeName");
            if (attrMap != null && !attrMap.isEmpty()) {
                ROUTE_ATTR_CACHE.put(routeId, attrMap);
                String dateKey = formatDay(PatrolBridge.longField(t, "startTime"));
                refByRouteDate.put(routeId + "|" + dateKey + "|" + PatrolBridge.boolField(t, "isTemp"), t);
                if (!refByRoute.containsKey(routeId)) refByRoute.put(routeId, t);
            }
            if (rt != null) {
                ROUTE_TYPE_CACHE.put(routeId, rt);
            }
        }

        // 第二遍：补齐 ip、workRoute、attrMap、routeTypeName，消除分组分裂根因
        for (Object t : tasks) {
            if (t == null) continue;
            if (!hostIp.isEmpty()) {
                safeSet(t, "ip", hostIp);
            }
            String routeId = extractRouteId(t);
            String routeName = extractRouteName(t);
            String dateKey = formatDay(PatrolBridge.longField(t, "startTime"));
            boolean isTemp = PatrolBridge.boolField(t, "isTemp");

            Object ref = refByRouteDate.get(routeId + "|" + dateKey + "|" + isTemp);
            if (ref == null) ref = refByRoute.get(routeId);

            // 确保 workRoute 非空且 ip/id/name 与同路线完全一致
            Object wr = safeGet(t, "workRoute");
            if (wr == null) {
                try {
                    wr = XposedHelpers.newInstance(PatrolBridge.cls(cl, CLS_BASE_ROUTE));
                    safeSet(t, "workRoute", wr);
                } catch (Throwable ignored) {}
            }
            if (wr != null) {
                if (ref != null) {
                    Object refWr = safeGet(ref, "workRoute");
                    if (refWr != null) {
                        if (routeId.isEmpty()) routeId = PatrolBridge.str(refWr, "id");
                        if (routeName.isEmpty()) routeName = PatrolBridge.str(refWr, "name");
                    }
                }
                if (!hostIp.isEmpty()) safeSet(wr, "ip", hostIp);
                if (!routeId.isEmpty()) safeSet(wr, "id", routeId);
                if (!routeName.isEmpty()) safeSet(wr, "name", routeName);
            }

            // 补齐 attrMap，使 respPerson 与同路线完全一致
            Map<String, Object> curAttr = getAttrMap(t);
            if (curAttr == null || curAttr.isEmpty()) {
                Map<String, Object> donor = ref != null ? getAttrMap(ref) : null;
                if ((donor == null || donor.isEmpty()) && !routeId.isEmpty()) {
                    donor = ROUTE_ATTR_CACHE.get(routeId);
                }
                if (donor != null && !donor.isEmpty()) {
                    safeSet(t, "attrMap", new LinkedHashMap<>(donor));
                } else {
                    String stuff = PatrolBridge.str(t, "stuffInCharge");
                    if (!stuff.isEmpty()) {
                        Map<String, Object> synth = new LinkedHashMap<>();
                        synth.put("respPerson", stuff);
                        safeSet(t, "attrMap", synth);
                    }
                }
            }

            if (safeGet(t, "routeTypeName") == null && !routeId.isEmpty()) {
                Object cachedRt = ROUTE_TYPE_CACHE.get(routeId);
                if (cachedRt != null) safeSet(t, "routeTypeName", cachedRt);
            }
        }

        // 第三遍：按原版排序方向排序（reorganizeData 在 !asc 时用 add(0, next)，所以这里 !asc 用降序，asc 用升序）
        final boolean asc = isOrderAsc(cl);
        Collections.sort(tasks, new Comparator<Object>() {
            @Override
            public int compare(Object a, Object b) {
                long ta = PatrolBridge.longField(a, "startTime");
                long tb = PatrolBridge.longField(b, "startTime");
                return asc ? Long.compare(ta, tb) : Long.compare(tb, ta);
            }
        });
    }

    /**
     * 兜底合并：若同一路线同一天同一类型仍因 respPerson 细微差异被拆成多条 XJTaskRouteDTO，合并为同一组，
     * 并保持组内任务按 startTime 升序排列（从早到晚，与原版视觉完全一致）。
     */
    @SuppressWarnings("unchecked")
    private static void mergeSameRouteGroups(List<Object> routes, boolean asc) {
        if (routes == null || routes.isEmpty()) return;
        Map<String, Object> byKey = new LinkedHashMap<>();
        for (Object r : routes) {
            if (r == null) continue;
            String key = PatrolBridge.boolField(r, "isTemp")
                    + "|" + PatrolBridge.str(r, "id")
                    + "|" + PatrolBridge.str(r, "planStartTime");
            Object existing = byKey.get(key);
            if (existing == null) {
                byKey.put(key, r);
            } else {
                // 优先保留有完整 respPerson / patrolType 的头部信息
                if (TextUtils.isEmpty(PatrolBridge.str(existing, "respPerson"))
                        && !TextUtils.isEmpty(PatrolBridge.str(r, "respPerson"))) {
                    safeSet(existing, "respPerson", PatrolBridge.str(r, "respPerson"));
                }
                if (TextUtils.isEmpty(PatrolBridge.str(existing, "patrolType"))
                        && !TextUtils.isEmpty(PatrolBridge.str(r, "patrolType"))) {
                    safeSet(existing, "patrolType", PatrolBridge.str(r, "patrolType"));
                }
                List<Object> dst = (List<Object>) safeGet(existing, "tasks");
                List<Object> src = (List<Object>) safeGet(r, "tasks");
                if (dst != null && src != null) {
                    for (Object t : src) {
                        if (!containsTableNo(dst, t)) {
                            dst.add(t);
                        }
                    }
                }
            }
        }
        if (byKey.size() < routes.size()) {
            routes.clear();
            routes.addAll(byKey.values());
        }
        // 统一保证每个路线分组内按计划开始时间正序排列（00:00 → 02:00 → 04:00 → ... → 22:00）
        Comparator<Object> byStartAsc = new Comparator<Object>() {
            @Override
            public int compare(Object a, Object b) {
                long ta = PatrolBridge.longField(a, "startTime");
                long tb = PatrolBridge.longField(b, "startTime");
                return Long.compare(ta, tb);
            }
        };
        for (Object r : routes) {
            if (r == null) continue;
            List<Object> taskList = (List<Object>) safeGet(r, "tasks");
            if (taskList != null && taskList.size() > 1) {
                Collections.sort(taskList, byStartAsc);
            }
        }
    }

    private static void fetchCompletedOnlineAsync(final Object ctrl, final ClassLoader cl, final String endDateStr) {
        long now = System.currentTimeMillis();
        String windowKey = endDateStr == null ? "ALL" : endDateStr;
        if (windowKey.equals(lastFetchWindowKey) && now - lastFetchAt < 15_000L) return;
        lastFetchWindowKey = windowKey;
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
            if (account == null) return;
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
            // 断网或在线接口不可用时静默忽略
        }
    }

    @SuppressWarnings("unchecked")
    private static void handleOnlineCompleted(Object entity, final Object ctrl, final ClassLoader cl) {
        try {
            if (entity == null) return;
            Object data = XposedHelpers.getObjectField(entity, "data");
            if (data == null) return;
            Object result = XposedHelpers.callMethod(data, "getResult");
            if (!(result instanceof List)) return;
            ServerSnapshotStore.captureServerTasks(cl, (List<?>) result);

            final List<Object> completed = new ArrayList<>();
            for (Object task : (List<Object>) result) {
                if (isCompleted(task)) {
                    completed.add(task);
                }
            }
            if (completed.isEmpty()) return;

            // 全部序列化与落盘扔到后台单线程批量执行，彻底杜绝主线程卡顿
            archiveBatchAsync(cl, completed, () -> {
                if (!DateCalendarFilterHook.hasCustomDay(ctrl)) {
                    MAIN.post(() -> rebuildAndPostList(ctrl, cl));
                }
            });
        } catch (Throwable t) {
            XLog.e("archive", "handleOnlineCompleted failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static void rebuildAndPostList(Object ctrl, ClassLoader cl) {
        try {
            if (DateCalendarFilterHook.hasCustomDay(ctrl)) return;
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
    // 临时内存详情缓存（供 DateCalendarFilterHook 查出的历史日期任务点开详情用）
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    public static void cacheEphemeralTask(ClassLoader cl, Object task) {
        if (task == null) return;
        String tableNo = PatrolBridge.str(task, "tableNo");
        if (TextUtils.isEmpty(tableNo)) return;
        EPHEMERAL_TASKS.put(tableNo, task);
        List<Object> areas = extractTaskAreasField(task);
        if (areas != null && !areas.isEmpty()) {
            String hostIp = currentHostIp(cl);
            for (Object a : areas) {
                if (a == null) continue;
                if (!hostIp.isEmpty()) safeSet(a, "ip", hostIp);
                if (TextUtils.isEmpty(PatrolBridge.str(a, "tableNo"))) {
                    safeSet(a, "tableNo", tableNo);
                }
            }
            EPHEMERAL_AREAS.put(tableNo, new ArrayList<>(areas));
        }
    }

    // -------------------------------------------------------------------------
    // 归档存储操作（内存优先 + 后台批量写盘）
    // -------------------------------------------------------------------------

    public static void archiveTask(final ClassLoader cl, final Object task, final List<Object> areas) {
        if (task == null) return;
        final List<Object> single = Collections.singletonList(task);
        final Map<String, List<Object>> areaMap = new HashMap<>();
        String tableNo = PatrolBridge.str(task, "tableNo");
        if (!TextUtils.isEmpty(tableNo) && areas != null && !areas.isEmpty()) {
            areaMap.put(tableNo, new ArrayList<>(areas));
        }
        archiveBatchWithAreasAsync(cl, single, areaMap, null);
    }

    private static void archiveBatchAsync(final ClassLoader cl, final List<Object> tasks, final Runnable onDone) {
        archiveBatchWithAreasAsync(cl, tasks, null, onDone);
    }

    private static void archiveBatchWithAreasAsync(
            final ClassLoader cl,
            final List<Object> tasks,
            final Map<String, List<Object>> explicitAreas,
            final Runnable onDone
    ) {
        final Context ctx = ModuleConfig.appContext();
        if (ctx == null || tasks == null || tasks.isEmpty()) {
            if (onDone != null) onDone.run();
            return;
        }
        final List<Object> snapshot = new ArrayList<>(tasks);
        IO_EXEC.execute(() -> {
            try {
                if (!storeLoaded) {
                    loadStoreFromDiskIntoMemory(ctx);
                    storeLoaded = true;
                }
                Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
                String hostIp = currentHostIp(cl);
                boolean changed = false;

                for (Object task : snapshot) {
                    if (task == null) continue;
                    String tableNo = PatrolBridge.str(task, "tableNo");
                    if (TextUtils.isEmpty(tableNo)) continue;
                    String ip = PatrolBridge.str(task, "ip");
                    if (TextUtils.isEmpty(ip)) ip = hostIp;
                    String key = ip + "|" + tableNo;

                    String taskJson = (String) XposedHelpers.callStaticMethod(gson, "gsonString", task);
                    if (TextUtils.isEmpty(taskJson)) continue;

                    List<Object> areas = explicitAreas != null ? explicitAreas.get(tableNo) : null;
                    if (areas == null || areas.isEmpty()) {
                        areas = extractTaskAreasField(task);
                    }
                    List<String> areaJsons = new ArrayList<>();
                    if (areas != null && !areas.isEmpty()) {
                        for (Object a : areas) {
                            String aj = (String) XposedHelpers.callStaticMethod(gson, "gsonString", a);
                            if (!TextUtils.isEmpty(aj)) areaJsons.add(aj);
                        }
                    } else {
                        ArchiveRecord prev = ARCHIVE_MEM.get(key);
                        if (prev != null && !prev.areaJsons.isEmpty()) {
                            areaJsons.addAll(prev.areaJsons);
                        }
                    }

                    long st = PatrolBridge.longField(task, "startTime");
                    ArchiveRecord prev = ARCHIVE_MEM.get(key);
                    if (prev == null || !taskJson.equals(prev.taskJson) || prev.areaJsons.size() != areaJsons.size()) {
                        ARCHIVE_MEM.put(key, new ArchiveRecord(key, tableNo, st, taskJson, areaJsons));
                        changed = true;
                    }
                }

                if (changed) {
                    flushMemoryToDisk(ctx);
                    XLog.i("archive", "batch persisted archive count=" + ARCHIVE_MEM.size());
                }
                if (onDone != null && changed) {
                    onDone.run();
                }
            } catch (Throwable t) {
                XLog.e("archive", "archiveBatchWithAreasAsync failed", t);
            }
        });
    }

    /** 若任务已在归档中，编辑后同步刷新归档副本，避免再次点开仍是旧数据。 */
    public static void syncIfArchived(ClassLoader cl, Object task, List<Object> areas) {
        if (task == null) return;
        String tableNo = PatrolBridge.str(task, "tableNo");
        if (TextUtils.isEmpty(tableNo)) return;
        if (EPHEMERAL_TASKS.containsKey(tableNo)) {
            cacheEphemeralTask(cl, task);
            if (areas != null && !areas.isEmpty()) {
                EPHEMERAL_AREAS.put(tableNo, new ArrayList<>(areas));
            }
        }
        String key = PatrolBridge.str(task, "ip") + "|" + tableNo;
        if (ARCHIVE_MEM.containsKey(key)) {
            archiveTask(cl, task, areas);
        }
    }

    public static int archivedCount(Context ctx) {
        if (storeLoaded) return ARCHIVE_MEM.size();
        if (ctx == null) return 0;
        return readStore(ctx).length();
    }

    public static void clearArchive(final Context ctx) {
        ARCHIVE_MEM.clear();
        EPHEMERAL_TASKS.clear();
        EPHEMERAL_AREAS.clear();
        if (ctx == null) return;
        IO_EXEC.execute(() -> {
            File f = storeFile(ctx);
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        });
    }

    public static Object findArchivedTask(ClassLoader cl, String tableNo) {
        if (TextUtils.isEmpty(tableNo)) return null;
        ensureMemoryLoadedQuick();
        Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
        Class<?> taskCls = PatrolBridge.cls(cl, CLS_TASK_DTO);
        for (ArchiveRecord rec : ARCHIVE_MEM.values()) {
            if (!tableNo.equals(rec.tableNo)) continue;
            try {
                Object dto = XposedHelpers.callStaticMethod(gson, "gsonToBean", rec.taskJson, taskCls);
                if (dto != null && ensureWorkRoute(dto, cl)) return dto;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static List<Object> findArchivedAreas(ClassLoader cl, String tableNo) {
        List<Object> out = new ArrayList<>();
        if (TextUtils.isEmpty(tableNo)) return out;
        ensureMemoryLoadedQuick();
        Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
        Class<?> areaCls = PatrolBridge.cls(cl, CLS_AREA_DTO);
        String hostIp = currentHostIp(cl);
        for (ArchiveRecord rec : ARCHIVE_MEM.values()) {
            if (!tableNo.equals(rec.tableNo)) continue;
            for (String aj : rec.areaJsons) {
                try {
                    Object dto = XposedHelpers.callStaticMethod(gson, "gsonToBean", aj, areaCls);
                    if (dto != null) {
                        if (!hostIp.isEmpty()) safeSet(dto, "ip", hostIp);
                        if (TextUtils.isEmpty(PatrolBridge.str(dto, "tableNo"))) safeSet(dto, "tableNo", tableNo);
                        out.add(dto);
                    }
                } catch (Throwable ignored) {}
            }
            break;
        }
        return out;
    }

    /** 仅从内存缓存按时间窗过滤后再反序列化（零磁盘 I/O、零无用 Gson 解析）。 */
    public static List<Object> loadArchivedTasksInRangeFromMemory(ClassLoader cl, Long dayStartMs, Long endMs) {
        List<Object> out = new ArrayList<>();
        if (!storeLoaded) {
            preloadStoreAsync();
            return out;
        }
        if (ARCHIVE_MEM.isEmpty()) return out;
        Class<?> gson = PatrolBridge.cls(cl, PatrolBridge.CLS_GSON);
        Class<?> taskCls = PatrolBridge.cls(cl, CLS_TASK_DTO);
        for (ArchiveRecord rec : ARCHIVE_MEM.values()) {
            if (!withinRange(rec.startTime, dayStartMs, endMs)) continue;
            try {
                Object dto = XposedHelpers.callStaticMethod(gson, "gsonToBean", rec.taskJson, taskCls);
                if (dto != null && ensureWorkRoute(dto, cl)) {
                    out.add(dto);
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static void ensureMemoryLoadedQuick() {
        if (storeLoaded) return;
        Context ctx = ModuleConfig.appContext();
        if (ctx != null) {
            loadStoreFromDiskIntoMemory(ctx);
            storeLoaded = true;
        }
    }

    private static synchronized void loadStoreFromDiskIntoMemory(Context ctx) {
        JSONObject store = readStore(ctx);
        if (store.length() == 0) return;
        Iterator<String> it = store.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONObject entry = store.optJSONObject(key);
            if (entry == null) continue;
            String tj = entry.optString("task", "");
            if (TextUtils.isEmpty(tj)) continue;
            String tableNo = entry.optString("tableNo", "");
            if (TextUtils.isEmpty(tableNo)) {
                int bar = key.indexOf('|');
                tableNo = bar >= 0 ? key.substring(bar + 1) : key;
            }
            long startTime = entry.optLong("startTime", 0L);
            if (startTime <= 0L) {
                try {
                    startTime = new JSONObject(tj).optLong("startTime", 0L);
                } catch (Throwable ignored) {}
            }
            List<String> areaJsons = new ArrayList<>();
            JSONArray arr = entry.optJSONArray("areas");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String aj = arr.optString(i, null);
                    if (!TextUtils.isEmpty(aj)) areaJsons.add(aj);
                }
            }
            ARCHIVE_MEM.put(key, new ArchiveRecord(key, tableNo, startTime, tj, areaJsons));
        }
    }

    private static synchronized void flushMemoryToDisk(Context ctx) {
        try {
            JSONObject store = new JSONObject();
            for (ArchiveRecord rec : ARCHIVE_MEM.values()) {
                JSONObject entry = new JSONObject();
                entry.put("tableNo", rec.tableNo);
                entry.put("startTime", rec.startTime);
                entry.put("task", rec.taskJson);
                if (!rec.areaJsons.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (String aj : rec.areaJsons) arr.put(aj);
                    entry.put("areas", arr);
                }
                store.put(rec.key, entry);
            }
            writeStore(ctx, store);
        } catch (Throwable t) {
            XLog.e("archive", "flushMemoryToDisk failed", t);
        }
    }

    private static boolean ensureWorkRoute(Object dto, ClassLoader cl) {
        try {
            String hostIp = currentHostIp(cl);
            if (!hostIp.isEmpty()) safeSet(dto, "ip", hostIp);
            if (XposedHelpers.getObjectField(dto, "workRoute") == null) {
                String tableNo = PatrolBridge.str(dto, "tableNo");
                String groupId = PatrolBridge.str(dto, "groupId");
                String groupName = PatrolBridge.str(dto, "groupName");
                Object route = XposedHelpers.newInstance(PatrolBridge.cls(cl, CLS_BASE_ROUTE));
                XposedHelpers.setObjectField(route, "id", !groupId.isEmpty() ? groupId : ("archived-" + tableNo));
                XposedHelpers.setObjectField(route, "name", groupName);
                XposedHelpers.setObjectField(route, "ip", !hostIp.isEmpty() ? hostIp : PatrolBridge.str(dto, "ip"));
                XposedHelpers.setObjectField(dto, "workRoute", route);
            } else if (!hostIp.isEmpty()) {
                safeSet(XposedHelpers.getObjectField(dto, "workRoute"), "ip", hostIp);
            }
            return PatrolBridge.longField(dto, "startTime") > 0L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // 工具方法
    // -------------------------------------------------------------------------

    private static String currentHostIp(ClassLoader cl) {
        try {
            Object v = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_APP), "getHost");
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isOrderAsc(ClassLoader cl) {
        try {
            Context ctx = ModuleConfig.appContext();
            if (ctx == null) return false;
            Object v = XposedHelpers.callStaticMethod(
                    PatrolBridge.cls(cl, CLS_SP_UTILS), "getParam", ctx, KEY_ORDER_ASC, Boolean.FALSE);
            return Boolean.TRUE.equals(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String extractRouteId(Object task) {
        Object wr = safeGet(task, "workRoute");
        String id = wr == null ? "" : PatrolBridge.str(wr, "id");
        if (!id.isEmpty()) return id;
        return PatrolBridge.str(task, "groupId");
    }

    private static String extractRouteName(Object task) {
        Object wr = safeGet(task, "workRoute");
        String name = wr == null ? "" : PatrolBridge.str(wr, "name");
        if (!name.isEmpty()) return name;
        return PatrolBridge.str(task, "groupName");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> getAttrMap(Object task) {
        Object v = safeGet(task, "attrMap");
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    private static Object safeGet(Object obj, String field) {
        if (obj == null) return null;
        try {
            return XposedHelpers.getObjectField(obj, field);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void safeSet(Object obj, String field, Object val) {
        if (obj == null) return;
        try {
            XposedHelpers.setObjectField(obj, field, val);
        } catch (Throwable ignored) {}
    }

    private static String formatDay(long ms) {
        if (ms <= 0L) return "";
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date(ms));
    }

    @SuppressWarnings("unchecked")
    public static List<Object> extractTaskAreasField(Object task) {
        try {
            Object v = XposedHelpers.getObjectField(task, "taskArea");
            if (v instanceof List) return (List<Object>) v;
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isCompleted(Object task) {
        return PatrolBridge.STATE_COMPLETED.equals(PatrolBridge.idValueId(task, "taskState"));
    }

    private static boolean isCompletedOrFinished(Object task) {
        return isCompleted(task) || PatrolBridge.boolField(task, "isFinished");
    }

    public static boolean containsTableNo(List<Object> list, Object candidate) {
        String target = PatrolBridge.str(candidate, "tableNo");
        if (target.isEmpty()) return false;
        for (Object item : list) {
            if (target.equals(PatrolBridge.str(item, "tableNo"))) return true;
        }
        return false;
    }

    private static boolean withinRange(long startMs, Long dayStartMs, Long endMs) {
        if (endMs == null) return true;
        if (startMs <= 0L) return true;
        if (dayStartMs != null && startMs < dayStartMs) return false;
        return startMs <= endMs;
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
        try {
            File target = storeFile(ctx);
            File tmp = new File(ctx.getFilesDir(), ARCHIVE_FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable t) {
            XLog.e("archive", "writeStore failed", t);
        }
    }
}

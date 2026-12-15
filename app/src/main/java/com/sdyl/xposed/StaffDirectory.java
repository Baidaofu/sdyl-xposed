package com.sdyl.xposed;

import android.text.TextUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import de.robv.android.xposed.XposedHelpers;

/**
 * 离线人员名录与系统字典查询（直接复用原版 supPlant.db 的 ContactEntityDao 与 SystemCodeEntityDao）。
 */
public final class StaffDirectory {
    private static final String CLS_APP = "com.supcon.mes.middleware.SupPlantApplication";
    private static final String CLS_SYSCODE_DAO_PROPS =
            "com.supcon.mes.middleware.model.bean.SystemCodeEntityDao$Properties";

    private StaffDirectory() {}

    public static final class StaffInfo {
        public final String staffId;
        public final String name;
        public final String code;
        public final String department;
        public final String position;

        public StaffInfo(String staffId, String name, String code, String department, String position) {
            this.staffId = staffId == null ? "" : staffId.trim();
            this.name = name == null ? "" : name.trim();
            this.code = code == null ? "" : code.trim();
            this.department = department == null ? "" : department.trim();
            this.position = position == null ? "" : position.trim();
        }

        public String displayTitle() {
            if (!name.isEmpty() && !code.isEmpty()) return name + "（" + code + "）";
            if (!name.isEmpty()) return name;
            return staffId;
        }

        public String displaySubtitle() {
            StringBuilder sb = new StringBuilder();
            if (!code.isEmpty()) sb.append("工号 ").append(code);
            if (!department.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(department);
            }
            if (!position.isEmpty()) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(position);
            }
            if (!staffId.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("ID ").append(staffId);
            }
            return sb.toString();
        }
    }

    public static final class CodeOption {
        public final String id;
        public final String value;

        public CodeOption(String id, String value) {
            this.id = id;
            this.value = value;
        }
    }

    private static volatile List<StaffInfo> cachedContacts;

    /** 当前登录账号 */
    public static StaffInfo currentAccount(ClassLoader cl) {
        try {
            Class<?> appCls = XposedHelpers.findClass(CLS_APP, cl);
            Object acc = XposedHelpers.callStaticMethod(appCls, "getAccountInfo");
            if (acc == null) return new StaffInfo("", "", "", "", "");
            Object idObj = XposedHelpers.callMethod(acc, "getStaffId");
            String staffId = idObj == null ? "" : String.valueOf(idObj);
            if ("0".equals(staffId)) staffId = "";
            String name = strField(acc, "staffName");
            String code = strField(acc, "staffCode");
            if (code.isEmpty()) code = strField(acc, "userName");
            String dept = strField(acc, "departmentName");
            return new StaffInfo(staffId, name, code, dept, "");
        } catch (Throwable t) {
            XLog.e("staff", "read currentAccount failed", t);
            return new StaffInfo("", "", "", "", "");
        }
    }

    /** 加载并缓存本地通讯录（约 9000 条，离线瞬时可查） */
    public static List<StaffInfo> allContacts(ClassLoader cl) {
        List<StaffInfo> cur = cachedContacts;
        if (cur != null && !cur.isEmpty()) return cur;
        List<StaffInfo> out = new ArrayList<>();
        try {
            Class<?> appCls = XposedHelpers.findClass(CLS_APP, cl);
            Object daoSession = XposedHelpers.callStaticMethod(appCls, "dao");
            if (daoSession == null) return out;
            Object contactDao = XposedHelpers.callMethod(daoSession, "getContactEntityDao");
            if (contactDao == null) return out;
            List<?> rows = (List<?>) XposedHelpers.callMethod(contactDao, "loadAll");
            if (rows != null) {
                for (Object r : rows) {
                    if (r == null) continue;
                    String id = strField(r, "staffId");
                    String name = strField(r, "name");
                    if (id.isEmpty() || name.isEmpty()) continue;
                    out.add(new StaffInfo(
                            id,
                            name,
                            strField(r, "code"),
                            strField(r, "departmentName"),
                            strField(r, "positionName")
                    ));
                }
            }
            if (!out.isEmpty()) {
                cachedContacts = out;
                XLog.i("staff", "loaded local contacts count=" + out.size());
            }
        } catch (Throwable t) {
            XLog.e("staff", "loadAll contacts failed", t);
        }
        return out;
    }

    /**
     * 解析当前任务关联的班组巡检成员（XJTaskDTO.staffIds），排在选择器最前面，点一下就能选！
     */
    public static List<StaffInfo> taskMembers(ClassLoader cl, Object taskDto) {
        Map<String, StaffInfo> result = new LinkedHashMap<>();
        StaffInfo self = currentAccount(cl);
        if (!self.staffId.isEmpty()) {
            result.put(self.staffId, self);
        }
        if (taskDto == null) return new ArrayList<>(result.values());

        String rawIds = strField(taskDto, "staffIds");
        if (rawIds.isEmpty()) return new ArrayList<>(result.values());

        List<StaffInfo> contacts = allContacts(cl);
        Map<String, StaffInfo> byId = new LinkedHashMap<>();
        for (StaffInfo s : contacts) {
            byId.put(s.staffId, s);
        }
        for (String part : rawIds.split(",")) {
            String id = part.trim();
            if (id.isEmpty()) continue;
            StaffInfo hit = byId.get(id);
            if (hit != null) {
                result.put(id, hit);
            }
        }
        return new ArrayList<>(result.values());
    }

    /** 按工号反查人员信息（优先当前账号，再查本地离线通讯录，未命中返回 null） */
    public static StaffInfo findByCode(ClassLoader cl, String staffCode) {
        String target = WhitelistRules.normalize(staffCode);
        if (target.isEmpty()) return null;
        StaffInfo self = currentAccount(cl);
        if (target.equals(WhitelistRules.normalize(self.code))) {
            return self;
        }
        for (StaffInfo s : allContacts(cl)) {
            if (target.equals(WhitelistRules.normalize(s.code))) {
                return s;
            }
        }
        return null;
    }

    /** 按 staffId 反查人员信息（优先当前账号，再查本地离线通讯录，未命中返回 null） */
    public static StaffInfo findById(ClassLoader cl, String staffId) {
        if (staffId == null) return null;
        String target = staffId.trim();
        if (target.isEmpty() || "0".equals(target) || "null".equalsIgnoreCase(target)) return null;
        StaffInfo self = currentAccount(cl);
        if (target.equals(self.staffId)) {
            return self;
        }
        for (StaffInfo s : allContacts(cl)) {
            if (target.equals(s.staffId)) {
                return s;
            }
        }
        return null;
    }

    /** 按姓名 / 工号 / ID 检索本地通讯录（精确优先，其次包含匹配） */
    public static List<StaffInfo> search(ClassLoader cl, String keyword, int limit) {
        List<StaffInfo> all = allContacts(cl);
        String q = keyword == null ? "" : keyword.trim();
        if (q.isEmpty()) {
            return all.subList(0, Math.min(limit, all.size()));
        }
        String ql = q.toLowerCase(Locale.ROOT);
        List<StaffInfo> exact = new ArrayList<>();
        List<StaffInfo> partial = new ArrayList<>();
        for (StaffInfo s : all) {
            if (s.code.equalsIgnoreCase(q) || s.name.equals(q) || s.staffId.equals(q)) {
                exact.add(s);
            } else if (s.name.toLowerCase(Locale.ROOT).contains(ql)
                    || s.code.toLowerCase(Locale.ROOT).contains(ql)
                    || s.department.toLowerCase(Locale.ROOT).contains(ql)
                    || s.staffId.contains(q)) {
                partial.add(s);
            }
        }
        List<StaffInfo> merged = new ArrayList<>(Math.min(limit, exact.size() + partial.size()));
        for (StaffInfo s : exact) {
            if (merged.size() >= limit) break;
            merged.add(s);
        }
        for (StaffInfo s : partial) {
            if (merged.size() >= limit) break;
            merged.add(s);
        }
        return merged;
    }

    /** 读取原版「手工签到原因」字典（PATROL_signInType） */
    public static List<CodeOption> manualSignReasons(ClassLoader cl) {
        List<CodeOption> out = new ArrayList<>();
        try {
            Class<?> appCls = XposedHelpers.findClass(CLS_APP, cl);
            Object daoSession = XposedHelpers.callStaticMethod(appCls, "dao");
            Object sysDao = XposedHelpers.callMethod(daoSession, "getSystemCodeEntityDao");
            Object qb = XposedHelpers.callMethod(sysDao, "queryBuilder");
            Class<?> propsCls = XposedHelpers.findClass(CLS_SYSCODE_DAO_PROPS, cl);
            Object entityCodeProp = XposedHelpers.getStaticObjectField(propsCls, "EntityCode");
            Object cond = XposedHelpers.callMethod(entityCodeProp, "eq", "PATROL_signInType");
            Class<?> whereCls = XposedHelpers.findClass("org.greenrobot.greendao.query.WhereCondition", cl);
            Object emptyArr = java.lang.reflect.Array.newInstance(whereCls, 0);
            XposedHelpers.callMethod(qb, "where", cond, emptyArr);
            List<?> list = (List<?>) XposedHelpers.callMethod(qb, "list");
            if (list != null) {
                for (Object item : list) {
                    String id = strField(item, "id");
                    String val = strField(item, "value");
                    if (!id.isEmpty() && !val.isEmpty()) {
                        out.add(new CodeOption(id, val));
                    }
                }
            }
        } catch (Throwable t) {
            XLog.e("staff", "load PATROL_signInType failed", t);
        }
        if (out.isEmpty()) {
            out.add(new CodeOption("PATROL_signInType/break", "标签损坏"));
            out.add(new CodeOption("PATROL_signInType/notPosted", "未贴标签"));
            out.add(new CodeOption("PATROL_signInType/other", "其他"));
        }
        return out;
    }

    private static String strField(Object obj, String name) {
        if (obj == null) return "";
        try {
            Object v = XposedHelpers.getObjectField(obj, name);
            if (v == null) return "";
            String s = String.valueOf(v);
            return "null".equals(s) || TextUtils.isEmpty(s) ? "" : s;
        } catch (Throwable ignored) {
            return "";
        }
    }
}

package com.sdyl.xposed;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 账户固定签名服务端校验与按账号隔离缓存（纯只读接口，绝不修改服务端数据）：
 * 1) 调用目标 App 原生只读接口 GET /inter-api/organization/v1/persons/ids?ids=<staffId>
 *    （备用 GET /inter-api/organization/v1/person/modify/page?personId=<staffId>）
 *    精确查询指定 staffId 的 PersonEntity.signPicUrl；
 * 2) 若服务器确认 signPicUrl 非空，通过 POST /inter-api/organization/v1/persons/downloadImage
 *    下载该账号签名图并校验图片解码有效，保存到 Constant.IMAGE_SAVE_XJ_TASK_PATH 下按 staffId 隔离的文件；
 * 3) 若服务器明确返回 signPicUrl 为空，立即清除该账号缓存并禁止开启自动已检；
 * 4) 离线时仅允许使用「同一服务器 + 同一 staffId」曾经经服务端核验通过且本地图片有效的缓存，
 *    绝不把 A 账号的签名误认给 B 账号。
 */
public final class AccountSignatureStore {
    private static final String PREF_NAME = "sdyl_xposed_account_signs_v1";
    private static final String CLS_API = "com.supcon.mes.mbap.network.Api";
    private static final String CLS_NETWORK_API = "com.supcon.mes.middleware.model.network.NetworkAPI";
    private static final String CLS_CONSTANT = "com.supcon.mes.middleware.constant.Constant";
    private static final long PREWARM_TTL_MS = 5L * 60_000L;

    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sdyl-acct-sign");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<String, Long> LAST_PREWARM_AT = new ConcurrentHashMap<>();

    public enum Status {
        VERIFIED_ONLINE,
        VERIFIED_CACHED,
        NO_SIGNATURE,
        OFFLINE_UNVERIFIED
    }

    public static final class VerifyResult {
        public final Status status;
        public final String staffId;
        public final String signPicUrl;
        public final String localPath;

        public VerifyResult(Status status, String staffId, String signPicUrl, String localPath) {
            this.status = status;
            this.staffId = staffId == null ? "" : staffId;
            this.signPicUrl = signPicUrl == null ? "" : signPicUrl;
            this.localPath = localPath == null ? "" : localPath;
        }

        public boolean isVerified() {
            return (status == Status.VERIFIED_ONLINE || status == Status.VERIFIED_CACHED)
                    && !TextUtils.isEmpty(localPath)
                    && isValidImageFile(localPath);
        }
    }

    public interface OnVerified {
        void onResult(VerifyResult result);
    }

    private AccountSignatureStore() {}

    /**
     * 安装后台静默预热 hook：联网进入首页或巡检管理时，为当前登录白名单账号预核验一次服务器签名，
     * 避免之后进入无信号现场时因未核验而无法开启自动已检。
     */
    public static void install(final ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!(p.thisObject instanceof Activity)) return;
                        String name = p.thisObject.getClass().getSimpleName();
                        if (!"MainActivity".equals(name) && !"XJOfflineHomeActivity".equals(name)) return;
                        if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                        prewarmCurrentAccount(cl);
                    } catch (Throwable ignored) {}
                }
            });
            XLog.i("sign", "账户服务器签名静默预热 hook 已安装");
        } catch (Throwable t) {
            XLog.e("sign", "install AccountSignatureStore prewarm hook failed", t);
        }
    }

    public static void prewarmCurrentAccount(final ClassLoader cl) {
        try {
            StaffDirectory.StaffInfo me = StaffDirectory.currentAccount(cl);
            if (me == null || TextUtils.isEmpty(me.staffId)) return;
            String key = SignatureRules.cacheKey(currentHostIp(cl), me.staffId);
            if (key.isEmpty()) return;
            long now = System.currentTimeMillis();
            Long prev = LAST_PREWARM_AT.get(key);
            if (prev != null && now - prev < PREWARM_TTL_MS) return;
            LAST_PREWARM_AT.put(key, now);
            verifyForStaffAsync(cl, me.staffId, null);
        } catch (Throwable ignored) {}
    }

    /**
     * 异步向服务器核验指定 staffId 是否已设置固定签名并准备好签名图片文件。
     */
    public static void verifyForStaffAsync(
            final ClassLoader cl,
            final String staffId,
            final OnVerified callback
    ) {
        final String cleanStaffId = staffId == null ? "" : staffId.trim();
        if (cl == null || TextUtils.isEmpty(cleanStaffId)) {
            postResult(callback, new VerifyResult(Status.NO_SIGNATURE, cleanStaffId, "", ""));
            return;
        }
        IO_EXEC.execute(() -> {
            VerifyResult result = verifyBlocking(cl, cleanStaffId);
            postResult(callback, result);
        });
    }

    private static void postResult(final OnVerified cb, final VerifyResult res) {
        if (cb == null) return;
        MAIN.post(() -> {
            try {
                cb.onResult(res);
            } catch (Throwable t) {
                XLog.e("sign", "verify callback failed", t);
            }
        });
    }

    private static VerifyResult verifyBlocking(ClassLoader cl, String staffId) {
        String hostIp = currentHostIp(cl);
        long staffIdLong;
        try {
            staffIdLong = Long.parseLong(staffId);
        } catch (NumberFormatException e) {
            XLog.i("sign", "invalid staffId for signature verify: " + staffId);
            return new VerifyResult(Status.NO_SIGNATURE, staffId, "", "");
        }

        try {
            Object networkApi = createNetworkApi(cl);
            if (networkApi == null) {
                return fallbackToAccountCache(hostIp, staffId);
            }

            // 1. 实时查询服务端该 staffId 的 PersonEntity.signPicUrl
            ServerSignQuery query = queryServerSignPicUrl(networkApi, staffIdLong, staffId);
            if (!query.serverResponded) {
                return fallbackToAccountCache(hostIp, staffId);
            }
            if (TextUtils.isEmpty(query.signPicUrl)) {
                // 服务器明确确认该账号没有签名：清除旧缓存，严禁开启
                clearCache(hostIp, staffId);
                XLog.i("sign", "server confirmed NO signature for staffId=" + staffId);
                return new VerifyResult(Status.NO_SIGNATURE, staffId, "", "");
            }

            // 2. 服务端存在 signPicUrl：检查按 (staffId + urlHash) 命名的图片是否已下载且有效
            File dir = resolveXjTaskPicDir(cl);
            if (dir == null) {
                return new VerifyResult(Status.OFFLINE_UNVERIFIED, staffId, query.signPicUrl, "");
            }
            if (!dir.exists()) dir.mkdirs();
            File targetFile = new File(dir, SignatureRules.accountSignatureFileName(staffId, query.signPicUrl));
            if (isValidImageFile(targetFile.getAbsolutePath())) {
                saveCache(hostIp, staffId, query.signPicUrl, targetFile.getAbsolutePath());
                XLog.i("sign", "verified signature (reused file) staffId=" + staffId);
                return new VerifyResult(Status.VERIFIED_ONLINE, staffId, query.signPicUrl, targetFile.getAbsolutePath());
            }

            // 3. 从服务器下载该账号签名图片并校验图片可解码
            boolean downloaded = downloadSignatureImage(networkApi, query.signPicUrl, targetFile);
            if (downloaded && isValidImageFile(targetFile.getAbsolutePath())) {
                saveCache(hostIp, staffId, query.signPicUrl, targetFile.getAbsolutePath());
                XLog.i("sign", "verified & downloaded signature staffId=" + staffId + " -> " + targetFile.getName());
                return new VerifyResult(Status.VERIFIED_ONLINE, staffId, query.signPicUrl, targetFile.getAbsolutePath());
            }

            XLog.i("sign", "signature image download failed for staffId=" + staffId);
            return fallbackToAccountCache(hostIp, staffId);
        } catch (Throwable t) {
            XLog.i("sign", "verifyForStaff network/error staffId=" + staffId + ": " + t.getMessage());
            return fallbackToAccountCache(hostIp, staffId);
        }
    }

    private static final class ServerSignQuery {
        final boolean serverResponded;
        final String signPicUrl;

        ServerSignQuery(boolean serverResponded, String signPicUrl) {
            this.serverResponded = serverResponded;
            this.signPicUrl = signPicUrl == null ? "" : signPicUrl.trim();
        }
    }

    private static ServerSignQuery queryServerSignPicUrl(Object networkApi, long staffIdLong, String staffIdStr) {
        // 优先调用与 SettingActivity / ModifyPersonalImageInfoController 相同的 getPerson(long)
        // 注意：BAP5CommonEntity<ArrayList<PersonEntity>> 的人员列表在 resp.list（而非 resp.data）！
        try {
            Object flowable = XposedHelpers.callMethod(networkApi, "getPerson", staffIdLong);
            Object resp = XposedHelpers.callMethod(flowable, "blockingFirst");
            if (resp != null) {
                Object listObj = null;
                try { listObj = XposedHelpers.getObjectField(resp, "list"); } catch (Throwable ignored) {}
                if (!(listObj instanceof List)) {
                    try { listObj = XposedHelpers.getObjectField(resp, "data"); } catch (Throwable ignored) {}
                }
                if (listObj instanceof List) {
                    List<?> list = (List<?>) listObj;
                    Object matched = null;
                    for (Object p : list) {
                        if (p == null) continue;
                        long pid = PatrolBridge.longField(p, "id");
                        if (pid == staffIdLong) {
                            matched = p;
                            break;
                        }
                    }
                    if (matched == null && list.size() == 1) {
                        matched = list.get(0);
                    }
                    if (matched != null) {
                        String url = readSignPicUrl(matched);
                        XLog.i("sign", "getPerson(" + staffIdLong + ") matched -> signPicUrl="
                                + (url.isEmpty() ? "<empty>" : url));
                        return new ServerSignQuery(true, url);
                    }
                    if (Boolean.TRUE.equals(XposedHelpers.getObjectField(resp, "success"))) {
                        XLog.i("sign", "getPerson(" + staffIdLong + ") returned empty list");
                        return new ServerSignQuery(true, "");
                    }
                } else if (Boolean.TRUE.equals(XposedHelpers.getObjectField(resp, "success"))) {
                    XLog.i("sign", "getPerson(" + staffIdLong + ") success with null list/data");
                    return new ServerSignQuery(true, "");
                }
            }
        } catch (Throwable t) {
            XLog.i("sign", "getPerson(" + staffIdLong + ") failed, trying getPersonInfoByPersonId: " + t.getMessage());
        }

        // 备用接口：GET /inter-api/organization/v1/person/modify/page?personId=<staffId>
        try {
            Object flowable = XposedHelpers.callMethod(networkApi, "getPersonInfoByPersonId", staffIdStr);
            Object resp = XposedHelpers.callMethod(flowable, "blockingFirst");
            if (resp != null) {
                Object data = null;
                try { data = XposedHelpers.getObjectField(resp, "data"); } catch (Throwable ignored) {}
                if (data == null) {
                    try { data = XposedHelpers.getObjectField(resp, "list"); } catch (Throwable ignored) {}
                }
                if (data != null) {
                    long pid = PatrolBridge.longField(data, "id");
                    if (pid <= 0L || pid == staffIdLong) {
                        String url = readSignPicUrl(data);
                        XLog.i("sign", "getPersonInfoByPersonId(" + staffIdStr + ") -> signPicUrl="
                                + (url.isEmpty() ? "<empty>" : url));
                        return new ServerSignQuery(true, url);
                    }
                }
                if (Boolean.TRUE.equals(XposedHelpers.getObjectField(resp, "success"))) {
                    return new ServerSignQuery(true, "");
                }
            }
        } catch (Throwable t) {
            XLog.i("sign", "getPersonInfoByPersonId(" + staffIdStr + ") failed: " + t.getMessage());
        }
        return new ServerSignQuery(false, "");
    }

    private static String readSignPicUrl(Object personEntity) {
        try {
            Object v = XposedHelpers.callMethod(personEntity, "getSignPicUrl");
            if (v != null) {
                String s = String.valueOf(v).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
            }
        } catch (Throwable ignored) {}
        String s = PatrolBridge.str(personEntity, "signPicUrl");
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static boolean downloadSignatureImage(Object networkApi, String signPicUrl, File outFile) {
        try {
            Object flowable = XposedHelpers.callMethod(networkApi, "downloadStaffPic", signPicUrl);
            Object resp = XposedHelpers.callMethod(flowable, "blockingFirst");
            if (resp == null) return false;
            Object data = XposedHelpers.getObjectField(resp, "data");
            String rawBase64 = "";
            if (data instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) data;
                Object val = map.get(signPicUrl);
                if (val == null && map.size() == 1) {
                    val = map.values().iterator().next();
                }
                if (val != null) rawBase64 = String.valueOf(val);
            } else if (data instanceof String) {
                rawBase64 = (String) data;
            }
            String cleanBase64 = SignatureRules.stripDataUriPrefix(rawBase64);
            if (cleanBase64.isEmpty()) return false;

            byte[] bytes = Base64.decode(cleanBase64, Base64.DEFAULT);
            if (bytes == null || bytes.length < 64) return false;
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return false;
            bmp.recycle();

            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(outFile.getAbsolutePath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
            }
            if (outFile.exists()) outFile.delete();
            return tmp.renameTo(outFile) && outFile.exists();
        } catch (Throwable t) {
            XLog.e("sign", "downloadSignatureImage failed", t);
            return false;
        }
    }

    /**
     * 为单条巡检任务复制一份独立的签名图到 Constant.IMAGE_SAVE_XJ_TASK_PATH（即 xj/pics/），
     * 确保原版 XJUploadTasksController.createZipFile 打包上传时自动收进 ZIP，且不会误删账号缓存图。
     */
    public static String prepareTaskSignatureFile(
            ClassLoader cl,
            String tableNo,
            String staffId,
            String verifiedAccountSignPath
    ) {
        if (TextUtils.isEmpty(verifiedAccountSignPath) || !isValidImageFile(verifiedAccountSignPath)) {
            return "";
        }
        try {
            File src = new File(verifiedAccountSignPath);
            File dir = resolveXjTaskPicDir(cl);
            if (dir == null) dir = src.getParentFile();
            if (dir == null) return "";
            if (!dir.exists()) dir.mkdirs();

            File dst = new File(dir, SignatureRules.taskSignatureFileName(tableNo, staffId));
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            return isValidImageFile(dst.getAbsolutePath()) ? dst.getAbsolutePath() : "";
        } catch (Throwable t) {
            XLog.e("sign", "prepareTaskSignatureFile failed", t);
            return "";
        }
    }

    public static boolean isValidImageFile(String path) {
        if (TextUtils.isEmpty(path)) return false;
        try {
            File f = new File(path);
            if (!f.isFile() || f.length() < 64) return false;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            return opts.outWidth > 0 && opts.outHeight > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static VerifyResult fallbackToAccountCache(String hostIp, String staffId) {
        SharedPreferences sp = prefs();
        String key = SignatureRules.cacheKey(hostIp, staffId);
        if (sp == null || key.isEmpty()) {
            return new VerifyResult(Status.OFFLINE_UNVERIFIED, staffId, "", "");
        }
        String raw = sp.getString(key, "");
        if (TextUtils.isEmpty(raw)) {
            return new VerifyResult(Status.OFFLINE_UNVERIFIED, staffId, "", "");
        }
        try {
            JSONObject obj = new JSONObject(raw);
            String cachedStaff = obj.optString("staffId", "");
            String url = obj.optString("signPicUrl", "");
            String path = obj.optString("localPath", "");
            if (staffId.equals(cachedStaff) && !TextUtils.isEmpty(url) && isValidImageFile(path)) {
                return new VerifyResult(Status.VERIFIED_CACHED, staffId, url, path);
            }
        } catch (Throwable ignored) {}
        return new VerifyResult(Status.OFFLINE_UNVERIFIED, staffId, "", "");
    }

    private static void saveCache(String hostIp, String staffId, String signPicUrl, String localPath) {
        SharedPreferences sp = prefs();
        String key = SignatureRules.cacheKey(hostIp, staffId);
        if (sp == null || key.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("staffId", staffId);
            obj.put("signPicUrl", signPicUrl);
            obj.put("localPath", localPath);
            obj.put("verifiedAt", System.currentTimeMillis());
            sp.edit().putString(key, obj.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static void clearCache(String hostIp, String staffId) {
        SharedPreferences sp = prefs();
        String key = SignatureRules.cacheKey(hostIp, staffId);
        if (sp == null || key.isEmpty()) return;
        sp.edit().remove(key).apply();
    }

    private static SharedPreferences prefs() {
        Context c = ModuleConfig.appContext();
        return c == null ? null : c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    private static Object createNetworkApi(ClassLoader cl) {
        try {
            Object api = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_API), "getInstance");
            Object retrofit = XposedHelpers.getObjectField(api, "retrofit");
            return XposedHelpers.callMethod(retrofit, "create", PatrolBridge.cls(cl, CLS_NETWORK_API));
        } catch (Throwable t) {
            XLog.e("sign", "createNetworkApi failed", t);
            return null;
        }
    }

    private static File resolveXjTaskPicDir(ClassLoader cl) {
        try {
            Object val = XposedHelpers.getStaticObjectField(PatrolBridge.cls(cl, CLS_CONSTANT), "IMAGE_SAVE_XJ_TASK_PATH");
            if (val instanceof String && !TextUtils.isEmpty((String) val)) {
                return new File((String) val);
            }
        } catch (Throwable ignored) {}
        Context c = ModuleConfig.appContext();
        if (c == null) return null;
        File ext = c.getExternalFilesDir(null);
        if (ext == null) return null;
        return new File(ext, "isupPlant" + File.separator + "xj" + File.separator + "pics");
    }

    private static String currentHostIp(ClassLoader cl) {
        try {
            Object ip = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_APP), "getIp");
            return ip == null ? "" : String.valueOf(ip).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }
}

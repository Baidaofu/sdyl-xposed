package com.sdyl.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 离线人员选择器：
 * 1) 顶部直接列出「当前登录账号 + 本任务班组成员」，点一下即选
 * 2) 搜索框支持按姓名 / 工号 / 部门 / ID 实时检索全公司本地通讯录（~9000 人）
 * 3) 底部保留「手动填写姓名/ID」兜底入口
 */
public final class StaffPickerDialog {

    public interface OnStaffPicked {
        void onPicked(StaffDirectory.StaffInfo staff);
    }

    private StaffPickerDialog() {}

    public static void show(
            final Context ctx,
            final ClassLoader cl,
            final Object taskDto,
            final String currentId,
            final String currentName,
            final OnStaffPicked cb
    ) {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] holder = new Dialog[1];

        // 1. 本任务相关人员快捷栏
        List<StaffDirectory.StaffInfo> members = StaffDirectory.taskMembers(cl, taskDto);
        if (!members.isEmpty()) {
            body.addView(UiKit.sectionLabel(ctx, "本任务成员（点选）"));
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = new LinearLayout(ctx);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            for (final StaffDirectory.StaffInfo s : members) {
                boolean selected = s.staffId.equals(currentId);
                TextView chip = new TextView(ctx);
                chip.setText(s.name);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                chip.setTextColor(selected ? Color.WHITE : UiKit.COLOR_PRIMARY);
                chip.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                chip.setBackground(UiKit.roundedRect(
                        ctx,
                        selected ? UiKit.COLOR_PRIMARY : UiKit.COLOR_PRIMARY_SOFT,
                        6, selected ? 0 : UiKit.COLOR_PRIMARY, selected ? 0 : 1));
                chip.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 6), UiKit.dp(ctx, 12), UiKit.dp(ctx, 6));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.rightMargin = UiKit.dp(ctx, 8);
                chip.setLayoutParams(clp);
                chip.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    if (cb != null) cb.onPicked(s);
                });
                chips.addView(chip);
            }
            hsv.addView(chips);
            body.addView(hsv);
        }

        // 2. 全员通讯录实时搜索
        int totalContacts = StaffDirectory.allContacts(cl).size();
        body.addView(UiKit.sectionLabel(ctx, "搜索本地通讯录（共 " + totalContacts + " 人）"));
        final EditText etSearch = UiKit.styledInput(ctx, "输入姓名 / 工号 / 部门搜索…", "");
        body.addView(etSearch);

        final LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = UiKit.dp(ctx, 8);
        listBox.setLayoutParams(llp);
        body.addView(listBox);

        final Runnable renderList = () -> {
            listBox.removeAllViews();
            String kw = etSearch.getText().toString().trim();
            List<StaffDirectory.StaffInfo> hits = StaffDirectory.search(cl, kw, 25);
            if (hits.isEmpty()) {
                TextView empty = UiKit.helperText(ctx, "未匹配到人员，可改换关键词或点左下角「手动填写」", UiKit.COLOR_MUTED);
                empty.setGravity(Gravity.CENTER_HORIZONTAL);
                empty.setPadding(0, UiKit.dp(ctx, 12), 0, UiKit.dp(ctx, 12));
                listBox.addView(empty);
                return;
            }
            for (int i = 0; i < hits.size(); i++) {
                final StaffDirectory.StaffInfo s = hits.get(i);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                boolean isCur = s.staffId.equals(currentId);
                row.setBackground(UiKit.roundedRect(
                        ctx,
                        isCur ? UiKit.COLOR_PRIMARY_SOFT : UiKit.COLOR_SURFACE,
                        6,
                        isCur ? UiKit.COLOR_PRIMARY : UiKit.COLOR_DIVIDER,
                        1));
                row.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 9), UiKit.dp(ctx, 12), UiKit.dp(ctx, 9));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = UiKit.dp(ctx, 6);
                row.setLayoutParams(rlp);

                TextView t1 = new TextView(ctx);
                t1.setText(s.displayTitle());
                t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                t1.setTextColor(UiKit.COLOR_TEXT);
                t1.setTypeface(Typeface.DEFAULT_BOLD);
                row.addView(t1);

                String sub = s.displaySubtitle();
                if (!sub.isEmpty()) {
                    TextView t2 = new TextView(ctx);
                    t2.setText(sub);
                    t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    t2.setTextColor(UiKit.COLOR_MUTED);
                    row.addView(t2);
                }

                row.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    if (cb != null) cb.onPicked(s);
                });
                listBox.addView(row);
            }
        };

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderList.run(); }
        });
        renderList.run();

        holder[0] = UiKit.showCardDialog(
                ctx,
                "选择巡检人员",
                "当前：" + (TextUtils.isEmpty(currentName) ? "未选择" : currentName),
                body,
                null,
                UiKit.COLOR_PRIMARY,
                null,
                "手动填写 ID/姓名",
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    showManualInput(ctx, currentId, currentName, cb);
                }
        );
    }

    private static void showManualInput(
            Context ctx,
            String currentId,
            String currentName,
            final OnStaffPicked cb
    ) {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);

        body.addView(UiKit.sectionLabel(ctx, "巡检人姓名"));
        final EditText etName = UiKit.styledInput(ctx, "如 邱健", currentName);
        body.addView(etName);

        body.addView(UiKit.sectionLabel(ctx, "巡检人内部 staffId"));
        final EditText etId = UiKit.styledInput(ctx, "数字 ID", currentId);
        body.addView(etId);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "手动填写巡检人",
                "仅当本地通讯录查不到该人时使用",
                body,
                "确定",
                UiKit.COLOR_PRIMARY,
                v -> {
                    String name = etName.getText().toString().trim();
                    String id = etId.getText().toString().trim();
                    if (name.isEmpty() || id.isEmpty()) {
                        UiKit.toast(ctx, "姓名与 staffId 不能为空");
                        return;
                    }
                    if (holder[0] != null) holder[0].dismiss();
                    if (cb != null) cb.onPicked(new StaffDirectory.StaffInfo(id, name, "", "", ""));
                },
                null, null
        );
    }
}

package cc.huoyan.opensource.morningcheck;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;

import cc.huoyan.opensource.morningcheck.domain.ActivationCodeInput;

/**
 * 激活码键区嵌入授权弹窗，实时编辑原字段；宿主负责连接、授权和扫码。
 */
public final class SdkActivationCodeDialog extends DialogFragment {
    public static final String TAG = "sdk_activation_code";
    public static final String RESULT_KEY = "sdk_activation_code_result";
    private static final int REGULAR = 0;
    private String draft = "", error = "";
    private int selectionStart, selectionEnd;
    private int rejectedSelectionStart = -1, rejectedSelectionEnd = -1;
    private boolean submitted, binding, rendering;
    private View panel, backspace;
    private SdkActivationCodeEditText editor;
    private TextView[] segments;
    private LinearLayout keyboard;
    private View hostDecor;
    private final View.OnLayoutChangeListener hostLayout = (view, left, top, right, bottom,
                                                            oldLeft, oldTop, oldRight, oldBottom) -> {
        if (right > left && bottom > top
                && (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop))
            resizeWindow();
    };
    private final Runnable repeatDelete = new Runnable() {
        @Override
        public void run() {
            if (backspace == null || !backspace.isPressed() || editor == null || submitted) return;
            deletePrevious();
            backspace.postDelayed(this, 80);
        }
    };

    /**
     * 同步登记弹窗，避免快速点击生成多个输入层。
     */
    public static void open(FragmentManager manager) {
        open(manager, "");
    }

    public static void open(FragmentManager manager, String initialCode) {
        open(manager, initialCode, false);
    }

    public static void open(FragmentManager manager, String initialCode, boolean switching) {
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        SdkActivationCodeDialog dialog = new SdkActivationCodeDialog();
        Bundle args = new Bundle();
        args.putString("initialCode", initialCode);
        args.putBoolean("switching", switching);
        dialog.setArguments(args);
        dialog.showNow(manager, TAG);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null && getArguments() != null) {
            draft = ActivationCodeInput.restore(getArguments().getString("initialCode", ""));
            selectionStart = selectionEnd = draft.length();
        }
        if (state != null) {
            draft = ActivationCodeInput.restore(state.getString("draft", ""));
            selectionStart = Math.max(0, Math.min(draft.length(), state.getInt("selectionStart", draft.length())));
            selectionEnd = Math.max(0, Math.min(draft.length(), state.getInt("selectionEnd", selectionStart)));
            error = state.getString("error", "");
            submitted = state.getBoolean("submitted");
        }
        setCancelable(!submitted);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle state) {
        AppCompatDialog dialog = new AppCompatDialog(requireContext());
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        panel = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_sdk_activation_code, null);
        dialog.setContentView(panel);
        editor = panel.findViewById(R.id.activation_code_editor);
        keyboard = panel.findViewById(R.id.activation_code_keyboard);
        segments = new TextView[]{panel.findViewById(R.id.activation_code_segment_1),
                panel.findViewById(R.id.activation_code_segment_2), panel.findViewById(R.id.activation_code_segment_3),
                panel.findViewById(R.id.activation_code_segment_4)};
        editor.setFilters(new InputFilter[]{(source, start, end, dest, dstart, dend) -> {
            String inserted = ActivationCodeInput.decode(source.subSequence(start, end).toString());
            if (inserted != null && ActivationCodeInput.accepts(dest.subSequence(0, dstart) + inserted + dest.subSequence(dend, dest.length()))) {
                rejectedSelectionStart = rejectedSelectionEnd = -1;
                return inserted;
            }
            // 空选区拒绝不会触发文字回调，不能留下一次替换的选区恢复标记。
            rejectedSelectionStart = dstart == dend ? -1 : editor.getSelectionStart();
            rejectedSelectionEnd = dstart == dend ? -1 : editor.getSelectionEnd();
            if (!binding) {
                error = getString(R.string.activation_code_invalid);
                renderError();
            }
            // 拒绝替换时返回原选区，不能因为非法粘贴而丢掉已输入的码。
            return dest.subSequence(dstart, dend);
        }});
        editor.bindSegments(segments, () -> {
            if (!binding && !submitted) rememberEditorState();
            render();
        });
        editor.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                boolean changed = !draft.equals(value.toString());
                draft = value.toString();
                if (!binding && changed && rejectedSelectionStart < 0) error = "";
                render();
            }

            @Override
            public void afterTextChanged(Editable value) {
                if (rejectedSelectionStart < 0) return;
                int start = rejectedSelectionStart, end = rejectedSelectionEnd;
                rejectedSelectionStart = rejectedSelectionEnd = -1;
                editor.setSelection(Math.min(value.length(), start), Math.max(0, Math.min(value.length(), end)));
            }
        });
        binding = true;
        editor.setText(draft);
        editor.setSelection(selectionStart, selectionEnd);
        binding = false;
        panel.findViewById(R.id.activation_code_clear).setOnClickListener(view -> {
            if (!submitted) editor.setText("");
        });
        panel.findViewById(R.id.activation_code_cancel).setOnClickListener(view -> {
            if (!submitted) dismiss();
        });
        panel.findViewById(R.id.activation_code_activate).setOnClickListener(view -> deliver(false));
        panel.findViewById(R.id.activation_code_scan).setOnClickListener(view -> deliver(true));
        createKeyboard(keyboard);
        bindKeyboard();
        render();
        return dialog;
    }

    /**
     * 宿主拒绝连接或授权条件时保留草稿，并允许修正或重试。
     */
    public void onSubmitRejected(String message) {
        submitted = false;
        error = message == null ? "" : message;
        setCancelable(true);
        if (panel != null) {
            render();
            resizeWindow();
        }
    }

    private void deliver(boolean scan) {
        if (submitted || getParentFragmentManager().isStateSaved()) return;
        String code = ActivationCodeInput.normalize(draft);
        if (!scan && code == null) return;
        rememberEditorState();
        stopRepeatingDelete();
        submitted = true;
        setCancelable(false);
        render();
        Bundle result = new Bundle();
        result.putString("action", scan ? "scan" : "activate");
        if (!scan) result.putString("code", code);
        // 不自动关闭：宿主拒绝请求或扫码取消时，当前草稿仍在这个 Fragment 中。
        getParentFragmentManager().setFragmentResult(RESULT_KEY, result);
    }

    private void render() {
        if (editor == null || segments == null || rendering) return;
        rendering = true;
        try {
            int position = editor.isEnabled() ? Math.max(0, editor.getSelectionStart()) : selectionStart;
            int active = draft.length() == 16 && position == 16 ? -1 : Math.min(3, position / 4);
            for (int i = 0; i < segments.length; i++) {
                int start = Math.min(draft.length(), i * 4);
                String part = draft.substring(start, Math.min(draft.length(), start + 4));
                segments[i].setText(part.isEmpty() ? "····" : part);
                segments[i].setTextColor(ContextCompat.getColor(requireContext(),
                        part.isEmpty() ? R.color.mc_muted : R.color.mc_ink));
                segments[i].setBackgroundResource(i == active
                        ? R.drawable.activation_code_segment_active : R.drawable.activation_code_segment);
            }
            View activate = panel.findViewById(R.id.activation_code_activate);
            activate.setEnabled(!submitted && ActivationCodeInput.complete(draft));
            if (editor.isEnabled() == submitted) {
                if (submitted) rememberEditorState();
                boolean previousBinding = binding;
                binding = true;
                try {
                    editor.setEnabled(!submitted);
                    if (!submitted) focusEditorAtSavedSelection();
                } finally {
                    binding = previousBinding;
                }
            }
            panel.findViewById(R.id.activation_code_scan).setEnabled(!submitted);
            panel.findViewById(R.id.activation_code_clear).setEnabled(!submitted);
            panel.findViewById(R.id.activation_code_cancel).setEnabled(!submitted);
            if (keyboard != null) setEnabled(keyboard, !submitted);
            renderError();
            editor.invalidate();
        } finally {
            rendering = false;
        }
    }

    /**
     * 禁用输入会让系统移动选区；提交前保留用户正在编辑的位置。
     */
    private void rememberEditorState() {
        if (editor == null) return;
        draft = editor.getText().toString();
        if (editor.isEnabled() && editor.getSelectionStart() >= 0 && editor.getSelectionEnd() >= 0) {
            selectionStart = Math.min(draft.length(), editor.getSelectionStart());
            selectionEnd = Math.min(draft.length(), editor.getSelectionEnd());
        }
    }

    private void focusEditorAtSavedSelection() {
        if (editor == null || submitted) return;
        boolean previousBinding = binding;
        binding = true;
        try {
            editor.requestFocus();
            editor.setSelection(Math.max(0, Math.min(editor.length(), selectionStart)),
                    Math.max(0, Math.min(editor.length(), selectionEnd)));
        } finally {
            binding = previousBinding;
        }
    }

    private String shownError = "";

    private void renderError() {
        if (panel == null) return;
        TextView message = panel.findViewById(R.id.activation_code_error);
        message.setVisibility(View.GONE);
        if (!error.isEmpty() && !error.equals(shownError))
            ToastEx.showFailureToast(requireContext(), error);
        shownError = error;
        View hint = panel.findViewWithTag("activation-alphabet-hint");
        if (hint != null) hint.setVisibility(error.isEmpty() ? View.VISIBLE : View.INVISIBLE);
    }

    private static void setEnabled(ViewGroup group, boolean enabled) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            child.setEnabled(enabled);
            if (child instanceof ViewGroup) setEnabled((ViewGroup) child, enabled);
        }
    }

    private void bindKeyboard() {
        for (int i = 0; i < keyboard.getChildCount(); i++) {
            ViewGroup row = (ViewGroup) keyboard.getChildAt(i);
            for (int j = 0; j < row.getChildCount(); j++) {
                View key = row.getChildAt(j);
                if ("activation-backspace".equals(key.getTag())) {
                    backspace = key;
                    key.setOnClickListener(view -> deletePrevious());
                    key.setOnLongClickListener(view -> {
                        deletePrevious();
                        view.postDelayed(repeatDelete, 80);
                        return true;
                    });
                    key.setOnTouchListener((view, event) -> {
                        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL)
                            view.removeCallbacks(repeatDelete);
                        return false;
                    });
                } else
                    key.setOnClickListener(view -> insert(((TextView) view).getText().toString()));
            }
        }
    }

    private void insert(String value) {
        if (editor == null || submitted) return;
        int start = Math.max(0, Math.min(editor.length(), Math.min(editor.getSelectionStart(), editor.getSelectionEnd())));
        int end = Math.max(start, Math.min(editor.length(), Math.max(editor.getSelectionStart(), editor.getSelectionEnd())));
        String inserted = ActivationCodeInput.decode(value);
        if (inserted == null || !ActivationCodeInput.accepts(editor.getText().subSequence(0, start) + inserted + editor.getText().subSequence(end, editor.length()))) {
            error = getString(R.string.activation_code_invalid);
            renderError();
            return;
        }
        editor.getText().replace(start, end, inserted);
        editor.requestFocus();
        // Editable 只更新文本和 span，专用键盘需要显式收起选区并移到新字符之后。
        editor.setSelection(start + inserted.length());
    }

    private void deletePrevious() {
        if (editor == null || submitted) return;
        int start = Math.max(0, Math.min(editor.length(), Math.min(editor.getSelectionStart(), editor.getSelectionEnd())));
        int end = Math.max(start, Math.min(editor.length(), Math.max(editor.getSelectionStart(), editor.getSelectionEnd())));
        if (start == end && start > 0) start--;
        if (start < end) {
            editor.getText().delete(start, end);
            editor.requestFocus();
            editor.setSelection(start);
        }
    }

    /**
     * XML 面板与配置测试共用真实键盘构建，不复制布局算法。
     */
    static void createKeyboard(View panel) {
        LinearLayout keyboard = panel.findViewById(R.id.activation_code_keyboard);
        keyboard.removeAllViews();
        String[] rows = {"123456789", "QWERTYUP", "ASDFGHJKL", "ZXCVBNM"};
        int gap = panel.getResources().getDimensionPixelSize(R.dimen.dp_3);
        int keyGap = (int) panel.getResources().getDimension(R.dimen.dp_4);
        int keyWidth = panel.getResources().getDimensionPixelSize(R.dimen.dp_32);
        int keyHeight = panel.getResources().getDimensionPixelSize(R.dimen.dp_26);
        for (int i = 0; i < rows.length; i++) {
            LinearLayout row = new LinearLayout(panel.getContext());
            row.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, keyHeight);
            if (i > 0) params.topMargin = gap;
            keyboard.addView(row, params);
            for (int j = 0; j < rows[i].length(); j++) {
                TextView key = (TextView) LayoutInflater.from(panel.getContext()).inflate(R.layout.item_activation_code_key, row, false);
                String character = rows[i].substring(j, j + 1);
                key.setText(character);
                key.setTag("activation-key-" + character);
                key.setFocusable(false);
                LinearLayout.LayoutParams keyParams = new LinearLayout.LayoutParams(keyWidth, keyHeight);
                if (j > 0) keyParams.leftMargin = keyGap;
                row.addView(key, keyParams);
            }
            if (i == 3) {
                ImageButton delete = new ImageButton(panel.getContext());
                delete.setImageResource(R.drawable.activation_code_backspace);
                delete.setBackgroundResource(R.drawable.activation_code_backspace_background);
                delete.setPadding(0, 0, 0, 0);
                delete.setContentDescription(panel.getContext().getString(R.string.activation_code_backspace));
                delete.setTag("activation-backspace");
                delete.setFocusable(false);
                LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(keyWidth * 2 + keyGap, keyHeight);
                deleteParams.leftMargin = keyGap;
                row.addView(delete, deleteParams);
            }
        }
    }

    /**
     * 复用收菜的自然高度和固定键帽，仅在窄窗口限制九列宽度。
     */
    static void fitPanel(View panel, int width, int height, int mode) {
        ((PanelLayout) panel).setMaxHeight(height);
        int padding = dimension(panel.getContext(), R.dimen.dp_6);
        fitKeyboard(panel.findViewById(R.id.activation_code_keyboard), Math.max(1, width - padding * 2));
    }

    /**
     * 第二项为可用高度上限，实际内容按需布局，短屏由中部滚动区让出固定操作区。
     */
    static int[] panelSize(int width, int height, Context context) {
        int margin = Math.round(32 * context.getResources().getDisplayMetrics().density);
        int panelWidth = Math.max(1, Math.min(dimension(context, R.dimen.dp_348), width - margin));
        return new int[]{panelWidth, Math.max(1, height - margin), REGULAR};
    }

    private static int dimension(Context context, int id) {
        return context.getResources().getDimensionPixelSize(id);
    }

    private static void fitKeyboard(LinearLayout keyboard, int width) {
        Context context = keyboard.getContext();
        int gap = Math.min((int) context.getResources().getDimension(R.dimen.dp_4), Math.max(0, (width - 9) / 8));
        int keyWidth = Math.max(1, Math.min(dimension(context, R.dimen.dp_32), (width - gap * 8) / 9));
        int keyHeight = dimension(context, R.dimen.dp_26);
        for (int index = 0; index < keyboard.getChildCount(); index++) {
            LinearLayout row = (LinearLayout) keyboard.getChildAt(index);
            for (int column = 0; column < row.getChildCount(); column++) {
                View key = row.getChildAt(column);
                boolean delete = "activation-backspace".equals(key.getTag());
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        delete ? keyWidth * 2 + gap : keyWidth, keyHeight);
                if (column > 0) params.leftMargin = gap;
                key.setLayoutParams(params);
            }
        }
    }

    /**
     * 与收菜同样限制最大高度，保留顶部扫码和底部确认，正文及键区允许滚动。
     */
    public static final class PanelLayout extends LinearLayout {
        private int maxHeight = Integer.MAX_VALUE;

        public PanelLayout(Context context, AttributeSet attributes) {
            super(context, attributes);
        }

        void setMaxHeight(int height) {
            maxHeight = Math.max(1, height);
            requestLayout();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int limit = MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
                    ? maxHeight : Math.min(maxHeight, MeasureSpec.getSize(heightSpec));
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
        }
    }

    boolean isKeyboardShowing() {
        return keyboard != null && keyboard.isShown();
    }

    View keyboardView() {
        return keyboard;
    }

    private void stopRepeatingDelete() {
        if (backspace != null) {
            backspace.removeCallbacks(repeatDelete);
            backspace.setPressed(false);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        // Android 10 及以前的配置回调可能先于宿主测量；实际尺寸变化后再次适配。
        hostDecor = requireActivity().getWindow().getDecorView();
        hostDecor.addOnLayoutChangeListener(hostLayout);
        resizeWindow();
        focusEditorAtSavedSelection();
        render();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration configuration) {
        super.onConfigurationChanged(configuration);
        resizeWindow();
    }

    private void resizeWindow() {
        if (!isAdded() || getDialog() == null || panel == null) return;
        Window window = getDialog().getWindow();
        if (window == null) return;
        View decor = requireActivity().getWindow().getDecorView();
        // 恢复弹窗可能先于宿主首帧，零尺寸时复用显示尺寸，避免窗口宽度变成负数。
        int hostWidth = decor.getWidth() > 0 ? decor.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int hostHeight = decor.getHeight() > 0 ? decor.getHeight() : getResources().getDisplayMetrics().heightPixels;
        int[] size = panelSize(hostWidth, hostHeight, panel.getContext());
        int width = size[0], height = size[1];
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setDimAmount(0.4f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.gravity = Gravity.CENTER;
        attributes.y = 0;
        window.setAttributes(attributes);
        ImmersiveUi.enable(window);
        fitPanel(panel, width, height, size[2]);
        if (getArguments() != null && getArguments().getBoolean("switching")) {
            ((TextView) panel.findViewById(R.id.activation_code_title)).setText(R.string.model_switch_code_title);
            ((TextView) panel.findViewById(R.id.activation_code_rules)).setText(R.string.model_switch_code_hint);
            ((TextView) panel.findViewById(R.id.activation_code_scan)).setText(R.string.model_switch_code_scan);
        }
        panel.requestLayout();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle out) {
        rememberEditorState();
        out.putString("draft", draft);
        out.putInt("selectionStart", selectionStart);
        out.putInt("selectionEnd", selectionEnd);
        out.putString("error", error);
        out.putBoolean("submitted", submitted);
        super.onSaveInstanceState(out);
    }

    @Override
    public void onStop() {
        if (hostDecor != null) hostDecor.removeOnLayoutChangeListener(hostLayout);
        hostDecor = null;
        stopRepeatingDelete();
        super.onStop();
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        super.onDismiss(dialog);
        if (isAdded()) {
            Bundle result = new Bundle();
            result.putString("action", "dismissed");
            getParentFragmentManager().setFragmentResult(RESULT_KEY, result);
        }
    }

    @Override
    public void onDestroyView() {
        stopRepeatingDelete();
        keyboard = null;
        if (backspace != null) backspace.removeCallbacks(repeatDelete);
        rememberEditorState();
        if (editor != null) editor.bindSegments(null, null);
        panel = backspace = null;
        editor = null;
        segments = null;
        super.onDestroyView();
    }
}

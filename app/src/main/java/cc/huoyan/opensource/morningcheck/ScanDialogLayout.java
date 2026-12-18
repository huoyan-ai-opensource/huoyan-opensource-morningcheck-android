package cc.huoyan.opensource.morningcheck;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * 场所扫码优先放大取景区，激活扫码保留 16:9。小窗口内的异常操作区仍可滚动。
 */
public final class ScanDialogLayout extends FrameLayout {
    private int panelMaxWidth;

    public ScanDialogLayout(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        panelMaxWidth = findViewById(R.id.scan_dialog_panel).getLayoutParams().width;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int margin = getResources().getDimensionPixelSize(R.dimen.dp_12);
        boolean login = getId() == R.id.login_root;
        int available = MeasureSpec.getSize(widthSpec) - margin * 2;
        if (login) available -= getPaddingLeft() + getPaddingRight();
        int width = Math.max(1, Math.min(available, panelMaxWidth));
        View panel = findViewById(R.id.scan_dialog_panel);
        LayoutParams params = (LayoutParams) panel.getLayoutParams();
        params.width = width;
        params.topMargin = params.bottomMargin = margin;
        View preview = findViewById(R.id.scan_dialog_preview_frame);
        int innerWidth = Math.max(1, width - panel.getPaddingLeft() - panel.getPaddingRight());
        int previewHeight = innerWidth * 9 / 16;
        if (login) {
            // 先实测标题、切换按钮和重试区的高度，适配大字体及横屏短窗口。
            int height = MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom()
                    - margin * 2 - panel.getPaddingTop() - panel.getPaddingBottom();
            ViewGroup column = (ViewGroup) preview.getParent();
            for (int i = 0; i < column.getChildCount(); i++) {
                View child = column.getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
                height -= lp.topMargin + lp.bottomMargin;
                if (child == preview) continue;
                child.measure(MeasureSpec.makeMeasureSpec(innerWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                height -= child.getMeasuredHeight();
            }
            int preferred = MeasureSpec.getSize(widthSpec) > MeasureSpec.getSize(heightSpec)
                    ? innerWidth * 3 / 4 : innerWidth;
            previewHeight = Math.max(getResources().getDimensionPixelSize(R.dimen.dp_96),
                    Math.min(preferred, height));
        }
        preview.getLayoutParams().height = Math.max(1, previewHeight);
        super.onMeasure(widthSpec, heightSpec);
    }
}

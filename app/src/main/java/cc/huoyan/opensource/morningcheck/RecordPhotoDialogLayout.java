package cc.huoyan.opensource.morningcheck;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 照片弹窗按原图比例收拢，先给标题和操作按钮留足空间，再分配大图区域。
 */
public final class RecordPhotoDialogLayout extends FrameLayout {
    private float aspect = 16f / 9f;

    public RecordPhotoDialogLayout(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    boolean fitPhoto(int width, int height) {
        if (width <= 0 || height <= 0) return false;
        float ratio = (float) width / height;
        if (aspect == ratio) return false;
        aspect = ratio;
        requestLayout();
        return true;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        int height = MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom();
        int maxWidth = Math.max(1, Math.round(width * (width > height ? .74f : .94f)));
        int maxHeight = Math.max(1, Math.round(height * .84f));
        View panel = findViewById(R.id.page_content);
        View heading = findViewById(R.id.photo_heading);
        View actions = findViewById(R.id.photo_actions);
        int sidePadding = panel.getPaddingLeft() + panel.getPaddingRight();
        int imageWidth = Math.max(1, maxWidth - sidePadding);
        int barWidth = Math.min(imageWidth, getResources().getDimensionPixelSize(R.dimen.dp_220));
        actions.getLayoutParams().width = barWidth;
        int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        actions.measure(MeasureSpec.makeMeasureSpec(barWidth, MeasureSpec.EXACTLY), natural);
        int fixed = panel.getPaddingTop() + panel.getPaddingBottom() + actions.getMeasuredHeight();
        heading.measure(MeasureSpec.makeMeasureSpec(imageWidth, MeasureSpec.EXACTLY), natural);
        int imageHeight = Math.max(1, maxHeight - fixed - heading.getMeasuredHeight());
        // 竖图缩窄后标题可能换行，重新测量标题，不挤掉底部按钮。
        imageWidth = Math.min(imageWidth, Math.max(barWidth, Math.round(imageHeight * aspect)));
        heading.measure(MeasureSpec.makeMeasureSpec(imageWidth, MeasureSpec.EXACTLY), natural);
        LayoutParams params = (LayoutParams) panel.getLayoutParams();
        params.width = imageWidth + sidePadding;
        params.height = Math.min(maxHeight, fixed + heading.getMeasuredHeight() + Math.round(imageWidth / aspect));
        super.onMeasure(widthSpec, heightSpec);
    }
}

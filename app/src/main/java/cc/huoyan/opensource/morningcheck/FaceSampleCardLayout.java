package cc.huoyan.opensource.morningcheck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * 照片与右上角删除按钮共用图片区域，统一裁切四角。
 */
public final class FaceSampleCardLayout extends FrameLayout {
    private final Path cardClip = new Path();
    private final float cornerRadius;

    public FaceSampleCardLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        cornerRadius = getResources().getDimension(R.dimen.mc_corner_control);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        // 按网格列宽统一为 3:4 竖图，图片加载和复用时不改变行高。
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY) {
            int height = Math.round(MeasureSpec.getSize(widthSpec) * 4f / 3f);
            heightSpec = MeasureSpec.makeMeasureSpec(resolveSize(height, heightSpec), MeasureSpec.EXACTLY);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        float radius = Math.min(cornerRadius, Math.min(width, height) / 2f);
        cardClip.reset();
        cardClip.addRoundRect(0, 0, width, height, radius, radius, Path.Direction.CW);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        // 直接裁切所有子内容，软件绘制时也不能让照片背景盖住卡片的顶部圆角。
        int saved = canvas.save();
        try {
            canvas.clipPath(cardClip);
            super.dispatchDraw(canvas);
        } finally {
            canvas.restoreToCount(saved);
        }
    }
}

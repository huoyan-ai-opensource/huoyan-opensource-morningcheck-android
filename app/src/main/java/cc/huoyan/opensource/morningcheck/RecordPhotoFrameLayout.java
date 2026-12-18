package cc.huoyan.opensource.morningcheck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 采集照片按实际宽高比铺满卡片，解码完成前按常用的横屏画面占位。
 */
public final class RecordPhotoFrameLayout extends FrameLayout {
    private final Path photoClip = new Path();
    private final float cornerRadius;

    public RecordPhotoFrameLayout(Context context, AttributeSet attributes) {
        super(context, attributes);
        cornerRadius = getResources().getDimension(R.dimen.mc_corner_control);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        ImageView image = (ImageView) getChildAt(0);
        Drawable photo = image.getDrawable();
        float ratio = photo != null && photo.getIntrinsicWidth() > 0 && photo.getIntrinsicHeight() > 0
                ? (float) photo.getIntrinsicHeight() / photo.getIntrinsicWidth() : 9f / 16f;
        int height = resolveSize(Math.round(width * ratio), heightSpec);
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        float radius = Math.min(cornerRadius, Math.min(width, height) / 2f);
        photoClip.reset();
        // 图片底边与说明栏相接，只裁上方两个角。
        photoClip.addRoundRect(0, 0, width, height,
                new float[]{radius, radius, radius, radius, 0, 0, 0, 0}, Path.Direction.CW);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        // 部分设备的软件绘制不执行父卡片的轮廓裁剪。
        int saved = canvas.save();
        try {
            canvas.clipPath(photoClip);
            super.dispatchDraw(canvas);
        } finally {
            canvas.restoreToCount(saved);
        }
    }
}

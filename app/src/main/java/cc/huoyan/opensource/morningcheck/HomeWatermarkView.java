package cc.huoyan.opensource.morningcheck;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;

/**
 * 首页底部品牌水印，沿用收菜的间距和倾角。
 */
public final class HomeWatermarkView extends View {
    private final Drawable logo;
    private final float density;

    public HomeWatermarkView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        logo = context.getDrawable(R.drawable.mc_brand_wordmark).mutate();
        logo.setAlpha(14);
        int width = Math.round(124 * density);
        int height = Math.round(width * (float) logo.getIntrinsicHeight() / logo.getIntrinsicWidth());
        logo.setBounds(0, 0, width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        for (int x = Math.round(24 * density); x < getWidth(); x += Math.round(210 * density)) {
            canvas.save();
            canvas.translate(x, 44 * density);
            canvas.rotate(-24);
            logo.draw(canvas);
            canvas.restore();
        }
    }
}

package cc.huoyan.opensource.morningcheck.camera;

import android.content.SharedPreferences;

/**
 * 每个采集角色独立保存画面参数，范围以归正、旋转、镜像后的画面归一化坐标表示。
 */
public final class CameraImageOptions {
    public final String resolution;
    public final boolean mirror;
    public final int rotation;
    public final float left, top, right, bottom;

    public CameraImageOptions(String resolution, boolean mirror, float left, float top, float right, float bottom) {
        this(resolution, mirror, 0, left, top, right, bottom);
    }

    public CameraImageOptions(String resolution, boolean mirror, int rotation,
                              float left, float top, float right, float bottom) {
        this.resolution = resolution == null ? "" : resolution;
        this.mirror = mirror;
        if (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270)
            throw new IllegalArgumentException("只支持直角旋转");
        this.rotation = rotation;
        if (!Float.isFinite(left) || !Float.isFinite(top) || !Float.isFinite(right) || !Float.isFinite(bottom)
                || left < 0 || top < 0 || right > 1 || bottom > 1 || right - left < .05f - 0.000001f || bottom - top < .05f - 0.000001f)
            throw new IllegalArgumentException("采集范围必须在画面内且宽高不少于 5%");
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    public static CameraImageOptions defaults() {
        return new CameraImageOptions("", false, 0, 0, 1, 1);
    }

    public static CameraImageOptions read(SharedPreferences prefs, String role) {
        String key = role + "_image_";
        try {
            return new CameraImageOptions(prefs.getString(key + "resolution", ""), prefs.getBoolean(key + "mirror", false),
                    prefs.getInt(key + "rotation", 0), prefs.getFloat(key + "left", 0), prefs.getFloat(key + "top", 0),
                    prefs.getFloat(key + "right", 1), prefs.getFloat(key + "bottom", 1));
        } catch (IllegalArgumentException invalid) {
            return defaults();
        }
    }

    public void save(SharedPreferences.Editor edit, String role) {
        String key = role + "_image_";
        edit.putString(key + "resolution", resolution).putBoolean(key + "mirror", mirror)
                .putInt(key + "rotation", rotation)
                .putFloat(key + "left", left).putFloat(key + "top", top)
                .putFloat(key + "right", right).putFloat(key + "bottom", bottom);
    }

    public CameraImageOptions fullPreview() {
        return new CameraImageOptions(resolution, mirror, rotation, 0, 0, 1, 1);
    }

    public boolean sameSettings(CameraImageOptions other) {
        return rotation == other.rotation && mirror == other.mirror && resolution.equals(other.resolution)
                && left == other.left && top == other.top && right == other.right && bottom == other.bottom;
    }

    public CameraImageOptions withRotation(int degrees) {
        // 采集范围跟随原来的实物区域。左右镜像在旋转后执行，映射已有选区时方向相反。
        int delta = ((mirror ? rotation - degrees : degrees - rotation) + 360) % 360;
        switch (delta) {
            case 90:
                return new CameraImageOptions(resolution, mirror, degrees, 1 - bottom, left, 1 - top, right);
            case 180:
                return new CameraImageOptions(resolution, mirror, degrees, 1 - right, 1 - bottom, 1 - left, 1 - top);
            case 270:
                return new CameraImageOptions(resolution, mirror, degrees, top, 1 - right, bottom, 1 - left);
            default:
                return this;
        }
    }

    /**
     * UVC 直接提供原始 RGB。按目标行反查源像素，一次拷贝完成旋转、镜像和裁剪。
     */
    public byte[] pixels(byte[] source, int width, int height) {
        return pixels(source, width, height, rotation);
    }

    byte[] uprightPixels(byte[] source, int width, int height) {
        // Camera2 已在 YUV 转换时合并用户旋转。
        return pixels(source, width, height, 0);
    }

    private byte[] pixels(byte[] source, int width, int height, int degrees) {
        boolean swap = degrees == 90 || degrees == 270;
        int fullWidth = swap ? height : width, fullHeight = swap ? width : height;
        int x0 = leftPixel(fullWidth), y0 = topPixel(fullHeight), w = width(fullWidth), h = height(fullHeight);
        if (degrees == 0 && !mirror && w == width && h == height) return source;
        int x = mirror ? fullWidth - 1 - x0 : x0;
        int start, step, rowStep;
        switch (degrees) {
            case 90:
                start = (height - 1 - x) * width + y0;
                step = -width;
                rowStep = 1;
                break;
            case 180:
                start = (height - 1 - y0) * width + width - 1 - x;
                step = -1;
                rowStep = -width;
                break;
            case 270:
                start = x * width + width - 1 - y0;
                step = width;
                rowStep = -1;
                break;
            default:
                start = y0 * width + x;
                step = 1;
                rowStep = width;
        }
        if (mirror) step = -step;
        byte[] output = new byte[w * h * 3];
        for (int y = 0; y < h; y++) {
            int from = (start + y * rowStep) * 3;
            int to = y * w * 3;
            if (step == 1) {
                System.arraycopy(source, from, output, to, w * 3);
                continue;
            }
            for (int col = 0; col < w; col++, from += step * 3) {
                output[to++] = source[from];
                output[to++] = source[from + 1];
                output[to++] = source[from + 2];
            }
        }
        return output;
    }

    public int leftPixel(int width) {
        return Math.min(width - 1, (int) (left * width));
    }

    public int topPixel(int height) {
        return Math.min(height - 1, (int) (top * height));
    }

    public int width(int width) {
        return Math.max(1, Math.min(width, (int) (right * width)) - leftPixel(width));
    }

    public int height(int height) {
        return Math.max(1, Math.min(height, (int) (bottom * height)) - topPixel(height));
    }
}

package cc.huoyan.opensource.morningcheck.camera;

import android.app.Activity;
import android.os.Bundle;

/**
 * 系统将摄像头交给默认应用前已处理本次连接的 USB 授权。
 * 此入口不消费外部参数、不占用镜头，实际采集仍由业务页面按所选设备检查权限。
 */
public final class UsbCameraAttachActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        finish();
    }
}

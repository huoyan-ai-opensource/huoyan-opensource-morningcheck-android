package cc.huoyan.morningcheck.sdk.client;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import org.json.JSONException;
import org.json.JSONObject;

import cc.huoyan.morningcheck.app.aidl.AppUpdateResultParcel;
import cc.huoyan.morningcheck.app.aidl.BaseResultParcel;

/**
 * 新增事务显式检查 transact=false，避免旧 SDK 的空 Parcel 被误认成无更新。
 */
final class AidlUpdateCalls {
    static final int QUERY = IBinder.FIRST_CALL_TRANSACTION + 24;
    static final int LOCALIZED_QUERY = IBinder.FIRST_CALL_TRANSACTION + 25;
    static final int CONFIGURE_LANGUAGE = IBinder.FIRST_CALL_TRANSACTION + 26;
    static final int REPORT_CLIENT_APP_INFO = IBinder.FIRST_CALL_TRANSACTION + 27;
    private static final String DESCRIPTOR = "cc.huoyan.morningcheck.app.aidl.ISdkCommService";

    private AidlUpdateCalls() {
    }

    static BaseResultParcel configure(IBinder binder, String language) throws RemoteException {
        SdkConfig.validateLanguage(language);
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(language);
            if (!binder.transact(CONFIGURE_LANGUAGE, data, reply, 0)) {
                return unsupportedLanguage(language);
            }
            reply.readException();
            if (reply.readInt() == 0)
                throw new UnsupportedOperationException("SDK language configuration response is empty.");
            return BaseResultParcel.CREATOR.createFromParcel(reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    static BaseResultParcel unsupportedLanguage(String language) {
        if ("zh".equals(SdkConfig.validateLanguage(language))) return new BaseResultParcel(0, null);
        throw new UnsupportedOperationException(
                "This SDK does not support language configuration. Please upgrade the SDK.");
    }

    static BaseResultParcel reportClientAppInfo(IBinder binder, JSONObject params)
            throws RemoteException, JSONException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(params.getString("app_package"));
            data.writeString(params.getString("app_name"));
            data.writeString(params.getString("app_version"));
            data.writeString(params.has("sn") && !params.isNull("sn") ? params.getString("sn") : null);
            if (!binder.transact(REPORT_CLIENT_APP_INFO, data, reply, 0))
                return new BaseResultParcel(HuoyanClient.ERROR_UNSUPPORTED, "当前 SDK 不支持客户端信息上报");
            reply.readException();
            if (reply.readInt() == 0)
                throw new UnsupportedOperationException("晨检 SDK 客户端信息上报回执为空");
            return BaseResultParcel.CREATOR.createFromParcel(reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    static AppUpdateResultParcel query(IBinder binder, JSONObject params, String defaultLanguage)
            throws RemoteException, JSONException {
        String language = params.has("language") ? params.getString("language") : defaultLanguage;
        SdkConfig.validateLanguage(language);
        boolean english = "en".equals(language);
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(params.getString("app_channel"));
            data.writeInt(params.getInt("version_code"));
            if (english) data.writeString(language);
            if (!binder.transact(english ? LOCALIZED_QUERY : QUERY, data, reply, 0))
                throw new UnsupportedOperationException(english
                        ? "This SDK does not support localized app update queries. Please upgrade the SDK."
                        : "当前 SDK 不支持应用更新查询，请先升级 SDK");
            reply.readException();
            if (reply.readInt() == 0)
                throw new UnsupportedOperationException(english
                        ? "The SDK update response is empty." : "SDK 应用更新回执为空");
            return AppUpdateResultParcel.CREATOR.createFromParcel(reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}

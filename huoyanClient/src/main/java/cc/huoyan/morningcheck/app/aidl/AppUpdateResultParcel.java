package cc.huoyan.morningcheck.app.aidl;

import android.os.Parcel;
import android.os.Parcelable;

/**
 * 仅查询应用更新的回执；载荷与 WS data 使用相同字段，保持旧 AIDL 方法线序不变。
 */
public final class AppUpdateResultParcel implements Parcelable {
    private final int code;
    private final String reason;
    private final String dataJson;

    public AppUpdateResultParcel(int code, String reason, String dataJson) {
        this.code = code;
        this.reason = reason;
        this.dataJson = dataJson;
    }

    public int getCode() {
        return code;
    }

    public String getReason() {
        return reason;
    }

    public String getDataJson() {
        return dataJson;
    }

    private AppUpdateResultParcel(Parcel parcel) {
        code = parcel.readInt();
        reason = parcel.readString();
        dataJson = parcel.readString();
    }

    @Override
    public void writeToParcel(Parcel parcel, int flags) {
        parcel.writeInt(code);
        parcel.writeString(reason);
        parcel.writeString(dataJson);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<AppUpdateResultParcel> CREATOR = new Creator<AppUpdateResultParcel>() {
        @Override
        public AppUpdateResultParcel createFromParcel(Parcel source) {
            return new AppUpdateResultParcel(source);
        }

        @Override
        public AppUpdateResultParcel[] newArray(int size) {
            return new AppUpdateResultParcel[size];
        }
    };
}

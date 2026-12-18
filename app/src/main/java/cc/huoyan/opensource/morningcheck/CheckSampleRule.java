package cc.huoyan.opensource.morningcheck;

import android.content.SharedPreferences;

/** 本机晨检的连续有效采样次数，手背和手心分别应用同一个手部设置。 */
enum CheckSampleRule {
    FACE("check_face_samples"),
    HEAD("check_head_samples"),
    HAND("check_hand_samples");

    static final int MIN_COUNT = 1;
    static final int MAX_COUNT = 10;
    private static final int DEFAULT_COUNT = 3;
    private final String key;

    CheckSampleRule(String key) {
        this.key = key;
    }

    int read(SharedPreferences prefs) {
        try {
            int count = prefs.getInt(key, DEFAULT_COUNT);
            return count >= MIN_COUNT && count <= MAX_COUNT ? count : DEFAULT_COUNT;
        } catch (ClassCastException invalid) {
            return DEFAULT_COUNT;
        }
    }

    void save(SharedPreferences prefs, int count) {
        if (count < MIN_COUNT || count > MAX_COUNT)
            throw new IllegalArgumentException("晨检采样次数超出范围");
        prefs.edit().putInt(key, count).apply();
    }
}

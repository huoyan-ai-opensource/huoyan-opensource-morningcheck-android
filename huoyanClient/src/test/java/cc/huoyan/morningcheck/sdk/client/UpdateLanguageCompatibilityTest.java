package cc.huoyan.morningcheck.sdk.client;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * 旧 SDK 的中文路径继续可用，英文不能静默显示中文或冒充已经翻译。
 */
public class UpdateLanguageCompatibilityTest {
    @Test
    public void languagesArePerConfigAndParticipateInConnectionIdentity() {
        SdkConfig chinese = SdkConfig.automatic(SdkConfig.DEFAULT_WS_ENDPOINT);
        SdkConfig english = chinese.withLanguage("en");
        assertEquals("zh", chinese.getLanguage());
        assertEquals("en", english.getLanguage());
        assertNotEquals(chinese, english);
        assertEquals(chinese, english.withLanguage("zh"));
        assertEquals(chinese.hashCode(), english.withLanguage("zh").hashCode());
        for (String invalid : new String[]{null, "", "EN", "fr", " en "})
            assertThrows(IllegalArgumentException.class, () -> chinese.withLanguage(invalid));
    }

    @Test
    public void unsupportedLanguageIsOnlyOptionalForLegacyChinese() {
        assertEquals(0, AidlUpdateCalls.unsupportedLanguage("zh").getCode());
        UnsupportedOperationException error = assertThrows(UnsupportedOperationException.class,
                () -> AidlUpdateCalls.unsupportedLanguage("en"));
        assertTrue(error.getMessage().contains("upgrade the SDK"));
        assertEquals(25, AidlUpdateCalls.QUERY);
        assertEquals(26, AidlUpdateCalls.LOCALIZED_QUERY);
        assertEquals(27, AidlUpdateCalls.CONFIGURE_LANGUAGE);
    }
}

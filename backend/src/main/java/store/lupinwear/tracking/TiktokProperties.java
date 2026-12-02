package store.lupinwear.tracking;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * TikTok Events API. The access token comes from the environment only (TikTok Ads Manager, Tools,
 * Events, the web Pixel, Settings, Events API, Generate access token). testEventCode sends events to
 * the Pixel's "Test events" tab.
 */
@ConfigurationProperties("lupin.tiktok")
public record TiktokProperties(String eventsToken, String testEventCode, String apiBase) {

    public TiktokProperties {
        apiBase = apiBase == null || apiBase.isBlank() ? "https://business-api.tiktok.com/open_api/v1.3" : apiBase.replaceAll("/+$", "");
    }

    public boolean configured() {
        return eventsToken != null && !eventsToken.isBlank();
    }

    /** Never print the token. */
    @Override
    public String toString() {
        return "TiktokProperties[configured=" + configured() + "]";
    }
}

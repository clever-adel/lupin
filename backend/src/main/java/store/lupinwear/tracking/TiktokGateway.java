package store.lupinwear.tracking;

import java.util.Map;

/** Sends server events to TikTok. Swapped for a fake in tests. */
public interface TiktokGateway {

    boolean configured();

    /** POSTs one batch of events for this Pixel. Returns true when TikTok accepted it. Never throws. */
    boolean send(String pixelId, Map<String, Object> payload);
}

package store.lupinwear.tracking;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class HttpTiktokGateway implements TiktokGateway {

    private static final Logger log = LoggerFactory.getLogger(HttpTiktokGateway.class);

    private final TiktokProperties props;
    private final RestClient http;

    public HttpTiktokGateway(TiktokProperties props) {
        this.props = props;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public boolean configured() {
        return props.configured();
    }

    @Override
    public boolean send(String pixelId, Map<String, Object> payload) {
        if (!configured() || pixelId == null || !pixelId.matches("[A-Z0-9]{15,30}")) {
            return false;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("event_source", "web");
        body.put("event_source_id", pixelId);
        if (props.testEventCode() != null && !props.testEventCode().isBlank()) {
            body.put("test_event_code", props.testEventCode().trim());
        }
        body.putAll(payload);
        String token = props.eventsToken().trim();
        try {
            // The token goes in a header, never the address, so it cannot end up in an access log.
            Map<?, ?> answer = http.post().uri(props.apiBase() + "/event/track/").header("Access-Token", token)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(Map.class);
            // TikTok answers 200 even for refused events; "code" 0 means accepted.
            Object code = answer == null ? null : answer.get("code");
            if (code instanceof Number n && n.intValue() == 0) {
                return true;
            }
            log.warn("TikTok Events API refused the event: code {} {}", code,
                    answer == null ? "" : String.valueOf(answer.get("message")).replace(token, "***"));
            return false;
        } catch (HttpStatusCodeException e) {
            log.warn("TikTok Events API answered {}: {}", e.getStatusCode().value(),
                    e.getResponseBodyAsString().replace(token, "***"));
            return false;
        } catch (RestClientException e) {
            log.warn("TikTok Events API failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }
}

package dev.yabm.cloud;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Production transport backed by the JDK HttpClient.
 */
public class JdkGraphTransport implements GraphTransport {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public GraphResponse post(String url, String body, Map<String, String> headers) {
        return send("POST", url,
                body == null ? null : body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                headers);
    }

    @Override
    public GraphResponse put(String url, byte[] body, Map<String, String> headers) {
        return send("PUT", url, body, headers);
    }

    @Override
    public GraphResponse get(String url, Map<String, String> headers) {
        return send("GET", url, null, headers);
    }

    @Override
    public GraphResponse delete(String url, Map<String, String> headers) {
        return send("DELETE", url, null, headers);
    }

    private GraphResponse send(String method, String url, byte[] body, Map<String, String> headers) {
        try {
            HttpRequest.BodyPublisher publisher = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body);
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(5))
                    .method(method, publisher);
            headers.forEach(b::header);
            HttpResponse<String> res = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new GraphResponse(res.statusCode(), res.body());
        } catch (Exception e) {
            throw new RuntimeException("HTTP " + method + " " + url + " failed: " + e.getMessage(), e);
        }
    }
}

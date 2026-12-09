package dev.yabm.cloud;

import java.util.Map;

/**
 * HTTP seam over Microsoft Graph / login endpoints. Implementations never
 * throw for HTTP status codes; they return them in {@link GraphResponse}.
 */
public interface GraphTransport {

    GraphResponse post(String url, String body, Map<String, String> headers);

    GraphResponse put(String url, String body, Map<String, String> headers);

    GraphResponse get(String url, Map<String, String> headers);

    GraphResponse delete(String url, Map<String, String> headers);
}

package dev.yabm.cloud;

import java.util.Map;

/**
 * Minimal HTTP seam over Microsoft Graph, kept injectable so upload/OAuth
 * logic is unit-testable without network access.
 */
public interface GraphTransport {

    GraphResponse post(String url, String body, Map<String, String> headers);

    /** PUT with a raw body (used by resumable upload-session chunks). */
    GraphResponse put(String url, byte[] body, Map<String, String> headers);

    GraphResponse get(String url, Map<String, String> headers);

    GraphResponse delete(String url, Map<String, String> headers);
}

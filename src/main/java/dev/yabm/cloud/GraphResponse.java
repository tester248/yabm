package dev.yabm.cloud;

/**
 * Minimal HTTP response carried by {@link GraphTransport}.
 */
public record GraphResponse(int statusCode, String body) {

    public boolean ok() {
        return statusCode >= 200 && statusCode < 300;
    }
}

package dev.observatory.map;

/**
 * The seed explorer's read routes, served by {@link MapHttp} after it has checked the caller's key. An implementation
 * answers from caches and queues any worldgen work; it must not compute a prediction on the calling thread.
 */
public interface SeedExplorerRoutes {
    enum Route { SUMMARY, BIOMES, STRUCTURES, SLIME, DRIFT }

    /**
     * Answers one request. {@code manager} is true when the caller used the management key, which alone may see the
     * seed number itself.
     */
    Reply serve(Route route, String query, boolean manager);

    /** A JSON payload, a {@code 202} while the answer is being prepared, or a text error. */
    record Reply(int status, HttpPayload payload, String text, int retryAfter) {
        public static Reply json(HttpPayload payload) { return new Reply(200, payload, null, 0); }

        public static Reply preparing() { return new Reply(202, null, "Preparing seed explorer data", 1); }

        public static Reply error(int status, String text) { return new Reply(status, null, text, 0); }
    }
}

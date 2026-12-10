package dev.observatory.map;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * An immutable table of loopback routes. Each route declares its method, the credential scope that may call it,
 * the lane it runs on, which raw query strings it accepts, and its handler.
 *
 * <p>The dispatcher in {@link MapHttp} enforces the scope before a handler runs, so a handler cannot forget to
 * authorize. A query the route does not accept is answered as an unknown resource before any credential check.
 */
final class HttpRoutes {
    static final Predicate<String> NO_QUERY = Objects::isNull;
    static final Predicate<String> ANY_QUERY = query -> true;

    /** Who may call a route. */
    enum Scope {
        /** Static frontend assets. They carry no world data. */
        PUBLIC,
        /** The browser map key. */
        MAP,
        /** The browser map key or the optional telemetry integration token. */
        TELEMETRY,
        /** The private management key. */
        MANAGE,
        /**
         * Seed explorer data. The management key always; the map key too when the server shares the seed explorer
         * with viewers. Seed-derived positions can reveal the seed, so viewers are excluded by default.
         */
        SEED
    }

    /** Where a route's handler runs. Cheap routes stay isolated from builds that read disk or resources. */
    enum Lane {
        /** Precomputed bytes. Runs on the dispatching thread. */
        INLINE,
        /** Published snapshots that are cheap to serve: markers, live parts, telemetry, diagnostics. */
        LIVE,
        /** Disk reads, resource lookups and large encodings. */
        HEAVY
    }

    @FunctionalInterface
    interface Handler {
        void handle(HttpExchange exchange, Request request) throws IOException;
    }

    /**
     * The matched raw path, raw query, and any path parameters captured by a pattern route. {@code manager} is set by
     * the dispatcher when the caller presented the management key.
     */
    record Request(String path, String query, List<String> parameters, boolean manager) {
        Request(String path, String query, List<String> parameters) { this(path, query, parameters, false); }

        String parameter(int index) { return parameters.get(index); }

        Request asManager(boolean manager) { return new Request(path, query, parameters, manager); }
    }

    record Route(String method, Scope scope, Lane lane, Predicate<String> query, Handler handler) {
        Route {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(lane, "lane");
            Objects.requireNonNull(query, "query");
            Objects.requireNonNull(handler, "handler");
        }

        boolean accepts(String rawQuery) { return query.test(rawQuery); }
    }

    record Match(Route route, Request request) {}

    private final Map<String, Route> exact;
    private final List<PatternRoute> patterns;

    private HttpRoutes(Map<String, Route> exact, List<PatternRoute> patterns) {
        this.exact = Map.copyOf(exact);
        this.patterns = List.copyOf(patterns);
    }

    static Builder builder() { return new Builder(); }

    /** Finds the route for a raw path. Exact paths win over patterns, and patterns match in registration order. */
    Match match(String path, String query) {
        var route = exact.get(path);
        if (route != null) return new Match(route, new Request(path, query, List.of()));
        for (var candidate : patterns) {
            var matcher = candidate.pattern().matcher(path);
            if (!matcher.matches()) continue;
            var parameters = new ArrayList<String>(matcher.groupCount());
            for (int group = 1; group <= matcher.groupCount(); group++) parameters.add(matcher.group(group));
            return new Match(candidate.route(), new Request(path, query, List.copyOf(parameters)));
        }
        return null;
    }

    private record PatternRoute(Pattern pattern, Route route) {}

    static final class Builder {
        private final Map<String, Route> exact = new HashMap<>();
        private final List<PatternRoute> patterns = new ArrayList<>();

        Builder get(String path, Scope scope, Lane lane, Predicate<String> query, Handler handler) {
            return exact(path, new Route("GET", scope, lane, query, handler));
        }

        Builder get(Pattern path, Scope scope, Lane lane, Predicate<String> query, Handler handler) {
            patterns.add(new PatternRoute(path, new Route("GET", scope, lane, query, handler)));
            return this;
        }

        Builder post(Pattern path, Scope scope, Lane lane, Predicate<String> query, Handler handler) {
            patterns.add(new PatternRoute(path, new Route("POST", scope, lane, query, handler)));
            return this;
        }

        private Builder exact(String path, Route route) {
            if (exact.putIfAbsent(path, route) != null) throw new IllegalStateException("Duplicate route " + path);
            return this;
        }

        HttpRoutes build() { return new HttpRoutes(exact, patterns); }
    }
}

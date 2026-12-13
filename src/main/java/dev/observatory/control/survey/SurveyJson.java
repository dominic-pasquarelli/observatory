package dev.observatory.control.survey;

import static dev.observatory.control.ShipControlJson.integer;
import static dev.observatory.control.ShipControlJson.optionalInteger;
import static dev.observatory.navigation.NavigationJson.number;
import static dev.observatory.navigation.NavigationJson.requireKeys;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.observatory.api.AreaSurveys;
import dev.observatory.control.ShipControlJson;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * The JSON form of survey requests and states. A request accepts exactly the documented keys, and its area corners
 * are whole numbers with the minimum corner first. Responses carry {@code schemaVersion} first.
 */
public final class SurveyJson {
    private static final Set<String> REQUEST_REQUIRED = Set.of("area", "altitude");
    private static final Set<String> REQUEST_OPTIONAL = Set.of("laneSpacing");
    private static final Set<String> AREA = Set.of("minX", "minZ", "maxX", "maxZ");

    private SurveyJson() {}

    /** {@code {"area": {"minX", "minZ", "maxX", "maxZ"}, "altitude", "laneSpacing"?}} */
    public static AreaSurveys.Request decodeRequest(JsonObject body) {
        requireKeys(body, REQUEST_REQUIRED, REQUEST_OPTIONAL);
        JsonElement area = body.get("area");
        if (area == null || !area.isJsonObject()) throw new IllegalArgumentException("area must be an object");
        var corners = area.getAsJsonObject();
        requireKeys(corners, AREA, Set.of());
        return new AreaSurveys.Request(new AreaSurveys.Area(integer(corners, "minX"), integer(corners, "minZ"),
                integer(corners, "maxX"), integer(corners, "maxZ")), number(body, "altitude"),
                optionalInteger(body, "laneSpacing"));
    }

    /** A response with the survey, absent when null, and the suggestion, absent when null. */
    public static byte[] encode(AreaSurveys.Survey survey, AreaSurveys.Suggestion suggestion) {
        var entity = new JsonObject();
        entity.addProperty("schemaVersion", AreaSurveys.SCHEMA_VERSION);
        if (survey != null) entity.add("survey", ShipControlJson.GSON.toJsonTree(survey));
        if (suggestion != null) entity.add("suggestion", ShipControlJson.GSON.toJsonTree(suggestion));
        return ShipControlJson.GSON.toJson(entity).getBytes(StandardCharsets.UTF_8);
    }
}

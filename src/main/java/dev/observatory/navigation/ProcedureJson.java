package dev.observatory.navigation;

import static dev.observatory.navigation.NavigationJson.decodeLeg;
import static dev.observatory.navigation.NavigationJson.integer;
import static dev.observatory.navigation.NavigationJson.object;
import static dev.observatory.navigation.NavigationJson.optionalNumber;
import static dev.observatory.navigation.NavigationJson.optionalString;
import static dev.observatory.navigation.NavigationJson.requireKeys;
import static dev.observatory.navigation.NavigationJson.string;
import static dev.observatory.navigation.NavigationJson.withoutIdentity;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.api.ProcedureNavigation.Airfield;
import dev.observatory.api.ProcedureNavigation.AirfieldDefinition;
import dev.observatory.api.ProcedureNavigation.ProcedureDefinition;
import dev.observatory.api.ProcedureNavigation.ProcedurePoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The JSON form of airfields and procedures, shared by the save files and the HTTP API. It follows the
 * {@link NavigationJson} rules: exact keys, no coercion, and {@code null} for an absent optional value.
 */
public final class ProcedureJson {
    private static final Set<String> AIRFIELD_REQUIRED = Set.of("name", "dimension", "landingZoneIds");
    private static final Set<String> AIRFIELD_OPTIONAL = Set.of("ident");
    private static final Set<String> PROCEDURE_REQUIRED = Set.of("name", "kind", "airfieldId", "dimension", "points");
    private static final Set<String> PROCEDURE_OPTIONAL = Set.of("zoneId");
    private static final Set<String> POINT_REQUIRED = Set.of("fixId");
    private static final Set<String> POINT_OPTIONAL = Set.of("leg", "minAltitude", "maxAltitude", "maxSpeed");

    private ProcedureJson() {}

    public static AirfieldDefinition decodeAirfieldDefinition(JsonObject value) {
        requireKeys(value, AIRFIELD_REQUIRED, AIRFIELD_OPTIONAL);
        JsonElement zones = value.get("landingZoneIds");
        if (!zones.isJsonArray() || zones.getAsJsonArray().size() > ProcedureNavigation.MAX_AIRFIELD_ZONES) {
            throw new IllegalArgumentException("Expected at most " + ProcedureNavigation.MAX_AIRFIELD_ZONES
                    + " landing zone IDs");
        }
        var ids = new ArrayList<String>(zones.getAsJsonArray().size());
        for (JsonElement zone : zones.getAsJsonArray()) {
            if (!zone.isJsonPrimitive() || !zone.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Landing zone IDs must be strings");
            }
            ids.add(zone.getAsString());
        }
        return new AirfieldDefinition(string(value, "name"), optionalString(value, "ident"), string(value, "dimension"),
                ids);
    }

    public static Airfield decodeAirfield(JsonObject saved) {
        return Airfield.of(string(saved, "id"), integer(saved, "revision"), decodeAirfieldDefinition(withoutIdentity(saved)));
    }

    public static ProcedureDefinition decodeProcedureDefinition(JsonObject value) {
        requireKeys(value, PROCEDURE_REQUIRED, PROCEDURE_OPTIONAL);
        JsonElement encoded = value.get("points");
        if (!encoded.isJsonArray() || encoded.getAsJsonArray().size() > ProcedureNavigation.MAX_STAR_POINTS) {
            throw new IllegalArgumentException("Expected at most " + ProcedureNavigation.MAX_STAR_POINTS + " points");
        }
        var points = new ArrayList<ProcedurePoint>(encoded.getAsJsonArray().size());
        for (JsonElement point : encoded.getAsJsonArray()) points.add(decodePoint(object(point, "point")));
        return new ProcedureDefinition(string(value, "name"), string(value, "kind"), string(value, "airfieldId"),
                string(value, "dimension"), optionalString(value, "zoneId"), points);
    }

    public static ProcedurePoint decodePoint(JsonObject value) {
        requireKeys(value, POINT_REQUIRED, POINT_OPTIONAL);
        return new ProcedurePoint(string(value, "fixId"), decodeLeg(value.get("leg")),
                optionalNumber(value, "minAltitude"), optionalNumber(value, "maxAltitude"),
                optionalNumber(value, "maxSpeed"));
    }

    static SavedProcedure decodeProcedure(JsonObject saved) {
        return SavedProcedure.of(string(saved, "id"), integer(saved, "revision"),
                decodeProcedureDefinition(withoutIdentity(saved)));
    }

    /**
     * One saved revision of a SID or STAR, as authored. Fix positions, feeds and nominal altitudes are resolved when
     * it is read, so the file holds only references.
     */
    record SavedProcedure(String id, String name, String kind, String airfieldId, String dimension, long revision,
            String zoneId, List<ProcedurePoint> points) {
        SavedProcedure {
            var valid = new ProcedureDefinition(name, kind, airfieldId, dimension, zoneId, points);
            ApproachNavigation.requireItemId(id);
            if (revision < 1 || revision > ApproachNavigation.MAX_REVISION) {
                throw new IllegalArgumentException("Invalid procedure revision");
            }
            name = valid.name();
            points = valid.points();
        }

        static SavedProcedure of(String id, long revision, ProcedureDefinition procedure) {
            return new SavedProcedure(id, procedure.name(), procedure.kind(), procedure.airfieldId(),
                    procedure.dimension(), revision, procedure.zoneId(), procedure.points());
        }

        ProcedureDefinition definition() {
            return new ProcedureDefinition(name, kind, airfieldId, dimension, zoneId, points);
        }

        boolean isSid() { return ProcedureNavigation.SID.equals(kind); }

        boolean uses(String fixId) { return points.stream().anyMatch(point -> point.fixId().equals(fixId)); }
    }
}

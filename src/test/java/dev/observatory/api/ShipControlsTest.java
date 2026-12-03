package dev.observatory.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.observatory.api.ShipControls.ApproachStart;
import dev.observatory.api.ShipControls.Button;
import dev.observatory.api.ShipControls.CommandRequest;
import dev.observatory.api.ShipControls.Conflict;
import dev.observatory.api.ShipControls.Control;
import dev.observatory.api.ShipControls.Manifest;
import dev.observatory.api.ShipControls.Option;
import dev.observatory.api.ShipControls.Point;
import dev.observatory.api.ShipControls.Range;
import dev.observatory.api.ShipControls.Reason;
import dev.observatory.api.ShipControls.Select;
import dev.observatory.api.ShipControls.Toggle;
import dev.observatory.api.ShipControls.Value;
import dev.observatory.api.ShipControls.Winch;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class ShipControlsTest {
    private static final List<Option> MODES = List.of(new Option("cruise", "Cruise"), new Option("dock", "Dock"));
    private static final Manifest SHIP = new Manifest("Bridge computer", ShipControls.FLIGHT_INTENTS,
            List.of(new Toggle("generator", "Generator", false),
                    new Button("horn", "Horn"),
                    new Range("lift", "Lift", -15, 15, 0.5, "level", 0),
                    new Select("mode", "Mode", MODES, "cruise"),
                    new Winch("cargo", "Cargo winch", 0, 32, "blocks", 4, ShipControls.STOPPED)));

    @Test
    void manifestsEnforceTheirLimits() {
        String astral = "🚀";
        assertDoesNotThrow(() -> new Manifest(astral.repeat(48), 5, List.of(), List.of()));
        assertEquals(120, new Manifest("Bridge", 120, List.of(), List.of()).ttlSeconds());
        assertEquals(ShipControls.DEFAULT_TTL_SECONDS, new Manifest("Bridge", List.of(), List.of()).ttlSeconds());
        assertEquals("Bridge", new Manifest("  Bridge ", List.of(), List.of()).label());
        invalid(() -> new Manifest(astral.repeat(49), 30, List.of(), List.of()));
        invalid(() -> new Manifest(" ", 30, List.of(), List.of()));
        invalid(() -> new Manifest("Bridge\ncomputer", 30, List.of(), List.of()));
        invalid(() -> new Manifest("Bridge ‮retupmoc", 30, List.of(), List.of()));
        invalid(() -> new Manifest("Bridge", 4, List.of(), List.of()));
        invalid(() -> new Manifest("Bridge", 121, List.of(), List.of()));
        invalid(() -> new Manifest("Bridge", List.of("flight.barrel_roll"), List.of()));
        invalid(() -> new Manifest("Bridge", List.of(ShipControls.FLIGHT_HOLD, ShipControls.FLIGHT_HOLD), List.of()));

        var controls = new ArrayList<Control>();
        for (int index = 0; index < ShipControls.MAX_CONTROLS; index++) controls.add(new Button("b" + index, "Button"));
        assertDoesNotThrow(() -> new Manifest("Bridge", List.of(), controls));
        controls.add(new Button("extra", "Button"));
        invalid(() -> new Manifest("Bridge", List.of(), controls));
        invalid(() -> new Manifest("Bridge", List.of(), List.of(new Button("horn", "Horn"), new Toggle("horn", "Horn", true))));
    }

    @Test
    void controlDeclarationsUseMarkerIdsAndBoundTheirValues() {
        for (String id : new String[]{"Generator", "flight.vertical", "-lead", "a".repeat(65), "", "gen erator"}) {
            invalid(() -> new Button(id, "Button"));
        }
        assertDoesNotThrow(() -> new Button("a".repeat(64), "Button"));
        assertDoesNotThrow(() -> new Button("0_generator-2", "Button"));
        invalid(() -> new Button("horn", "a".repeat(49)));
        invalid(() -> new Button("horn", "Horn", "g".repeat(49), false, null));
        invalid(() -> new Button("horn", "Horn", null, false, "d".repeat(161)));
        assertDoesNotThrow(() -> new Button("horn", "Horn", "Signals", true, "d".repeat(160)));

        invalid(() -> new Range("lift", "Lift", 5, 5, null, null, 5));
        invalid(() -> new Range("lift", "Lift", 0, Double.POSITIVE_INFINITY, null, null, 0));
        invalid(() -> new Range("lift", "Lift", 0, 15, 0.0, null, 0));
        invalid(() -> new Range("lift", "Lift", 0, 15, 16.0, null, 0));
        invalid(() -> new Range("lift", "Lift", 0, 15, null, null, 15.5));
        invalid(() -> new Range("lift", "Lift", 0, 15, null, "u".repeat(17), 0));
        assertDoesNotThrow(() -> new Range("lift", "Lift", 0, 15, 15.0, "u".repeat(16), 7.3));

        invalid(() -> new Select("mode", "Mode", MODES.subList(0, 1), "cruise"));
        var many = new ArrayList<Option>();
        for (int index = 0; index < 17; index++) many.add(new Option("o" + index, "Option"));
        invalid(() -> new Select("mode", "Mode", many, "o0"));
        assertDoesNotThrow(() -> new Select("mode", "Mode", many.subList(0, 16), "o15"));
        invalid(() -> new Select("mode", "Mode", List.of(new Option("dock", "A"), new Option("dock", "B")), "dock"));
        invalid(() -> new Select("mode", "Mode", MODES, "orbit"));
        invalid(() -> new Option("Cruise", "Cruise"));

        invalid(() -> new Winch("cargo", "Cargo", 0, 32, null, 33, null));
        invalid(() -> new Winch("cargo", "Cargo", 0, 32, null, 4, "spinning"));
        for (String motion : new String[]{ShipControls.EXTENDING, ShipControls.RETRACTING, ShipControls.STOPPED, null}) {
            assertDoesNotThrow(() -> new Winch("cargo", "Cargo", 0, 32, null, 4, motion));
        }
    }

    @Test
    void commandsMatchTheirControlType() {
        accepts("generator", ShipControls.SET, Value.of(true));
        rejects("generator", ShipControls.SET, Value.of(1));
        rejects("generator", ShipControls.SET, null);
        rejects("generator", ShipControls.PRESS, null);

        accepts("horn", ShipControls.PRESS, null);
        rejects("horn", ShipControls.PRESS, Value.of(true));
        rejects("horn", ShipControls.SET, Value.of(true));

        accepts("lift", ShipControls.SET, Value.of(-15));
        accepts("lift", ShipControls.SET, Value.of(14.5));
        accepts("lift", ShipControls.SET, Value.of(15));
        rejects("lift", ShipControls.SET, Value.of(15.5));
        rejects("lift", ShipControls.SET, Value.of(0.25));
        rejects("lift", ShipControls.SET, Value.of("3"));

        accepts("mode", ShipControls.SET, Value.of("dock"));
        rejects("mode", ShipControls.SET, Value.of("Dock"));
        rejects("mode", ShipControls.SET, Value.of(1));

        for (String motion : new String[]{ShipControls.EXTEND, ShipControls.RETRACT, ShipControls.STOP}) {
            accepts("cargo", motion, null);
            rejects("cargo", motion, Value.of(1));
        }
        accepts("cargo", ShipControls.SET, Value.of(0));
        accepts("cargo", ShipControls.SET, Value.of(32));
        rejects("cargo", ShipControls.SET, Value.of(-0.1));
        rejects("cargo", ShipControls.SET, null);
        rejects("cargo", ShipControls.PRESS, null);

        assertEquals(Reason.UNDECLARED_CONTROL, conflict("anchor", ShipControls.PRESS, null));
        rejects("Anchor", ShipControls.PRESS, null);
    }

    @Test
    void flightIntentsHaveFixedForms() {
        accepts(ShipControls.FLIGHT_VERTICAL, ShipControls.SET, Value.of(-64));
        accepts(ShipControls.FLIGHT_VERTICAL, ShipControls.SET, Value.of(0));
        accepts(ShipControls.FLIGHT_VERTICAL, ShipControls.SET, Value.of(64));
        rejects(ShipControls.FLIGHT_VERTICAL, ShipControls.SET, Value.of(64.01));
        rejects(ShipControls.FLIGHT_VERTICAL, ShipControls.PRESS, null);

        accepts(ShipControls.FLIGHT_ALTITUDE, ShipControls.SET, Value.of(-64));
        accepts(ShipControls.FLIGHT_ALTITUDE, ShipControls.SET, Value.of(30_000_000));
        rejects(ShipControls.FLIGHT_ALTITUDE, ShipControls.SET, Value.of(30_000_001));

        accepts(ShipControls.FLIGHT_HEADING, ShipControls.SET, Value.of(0));
        accepts(ShipControls.FLIGHT_HEADING, ShipControls.SET, Value.of(359.99));
        rejects(ShipControls.FLIGHT_HEADING, ShipControls.SET, Value.of(360));
        rejects(ShipControls.FLIGHT_HEADING, ShipControls.SET, Value.of(-0.5));

        accepts(ShipControls.FLIGHT_SPEED, ShipControls.SET, Value.of(0));
        accepts(ShipControls.FLIGHT_SPEED, ShipControls.SET, Value.of(1_024));
        rejects(ShipControls.FLIGHT_SPEED, ShipControls.SET, Value.of(-1));
        rejects(ShipControls.FLIGHT_SPEED, ShipControls.SET, Value.of(1_024.5));

        for (String press : new String[]{ShipControls.FLIGHT_HOLD, ShipControls.FLIGHT_STOP}) {
            accepts(press, ShipControls.PRESS, null);
            rejects(press, ShipControls.PRESS, Value.of(0));
            rejects(press, ShipControls.SET, null);
        }

        accepts(ShipControls.FLIGHT_GOTO, ShipControls.SET, Value.of("north-dock"));
        accepts(ShipControls.FLIGHT_GOTO, ShipControls.SET, new Point(120, 96, -40));
        rejects(ShipControls.FLIGHT_GOTO, ShipControls.SET, Value.of("North Dock"));
        rejects(ShipControls.FLIGHT_GOTO, ShipControls.SET, Value.of(12));
        invalid(() -> new Point(0, 0, 30_000_001));

        accepts(ShipControls.FLIGHT_APPROACH, ShipControls.SET, new ApproachStart("Harbor", 31));
        rejects(ShipControls.FLIGHT_APPROACH, ShipControls.SET, Value.of("Harbor"));
        invalid(() -> new ApproachStart("Harbor", 32));
        invalid(() -> new ApproachStart("Harbor", -1));
        invalid(() -> new ApproachStart("draft", 0));

        accepts(ShipControls.FLIGHT_LAND, ShipControls.SET, Value.of("Roof_pad"));
        rejects(ShipControls.FLIGHT_LAND, ShipControls.SET, Value.of("roof pad"));
        rejects(ShipControls.FLIGHT_LAND, ShipControls.SET, new Point(0, 64, 0));

        rejects("flight.barrel_roll", ShipControls.PRESS, null);
        var hovering = new Manifest("Hover", List.of(ShipControls.FLIGHT_HOLD), List.of());
        assertEquals(Reason.UNSUPPORTED_INTENT, assertThrows(Conflict.class, () -> ShipControls.validate(hovering,
                request(ShipControls.FLIGHT_STOP, ShipControls.PRESS, null))).reason());
    }

    @Test
    void acknowledgementsReportOnlyControllerOutcomes() {
        for (String status : new String[]{ShipControls.ACCEPTED, ShipControls.REJECTED, ShipControls.COMPLETED,
                ShipControls.FAILED}) {
            assertDoesNotThrow(() -> new ShipControls.Acknowledgement(status, null));
        }
        for (String status : new String[]{ShipControls.QUEUED, ShipControls.EXPIRED, ShipControls.SUPERSEDED, "done"}) {
            invalid(() -> new ShipControls.Acknowledgement(status, null));
        }
        invalid(() -> new ShipControls.Acknowledgement(ShipControls.FAILED, "m".repeat(161)));
        invalid(() -> new ShipControls.Acknowledgement(ShipControls.FAILED, "Jammed\r\nretry"));
        assertEquals("Jammed", new ShipControls.Acknowledgement(ShipControls.FAILED, " Jammed ").message());
    }

    private static void accepts(String control, String action, Value value) {
        assertDoesNotThrow(() -> ShipControls.validate(SHIP, request(control, action, value)), control + " " + action);
    }

    private static void rejects(String control, String action, Value value) {
        assertThrows(IllegalArgumentException.class, () -> ShipControls.validate(SHIP, request(control, action, value)),
                control + " " + action + " " + value);
    }

    private static Reason conflict(String control, String action, Value value) {
        return assertThrows(Conflict.class, () -> ShipControls.validate(SHIP, request(control, action, value))).reason();
    }

    private static CommandRequest request(String control, String action, Value value) {
        return new CommandRequest(UUID.randomUUID(), control, action, value);
    }

    private static void invalid(Supplier<?> construction) {
        assertThrows(IllegalArgumentException.class, construction::get);
    }
}

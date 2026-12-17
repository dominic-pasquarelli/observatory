package dev.observatory.api;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Ship controls that an external controller declares, the standard flight intents, and the commands Observatory
 * relays to that controller. Observatory validates and queues commands. The controller carries them out by its own
 * means and reports the outcome. Observatory itself never changes blocks, entities or flight. The ship control
 * guide, {@code docs/SHIP_CONTROL.md}, holds the full contract.
 *
 * <p>Invalid records throw {@link IllegalArgumentException}. Requests that conflict with the relay's current state
 * throw {@link Conflict}, which names a {@link Reason}.
 */
public final class ShipControls {
    public static final int SCHEMA_VERSION = 1;
    public static final int MIN_TTL_SECONDS = 5;
    public static final int MAX_TTL_SECONDS = 120;
    public static final int DEFAULT_TTL_SECONDS = 30;
    public static final int MAX_CONTROLS = 64;
    public static final int MIN_OPTIONS = 2;
    public static final int MAX_OPTIONS = 16;
    public static final int MAX_LABEL = 48;
    public static final int MAX_DESCRIPTION = 160;
    public static final int MAX_UNIT = 16;
    public static final int MAX_MESSAGE = 160;
    /** Unfinished commands per craft: queued, or accepted and not yet completed or failed. */
    public static final int MAX_PENDING = 64;
    /** Most recent commands per craft kept with their statuses. */
    public static final int MAX_HISTORY = 32;
    /** A queued command that is not acknowledged within this time expires. */
    public static final long COMMAND_TIMEOUT_MILLIS = 10_000;
    public static final double MAX_VERTICAL_RATE = 64;
    public static final double MAX_SPEED = 1_024;
    public static final int MAX_READOUTS = 32;
    /** A pad stops unless its hold is renewed within this time. */
    public static final int MIN_HOLD_MILLIS = 500;
    public static final int MAX_HOLD_MILLIS = 5_000;
    public static final int DEFAULT_HOLD_MILLIS = 1_500;

    public static final String TOGGLE = "toggle";
    public static final String BUTTON = "button";
    public static final String RANGE = "range";
    public static final String SELECT = "select";
    public static final String WINCH = "winch";
    public static final String PAD = "pad";

    public static final String SET = "set";
    public static final String PRESS = "press";
    public static final String EXTEND = "extend";
    public static final String RETRACT = "retract";
    public static final String STOP = "stop";
    /** Drive a pad in one direction for as long as the sender keeps renewing the command. */
    public static final String HOLD = "hold";
    /** End a pad's hold. */
    public static final String RELEASE = "release";

    /** A pad that is not driving. */
    public static final String NEUTRAL = "neutral";
    /** The directions a pad may offer, in display order. */
    public static final List<String> PAD_DIRECTIONS = List.of("forward", "reverse", "left", "right", "forward-left",
            "forward-right", "reverse-left", "reverse-right", "up", "down");

    public static final String TONE_GOOD = "good";
    public static final String TONE_CAUTION = "caution";
    public static final String TONE_ALERT = "alert";

    public static final String EXTENDING = "extending";
    public static final String RETRACTING = "retracting";
    public static final String STOPPED = "stopped";

    /** Climb (+) or descend (−) rate in blocks per second. Zero holds the current altitude. */
    public static final String FLIGHT_VERTICAL = "flight.vertical";
    /** Target Y. */
    public static final String FLIGHT_ALTITUDE = "flight.altitude";
    /** Target compass heading, from 0° up to 360°. */
    public static final String FLIGHT_HEADING = "flight.heading";
    /** Target forward speed in blocks per second. */
    public static final String FLIGHT_SPEED = "flight.speed";
    public static final String FLIGHT_HOLD = "flight.hold";
    public static final String FLIGHT_STOP = "flight.stop";
    /** A saved waypoint's ID, or a {@link Point}. */
    public static final String FLIGHT_GOTO = "flight.goto";
    /** An {@link ApproachStart}. */
    public static final String FLIGHT_APPROACH = "flight.approach";
    /** A landing zone ID. */
    public static final String FLIGHT_LAND = "flight.land";
    /** The standard flight set, in display order. */
    public static final List<String> FLIGHT_INTENTS = List.of(FLIGHT_VERTICAL, FLIGHT_ALTITUDE, FLIGHT_HEADING,
            FLIGHT_SPEED, FLIGHT_HOLD, FLIGHT_STOP, FLIGHT_GOTO, FLIGHT_APPROACH, FLIGHT_LAND);

    public static final String QUEUED = "queued";
    public static final String ACCEPTED = "accepted";
    public static final String REJECTED = "rejected";
    public static final String COMPLETED = "completed";
    public static final String FAILED = "failed";
    public static final String EXPIRED = "expired";
    /** A newer {@code set} on the same control replaced this command before any controller fetched it. */
    public static final String SUPERSEDED = "superseded";

    /** A controller holds the craft and its manifest has not expired. */
    public static final String CONNECTED = "connected";
    /** The last controller's manifest expired or was released. */
    public static final String DISCONNECTED = "disconnected";
    /** No controller has published for the craft, or its state is no longer retained. */
    public static final String NONE = "none";

    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Set<String> ACKNOWLEDGEMENTS = Set.of(ACCEPTED, REJECTED, COMPLETED, FAILED);
    private static final Set<String> MOTIONS = Set.of(EXTENDING, RETRACTING, STOPPED);
    private static final Set<String> TONES = Set.of(TONE_GOOD, TONE_CAUTION, TONE_ALERT);
    private static final double STEP_TOLERANCE = 1e-6;

    private ShipControls() {}

    /** A declared control. Each type has its own record. {@link #type()} names it in JSON. */
    public sealed interface Control permits Toggle, Button, Range, Select, Winch, Pad {
        String id();
        String label();
        /** Optional section such as Power or Winches. */
        String group();
        /** The browser asks before sending a command. */
        boolean confirm();
        String description();
        String type();
        /** The actions a command may name. */
        List<String> actions();
    }

    /** An on/off control. {@code set} takes a boolean. */
    public record Toggle(String id, String label, String group, boolean confirm, String description, boolean value)
            implements Control {
        public Toggle {
            id = requireId(id, "Control ID");
            label = Labels.require(label, MAX_LABEL, "Control label");
            group = Labels.optional(group, MAX_LABEL, "Control group");
            description = Labels.optional(description, MAX_DESCRIPTION, "Control description");
        }

        public Toggle(String id, String label, boolean value) { this(id, label, null, false, null, value); }

        @Override public String type() { return TOGGLE; }
        @Override public List<String> actions() { return List.of(SET); }
    }

    /** A momentary control. {@code press} takes no value. */
    public record Button(String id, String label, String group, boolean confirm, String description) implements Control {
        public Button {
            id = requireId(id, "Control ID");
            label = Labels.require(label, MAX_LABEL, "Control label");
            group = Labels.optional(group, MAX_LABEL, "Control group");
            description = Labels.optional(description, MAX_DESCRIPTION, "Control description");
        }

        public Button(String id, String label) { this(id, label, null, false, null); }

        @Override public String type() { return BUTTON; }
        @Override public List<String> actions() { return List.of(PRESS); }
    }

    /**
     * A bounded number. {@code set} takes a number from {@code min} to {@code max}, aligned to {@code step} from
     * {@code min} when a step is declared. The reported value need not be aligned.
     */
    public record Range(String id, String label, String group, boolean confirm, String description, double min,
            double max, Double step, String unit, double value) implements Control {
        public Range {
            id = requireId(id, "Control ID");
            label = Labels.require(label, MAX_LABEL, "Control label");
            group = Labels.optional(group, MAX_LABEL, "Control group");
            description = Labels.optional(description, MAX_DESCRIPTION, "Control description");
            requireBounds(min, max);
            if (step != null && !(Double.isFinite(step) && step > 0 && step <= max - min)) {
                throw new IllegalArgumentException("Range step must be positive and at most max minus min");
            }
            unit = Labels.optional(unit, MAX_UNIT, "Control unit");
            requireWithin(value, min, max, "Range value");
        }

        public Range(String id, String label, double min, double max, Double step, String unit, double value) {
            this(id, label, null, false, null, min, max, step, unit, value);
        }

        @Override public String type() { return RANGE; }
        @Override public List<String> actions() { return List.of(SET); }
    }

    /** One choice of a {@link Select}. The value uses the control ID syntax. */
    public record Option(String value, String label) {
        public Option {
            value = requireId(value, "Option value");
            label = Labels.require(label, MAX_LABEL, "Option label");
        }
    }

    /** A choice among 2 to 16 options. {@code set} takes one option value. */
    public record Select(String id, String label, String group, boolean confirm, String description,
            List<Option> options, String value) implements Control {
        public Select {
            id = requireId(id, "Control ID");
            label = Labels.require(label, MAX_LABEL, "Control label");
            group = Labels.optional(group, MAX_LABEL, "Control group");
            description = Labels.optional(description, MAX_DESCRIPTION, "Control description");
            options = List.copyOf(Objects.requireNonNull(options, "options"));
            if (options.size() < MIN_OPTIONS || options.size() > MAX_OPTIONS) {
                throw new IllegalArgumentException("A select control needs 2 to 16 options");
            }
            var values = new HashSet<String>();
            for (var option : options) {
                if (!values.add(option.value())) throw new IllegalArgumentException("Option values must be distinct");
            }
            if (value == null || !values.contains(value)) throw new IllegalArgumentException("Select value must be one of its options");
        }

        public Select(String id, String label, List<Option> options, String value) {
            this(id, label, null, false, null, options, value);
        }

        public boolean offers(String candidate) {
            return options.stream().anyMatch(option -> option.value().equals(candidate));
        }

        @Override public String type() { return SELECT; }
        @Override public List<String> actions() { return List.of(SET); }
    }

    /**
     * A winch or other extending line. {@code value} is the reported length. {@code extend}, {@code retract} and
     * {@code stop} take no value, and {@code set} takes a length from {@code min} to {@code max}.
     */
    public record Winch(String id, String label, String group, boolean confirm, String description, double min,
            double max, String unit, double value, String motion) implements Control {
        public Winch {
            id = requireId(id, "Control ID");
            label = Labels.require(label, MAX_LABEL, "Control label");
            group = Labels.optional(group, MAX_LABEL, "Control group");
            description = Labels.optional(description, MAX_DESCRIPTION, "Control description");
            requireBounds(min, max);
            unit = Labels.optional(unit, MAX_UNIT, "Control unit");
            requireWithin(value, min, max, "Winch length");
            if (motion != null && !MOTIONS.contains(motion)) {
                throw new IllegalArgumentException("Winch motion must be extending, retracting or stopped");
            }
        }

        public Winch(String id, String label, double min, double max, String unit, double value, String motion) {
            this(id, label, null, false, null, min, max, unit, value, motion);
        }

        @Override public String type() { return WINCH; }
        @Override public List<String> actions() { return List.of(EXTEND, RETRACT, STOP, SET); }
    }

    /**
     * A direction pad for driving by hand. {@code hold} takes one of {@code directions} and lasts only while the
     * sender renews it: the relay ends a hold that is not renewed within {@code holdMillis}, and the controller must
     * then stop. {@code release} ends it at once. With {@code latch}, {@code set} takes a direction or
     * {@code neutral} and stays until changed. {@code value} is the reported direction, or {@code neutral}.
     */
    public record Pad(String id, String label, String group, boolean confirm, String description,
            List<String> directions, String value, int holdMillis, boolean latch) implements Control {
        public Pad {
            id = requireId(id, "Control ID");
            label = Labels.require(label, MAX_LABEL, "Control label");
            group = Labels.optional(group, MAX_LABEL, "Control group");
            description = Labels.optional(description, MAX_DESCRIPTION, "Control description");
            directions = List.copyOf(Objects.requireNonNull(directions, "directions"));
            if (directions.isEmpty() || !PAD_DIRECTIONS.containsAll(directions)
                    || Set.copyOf(directions).size() != directions.size()) {
                throw new IllegalArgumentException("Pad directions must be distinct and drawn from " + PAD_DIRECTIONS);
            }
            if (value == null || !NEUTRAL.equals(value) && !directions.contains(value)) {
                throw new IllegalArgumentException("Pad value must be neutral or one of its directions");
            }
            if (holdMillis < MIN_HOLD_MILLIS || holdMillis > MAX_HOLD_MILLIS) {
                throw new IllegalArgumentException("Pad holdMillis must be between 500 and 5000");
            }
        }

        public Pad(String id, String label, List<String> directions, String value) {
            this(id, label, null, false, null, directions, value, DEFAULT_HOLD_MILLIS, false);
        }

        @Override public String type() { return PAD; }
        @Override public List<String> actions() {
            return latch ? List.of(HOLD, RELEASE, SET) : List.of(HOLD, RELEASE);
        }
    }

    /**
     * A value the controller reports for display only, such as fuel or who has the helm. {@code value} is a
     * {@link Flag}, an {@link Amount} or a {@link Text} of at most 48 characters. {@code tone} is null, good, caution
     * or alert.
     */
    public record Readout(String id, String label, String group, Value value, String unit, String tone) {
        public Readout {
            id = requireId(id, "Readout ID");
            label = Labels.require(label, MAX_LABEL, "Readout label");
            group = Labels.optional(group, MAX_LABEL, "Readout group");
            if (!(value instanceof Flag || value instanceof Amount || value instanceof Text)) {
                throw new IllegalArgumentException("Readout value must be a boolean, number or string");
            }
            if (value instanceof Text text) Labels.require(text.value(), MAX_LABEL, "Readout value");
            unit = Labels.optional(unit, MAX_UNIT, "Readout unit");
            if (tone != null && !TONES.contains(tone)) {
                throw new IllegalArgumentException("Readout tone must be good, caution or alert");
            }
        }
    }

    /**
     * What a controller can operate on one craft. {@code flight} lists the supported standard intents. Publishing it
     * again renews the hold and updates the reported values.
     */
    public record Manifest(String label, int ttlSeconds, List<String> flight, List<Control> controls, String status,
            List<Readout> readouts, Map<String, String> unavailable) {
        public Manifest {
            label = Labels.require(label, MAX_LABEL, "Controller label");
            if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
                throw new IllegalArgumentException("Manifest TTL must be between 5 and 120 seconds");
            }
            flight = List.copyOf(Objects.requireNonNull(flight, "flight"));
            if (!FLIGHT_INTENTS.containsAll(flight)) throw new IllegalArgumentException("Unknown flight intent");
            if (Set.copyOf(flight).size() != flight.size()) throw new IllegalArgumentException("Flight intents must be distinct");
            controls = List.copyOf(Objects.requireNonNull(controls, "controls"));
            if (controls.size() > MAX_CONTROLS) throw new IllegalArgumentException("A manifest holds at most 64 controls");
            var ids = new HashSet<String>();
            for (var control : controls) {
                if (!ids.add(control.id())) throw new IllegalArgumentException("Control IDs must be distinct");
            }
            status = Labels.optional(status, MAX_MESSAGE, "Controller status");
            readouts = List.copyOf(Objects.requireNonNull(readouts, "readouts"));
            if (readouts.size() > MAX_READOUTS) throw new IllegalArgumentException("A manifest holds at most 32 readouts");
            var readoutIds = new HashSet<String>();
            for (var readout : readouts) {
                if (!readoutIds.add(readout.id())) throw new IllegalArgumentException("Readout IDs must be distinct");
            }
            var reasons = new LinkedHashMap<String, String>();
            for (var entry : Objects.requireNonNull(unavailable, "unavailable").entrySet()) {
                if (!ids.contains(entry.getKey()) && !flight.contains(entry.getKey())) {
                    throw new IllegalArgumentException("unavailable names a control or flight intent the manifest lacks");
                }
                reasons.put(entry.getKey(), Labels.require(entry.getValue(), MAX_MESSAGE, "Unavailable reason"));
            }
            unavailable = java.util.Collections.unmodifiableMap(reasons);
        }

        public Manifest(String label, int ttlSeconds, List<String> flight, List<Control> controls) {
            this(label, ttlSeconds, flight, controls, null, List.of(), Map.of());
        }

        public Manifest(String label, List<String> flight, List<Control> controls) {
            this(label, DEFAULT_TTL_SECONDS, flight, controls);
        }

        public Optional<Control> control(String id) {
            return controls.stream().filter(control -> control.id().equals(id)).findFirst();
        }

        public boolean supports(String intent) { return flight.contains(intent); }

        /** Why the controller will not take commands for this control or intent now, or null. */
        public String unavailableReason(String id) { return unavailable.get(id); }
    }

    /** A command value. The command's control determines which forms it accepts. */
    public sealed interface Value permits Flag, Amount, Text, Point, ApproachStart {
        static Value of(boolean value) { return new Flag(value); }
        static Value of(double value) { return new Amount(value); }
        static Value of(String value) { return new Text(value); }
    }

    /** A boolean, for a toggle. */
    public record Flag(boolean value) implements Value {}

    /** A finite number: a range or winch setting, or a rate, altitude, heading or speed. */
    public record Amount(double value) implements Value {
        public Amount {
            if (!Double.isFinite(value)) throw new IllegalArgumentException("Command values must be finite");
        }
    }

    /** An option value, a waypoint ID or a landing zone ID. */
    public record Text(String value) implements Value {
        public Text {
            if (value == null || value.isEmpty() || value.length() > 64) {
                throw new IllegalArgumentException("Command text must contain 1 to 64 characters");
            }
        }
    }

    /** Parent-world block coordinates for {@code flight.goto}. */
    public record Point(double x, double y, double z) implements Value {
        public Point {
            requireCoordinate(x, "Point x");
            requireCoordinate(y, "Point y");
            requireCoordinate(z, "Point z");
        }
    }

    /** A saved approach and its zero-based starting gate for {@code flight.approach}. */
    public record ApproachStart(String approach, int gate) implements Value {
        public ApproachStart {
            approach = ApproachNavigation.requireId(approach);
            if (gate < 0 || gate >= ApproachNavigation.MAX_GATES) {
                throw new IllegalArgumentException("Starting gate must be between 0 and 31");
            }
        }
    }

    /**
     * A command to queue. {@code requestId} is chosen by the sender and makes the request idempotent: repeating it
     * returns the original command while that command is retained.
     */
    public record CommandRequest(UUID requestId, String control, String action, Value value) {
        public CommandRequest {
            Objects.requireNonNull(requestId, "requestId");
            if (control == null || control.length() > 64) throw new IllegalArgumentException("Expected a control ID or flight intent");
            if (action == null || action.length() > 16) throw new IllegalArgumentException("Expected an action");
        }
    }

    /**
     * A relayed command and its latest status. Times are Unix epoch milliseconds. {@code expiresAt} is the
     * acknowledgement deadline of a queued command. {@code fetchedAt} is the first time the controller fetched it.
     */
    public record Command(UUID commandId, UUID airshipId, long sequence, UUID requestId, String controller,
            String control, String action, Value value, String status, String message, long issuedAt, long expiresAt,
            Long fetchedAt, Long acknowledgedAt) {
        public Command {
            Objects.requireNonNull(commandId, "commandId");
            Objects.requireNonNull(airshipId, "airshipId");
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(controller, "controller");
            Objects.requireNonNull(control, "control");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(status, "status");
        }

        /** Waiting for the controller to fetch or acknowledge it. */
        public boolean queued() { return QUEUED.equals(status); }

        /** Unfinished: queued, or accepted and awaiting its outcome. */
        public boolean pending() { return QUEUED.equals(status) || ACCEPTED.equals(status); }
    }

    /**
     * A controller's report on a command. {@code accepted} means the controller started it. {@code rejected},
     * {@code completed} and {@code failed} are final. The optional message is a single line of up to 160 characters.
     */
    public record Acknowledgement(String status, String message) {
        public Acknowledgement {
            if (status == null || !ACKNOWLEDGEMENTS.contains(status)) {
                throw new IllegalArgumentException("Acknowledgement status must be accepted, rejected, completed or failed");
            }
            message = Labels.optional(message, MAX_MESSAGE, "Acknowledgement message");
        }
    }

    /** The publishing controller's hold on a craft. {@code acquired} is true when this publish started the hold. */
    public record Hold(UUID airshipId, String controller, String label, boolean acquired, long acquiredAt,
            long publishedAt, long expiresAt, int ttlSeconds) {}

    /** The controller that holds, or last held, a craft. */
    public record Controller(String id, String label, long acquiredAt, long publishedAt, long expiresAt,
            int ttlSeconds) {}

    /** A standard flight intent, with the reason it is unavailable when it is disabled. */
    public record Intent(String id, List<String> actions, boolean enabled, String reason) {
        public Intent { actions = List.copyOf(actions); }
    }

    /**
     * A craft's relay state. {@code dimension} comes from the latest telemetry and is null when the craft is not
     * currently published. {@code controls} and {@code flight} are empty unless {@code state} is connected.
     * {@code history} holds up to 32 commands, oldest first. {@code canCommand} reports whether the caller is
     * authorized to send commands. Sending also needs a connected controller.
     */
    public record Status(UUID airshipId, String dimension, String state, Controller controller, List<String> flight,
            List<Intent> intents, List<Control> controls, int pendingCount, List<Command> history,
            boolean canCommand, String status, List<Readout> readouts, Map<String, String> unavailable) {
        public Status {
            flight = List.copyOf(flight);
            intents = List.copyOf(intents);
            controls = List.copyOf(controls);
            history = List.copyOf(history);
            readouts = List.copyOf(readouts);
            unavailable = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(unavailable));
        }

        public Status(UUID airshipId, String dimension, String state, Controller controller, List<String> flight,
                List<Intent> intents, List<Control> controls, int pendingCount, List<Command> history,
                boolean canCommand) {
            this(airshipId, dimension, state, controller, flight, intents, controls, pendingCount, history, canCommand,
                    null, List.of(), Map.of());
        }
    }

    /**
     * A pad hold that is still in force. The controller drives {@code control} in direction {@code value} only while
     * the hold is listed, and stops when it is no longer listed or the relay cannot be reached for
     * {@code remainingMillis}.
     */
    public record ActiveHold(UUID commandId, String control, String value, long remainingMillis) {}

    /**
     * Commands queued for the fetching controller with a sequence after {@code after}, oldest first. Pass
     * {@code cursor} as the next {@code after}.
     */
    public record Delivery(UUID airshipId, long after, long cursor, List<Command> commands, List<ActiveHold> holds) {
        public Delivery {
            commands = List.copyOf(commands);
            holds = List.copyOf(holds);
        }

        public Delivery(UUID airshipId, long after, long cursor, List<Command> commands) {
            this(airshipId, after, cursor, commands, List.of());
        }
    }

    /** Why the relay refused a request in its current state. */
    public enum Reason {
        HELD_BY_ANOTHER("Another controller holds this airship."),
        NO_CONTROLLER("No controller holds this airship."),
        UNDECLARED_CONTROL("The controller does not declare this control."),
        UNSUPPORTED_INTENT("The controller does not support this flight intent."),
        CONTROL_UNAVAILABLE("The controller is not taking this command now."),
        UNKNOWN_DIMENSION("The airship's dimension is unknown, so navigation references cannot be checked."),
        UNKNOWN_WAYPOINT("The waypoint does not exist in the airship's dimension."),
        UNKNOWN_APPROACH("The approach does not exist in the airship's dimension."),
        UNKNOWN_GATE("The approach has no such gate."),
        UNKNOWN_ZONE("The landing zone does not exist in the airship's dimension."),
        NAVIGATION_UNAVAILABLE("Navigation data is unavailable."),
        QUEUE_FULL("The command queue is full."),
        TOO_MANY_AIRSHIPS("The control relay is tracking too many airships."),
        REQUEST_REUSED("This requestId was used for a different command."),
        UNKNOWN_COMMAND("Command not found."),
        COMMAND_EXPIRED("The command expired before it was acknowledged."),
        COMMAND_SUPERSEDED("A newer command replaced this command."),
        COMMAND_FINISHED("The command already has a different status.");

        private final String message;

        Reason(String message) { this.message = message; }

        public String message() { return message; }
    }

    /** The relay's current state does not allow the request. */
    public static final class Conflict extends IllegalStateException {
        private final Reason reason;

        public Conflict(Reason reason) {
            super(reason.message());
            this.reason = reason;
        }

        public Reason reason() { return reason; }
    }

    /**
     * Checks a command against a manifest: the control or intent must be declared or supported, the action must
     * suit it, and the value must have the right form and lie within bounds. Navigation references are checked
     * separately against the craft's dimension.
     */
    public static void validate(Manifest manifest, CommandRequest request) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(request, "request");
        String id = request.control();
        if (id.startsWith("flight.")) {
            if (!FLIGHT_INTENTS.contains(id)) throw new IllegalArgumentException("Unknown flight intent");
            if (!manifest.supports(id)) throw new Conflict(Reason.UNSUPPORTED_INTENT);
            if (manifest.unavailableReason(id) != null) throw new Conflict(Reason.CONTROL_UNAVAILABLE);
            validateIntent(id, request.action(), request.value());
        } else {
            requireId(id, "Control ID");
            var control = manifest.control(id).orElseThrow(() -> new Conflict(Reason.UNDECLARED_CONTROL));
            // A release always passes, so a stop is never refused.
            if (manifest.unavailableReason(id) != null && !RELEASE.equals(request.action())) {
                throw new Conflict(Reason.CONTROL_UNAVAILABLE);
            }
            validateControl(control, request.action(), request.value());
        }
    }

    /** The actions an intent accepts. */
    public static List<String> intentActions(String intent) {
        return FLIGHT_HOLD.equals(intent) || FLIGHT_STOP.equals(intent) ? List.of(PRESS) : List.of(SET);
    }

    private static void validateIntent(String intent, String action, Value value) {
        requireAction(intentActions(intent), action);
        switch (intent) {
            case FLIGHT_VERTICAL -> requireAmount(value, -MAX_VERTICAL_RATE, MAX_VERTICAL_RATE, "Vertical rate");
            case FLIGHT_ALTITUDE -> requireAmount(value, -ApproachNavigation.WORLD_COORDINATE_LIMIT,
                    ApproachNavigation.WORLD_COORDINATE_LIMIT, "Target altitude");
            case FLIGHT_HEADING -> {
                double heading = requireAmount(value, 0, 360, "Target heading");
                if (heading == 360) throw new IllegalArgumentException("Target heading must be from 0 up to 360 degrees");
            }
            case FLIGHT_SPEED -> requireAmount(value, 0, MAX_SPEED, "Target speed");
            case FLIGHT_HOLD, FLIGHT_STOP -> requireNoValue(value);
            case FLIGHT_GOTO -> {
                if (value instanceof Text waypoint) requireId(waypoint.value(), "Waypoint ID");
                else if (!(value instanceof Point)) {
                    throw new IllegalArgumentException("Go to takes a waypoint ID or x, y and z");
                }
            }
            case FLIGHT_APPROACH -> {
                if (!(value instanceof ApproachStart)) throw new IllegalArgumentException("Approach takes an approach ID and gate");
            }
            case FLIGHT_LAND -> {
                if (!(value instanceof Text zone)) throw new IllegalArgumentException("Land takes a landing zone ID");
                ApproachNavigation.requireItemId(zone.value());
            }
            default -> throw new IllegalArgumentException("Unknown flight intent");
        }
    }

    private static void validateControl(Control control, String action, Value value) {
        requireAction(control.actions(), action);
        switch (control) {
            case Toggle ignored -> {
                if (!(value instanceof Flag)) throw new IllegalArgumentException("A toggle is set to true or false");
            }
            case Button ignored -> requireNoValue(value);
            case Range range -> {
                double amount = requireAmount(value, range.min(), range.max(), "Range value");
                if (range.step() != null) {
                    double steps = (amount - range.min()) / range.step();
                    if (Math.abs(steps - Math.rint(steps)) > STEP_TOLERANCE) {
                        throw new IllegalArgumentException("Range value must be a whole number of steps from min");
                    }
                }
            }
            case Select select -> {
                if (!(value instanceof Text option) || !select.offers(option.value())) {
                    throw new IllegalArgumentException("Select value must be one of its options");
                }
            }
            case Winch winch -> {
                if (SET.equals(action)) requireAmount(value, winch.min(), winch.max(), "Winch length");
                else requireNoValue(value);
            }
            case Pad pad -> {
                if (RELEASE.equals(action)) requireNoValue(value);
                else if (!(value instanceof Text direction) || !(pad.directions().contains(direction.value())
                        || SET.equals(action) && NEUTRAL.equals(direction.value()))) {
                    throw new IllegalArgumentException("Pad direction must be one the pad offers");
                }
            }
        }
    }

    private static void requireAction(List<String> actions, String action) {
        if (!actions.contains(action)) throw new IllegalArgumentException("Unsupported action for this control");
    }

    private static void requireNoValue(Value value) {
        if (value != null) throw new IllegalArgumentException("This action takes no value");
    }

    private static double requireAmount(Value value, double min, double max, String field) {
        if (!(value instanceof Amount amount)) throw new IllegalArgumentException(field + " must be a number");
        requireWithin(amount.value(), min, max, field);
        return amount.value();
    }

    private static String requireId(String id, String field) {
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException(field + " must be a lowercase identifier of at most 64 characters");
        }
        return id;
    }

    /** Controller IDs use the control ID syntax. */
    public static String requireControllerId(String id) { return requireId(id, "Controller ID"); }

    private static void requireBounds(double min, double max) {
        if (!Double.isFinite(min) || !Double.isFinite(max) || min >= max) {
            throw new IllegalArgumentException("Control bounds must be finite with min below max");
        }
    }

    private static void requireWithin(double value, double min, double max, String field) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(field + " must be between " + format(min) + " and " + format(max));
        }
    }

    private static void requireCoordinate(double value, String field) {
        requireWithin(value, -ApproachNavigation.WORLD_COORDINATE_LIMIT, ApproachNavigation.WORLD_COORDINATE_LIMIT, field);
    }

    private static String format(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e15 ? Long.toString((long) value) : Double.toString(value);
    }
}

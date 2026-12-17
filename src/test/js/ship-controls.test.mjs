// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import {
  commandLog, commandProblem, controlProblem, currentTarget, describeCommand, displayStatus, flightIntents, flightTargets,
  groupControls, intentProblem, keyDirection, newRequestId, normalizeHeading, readControls, readoutText, reportedValue, sendTime, snapRange, stepValue, verticalPlan,
  viewOnlyReason
} from "../../main/resources/observatory-map/ship-controls.js";

const ship = "8ff26128-4042-4a65-af17-7ab6b69f7b7c";
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
let counter = 0;

function command(fields) {
  counter++;
  const hex = counter.toString(16).padStart(12, "0");
  return { commandId: `00000000-0000-4000-8000-${hex}`, requestId: `11111111-0000-4000-8000-${hex}`, sequence: counter,
    airshipId: ship, controller: "bridge", action: "set", status: "queued", issuedAt: 1000 + counter, expiresAt: 11000 + counter,
    ...fields };
}

function response(fields = {}) {
  const flight = fields.flight ?? ["flight.altitude", "flight.vertical", "flight.stop"];
  const connected = (fields.state ?? "connected") === "connected";
  return {
    schemaVersion: 1, airshipId: ship, state: "connected", dimension: "minecraft:overworld",
    controller: { id: "bridge", label: "Bridge computer", acquiredAt: 1, publishedAt: 5000, expiresAt: 35000, ttlSeconds: 30 },
    flight,
    intents: flightIntents.map(id => flight.includes(id) && connected ? { id, actions: ["set"], enabled: true }
      : { id, actions: ["set"], enabled: false, reason: connected ? "The controller does not support this flight intent."
        : "No controller holds this airship." }),
    controls: [], pendingCount: 0, history: [], canCommand: true, ...fields
  };
}

const range = { id: "throttle", type: "range", label: "Throttle", min: 0, max: 16, step: .5, value: 8 };
const winch = { id: "cargo", type: "winch", label: "Cargo winch", min: 0, max: 32, unit: "blocks", value: 4, motion: "stopped" };

test("reading the controls keeps only contract-valid controls and lists all nine intents in order", () => {
  const status = readControls(response({
    controls: [
      { id: "generator", type: "toggle", label: "Generator", group: "Power", confirm: false, value: true },
      { id: "Generator2", type: "toggle", label: "Uppercase ID", value: true },
      { id: "generator", type: "button", label: "Duplicate ID" },
      { id: "mode", type: "select", label: "Mode", options: [{ value: "only", label: "Only" }], value: "only" },
      { id: "fine", type: "range", label: "Fine", min: 0, max: 1, step: 2, value: 0 },
      { id: "line", type: "winch", label: "Line", min: 4, max: 4, value: 4 },
      { id: "two\nlines", type: "button", label: "Bad" },
      { id: "horn", type: "button", label: "Horn Siren" },
      range, { ...winch, motion: "spinning", confirm: true }
    ],
    // An enabled intent the manifest left out, and a duplicate, are read as the server's first report.
    intents: [{ id: "flight.stop", enabled: true }, { id: "flight.stop", enabled: false, reason: "duplicate" }, { id: "flight.fly" }]
  }), ship);
  assert.deepEqual(status.controls.map(control => control.id), ["generator", "throttle", "cargo"]);
  assert.equal(status.controls[2].motion, null, "an unknown motion reads as unreported");
  assert.equal(status.controls[2].confirm, true);
  assert.deepEqual([...status.intents.keys()], flightIntents);
  assert.equal(status.intents.get("flight.stop").enabled, true);
  assert.equal(status.intents.get("flight.hold").enabled, false);
  assert.ok(status.intents.get("flight.hold").reason);
});

test("only a connected craft has enabled intents or controls, and another craft's response is rejected", () => {
  const disconnected = readControls(response({ state: "disconnected", controls: [range],
    intents: flightIntents.map(id => ({ id, enabled: true })) }), ship);
  assert.equal(disconnected.controls.length, 0);
  assert.ok([...disconnected.intents.values()].every(intent => !intent.enabled && intent.reason));
  assert.equal(readControls(response({ airshipId: "d7717063-c35d-412e-ba92-b089924f0f48" }), ship), null);
  assert.equal(readControls(response({ schemaVersion: 2 }), ship), null);
  assert.equal(readControls(response({ state: "flying" }), ship), null);
  assert.equal(readControls(response({ canCommand: "yes" }), ship).canCommand, false);
});

test("history is read oldest first and capped at the relay's 32 commands", () => {
  const history = Array.from({ length: 40 }, () => command({ control: "flight.stop", action: "press" })).reverse();
  history.push({ ...command({ control: "x" }), status: "lost" });
  const status = readControls(response({ history }), ship);
  assert.equal(status.history.length, 32);
  assert.ok(status.history.every((entry, index) => index === 0 || entry.sequence > status.history[index - 1].sequence));
  assert.ok(status.history.every(entry => entry.status === "queued"));
});

test("controls group by their declared group in order of first appearance", () => {
  const controls = [{ id: "a", group: "Power" }, { id: "b", group: null }, { id: "c", group: "Winches" }, { id: "d", group: "Power" }];
  assert.deepEqual(groupControls(controls).map(group => [group.name, group.controls.map(control => control.id)]),
    [["Power", ["a", "d"]], ["General", ["b"]], ["Winches", ["c"]]]);
  assert.deepEqual(groupControls([{ id: "a", group: null }]).map(group => group.name), [""]);
});

test("flight intent values follow the contract's bounds and forms", () => {
  const ok = (intent, value, action = "set") => assert.equal(intentProblem(intent, action, value), null, `${intent} ${JSON.stringify(value)}`);
  const bad = (intent, value, action = "set") => assert.ok(intentProblem(intent, action, value), `${intent} ${JSON.stringify(value)}`);
  ok("flight.vertical", -64); ok("flight.vertical", 64); bad("flight.vertical", 64.01); bad("flight.vertical", "5");
  ok("flight.altitude", -30_000_000); bad("flight.altitude", 30_000_001); bad("flight.altitude", NaN);
  ok("flight.heading", 0); ok("flight.heading", 359.99); bad("flight.heading", 360); bad("flight.heading", -.1);
  ok("flight.speed", 0); ok("flight.speed", 1024); bad("flight.speed", -1);
  ok("flight.stop", null, "press"); bad("flight.stop", 1, "press"); bad("flight.stop", null, "set"); bad("flight.altitude", 70, "press");
  ok("flight.goto", "6f1c1d1e-5a7e-4a52-9a53-0f3b8f0d2c11"); bad("flight.goto", "North");
  ok("flight.goto", { x: 1, y: 2, z: 3 }); bad("flight.goto", { x: 1, y: 2 }); bad("flight.goto", { x: 1, y: 2, z: 4e7 });
  ok("flight.approach", { approach: "Harbor", gate: 31 }); bad("flight.approach", { approach: "draft", gate: 0 });
  bad("flight.approach", { approach: "harbor", gate: 32 }); bad("flight.approach", { approach: "harbor", gate: 1.5 });
  bad("flight.approach", { approach: "harbor", gate: 0, extra: 1 });
  ok("flight.land", "Pad-A"); bad("flight.land", ""); bad("flight.land", "pad a");
  bad("flight.cruise", 1);
});

test("control values follow their declared type, bounds and step", () => {
  const toggle = { id: "generator", type: "toggle" };
  const select = { id: "mode", type: "select", options: [{ value: "cruise" }, { value: "dock" }] };
  assert.equal(controlProblem(toggle, "set", false), null);
  assert.ok(controlProblem(toggle, "set", "false"));
  assert.ok(controlProblem(toggle, "press", null));
  assert.equal(controlProblem({ id: "horn", type: "button" }, "press", null), null);
  assert.ok(controlProblem({ id: "horn", type: "button" }, "press", true));
  assert.equal(controlProblem(range, "set", 9.5), null);
  assert.match(controlProblem(range, "set", 9.4), /whole number of steps/);
  assert.match(controlProblem(range, "set", 16.5), /between 0 and 16/);
  // Floating-point steps are accepted within the relay's tolerance.
  assert.equal(controlProblem({ ...range, min: .1, max: 1, step: .1 }, "set", .1 + .2), null);
  assert.equal(controlProblem(select, "set", "dock"), null);
  assert.ok(controlProblem(select, "set", "park"));
  assert.equal(controlProblem(winch, "extend", null), null);
  assert.ok(controlProblem(winch, "extend", 3));
  assert.equal(controlProblem(winch, "set", 32), null);
  assert.ok(controlProblem(winch, "set", 33));
  assert.ok(controlProblem(winch, "press", null));
});

test("a command needs management access, a connected controller, and an enabled intent or declared control", () => {
  const status = readControls(response({ controls: [range] }), ship);
  assert.equal(commandProblem(status, "flight.altitude", "set", 80), null);
  assert.equal(commandProblem(status, "flight.heading", "set", 90), "The controller does not support this flight intent.");
  assert.equal(commandProblem(status, "lights", "set", true), "The controller does not declare this control.");
  assert.equal(commandProblem(status, "throttle", "set", 9.4), "Range value must be a whole number of steps from min");
  assert.equal(commandProblem({ ...status, canCommand: false }, "flight.stop", "press", null), viewOnlyReason);
  assert.equal(commandProblem(readControls(response({ state: "none" }), ship), "flight.stop", "press", null),
    "No controller holds this airship.");
  assert.equal(commandProblem(null, "flight.stop", "press", null), viewOnlyReason);
});

test("ranges snap to whole steps within bounds and headings wrap to the compass", () => {
  assert.equal(snapRange(range, 9.4), 9.5);
  assert.equal(snapRange(range, -3), 0);
  assert.equal(snapRange({ ...range, max: 10, step: 3 }, 10), 9, "the last whole step, not an unaligned max");
  assert.equal(snapRange({ ...range, step: null }, 9.37), 9.37);
  assert.equal(snapRange({ ...range, min: .1, max: 1, step: .1 }, .34), .3);
  assert.equal(normalizeHeading(360), 0);
  assert.equal(normalizeHeading(-15), 345);
  assert.equal(normalizeHeading(735), 15);
  assert.equal(normalizeHeading(-1e-13), 0);
});

test("the command log merges the relay's history with this tab's own requests, newest first", () => {
  // Sent long ago: the relay no longer holds it, so the tab's last copy is shown at its time.
  const retained = command({ control: "throttle", value: 4, issuedAt: 1000 });
  const sent = command({ control: "generator", value: false, status: "accepted", fetchedAt: 2000, issuedAt: 2000 });
  const relayed = command({ control: "flight.stop", action: "press", status: "completed", message: "Stopped", issuedAt: 4000 });
  const later = command({ control: "flight.hold", action: "press", status: "expired", issuedAt: 6000 });
  const local = [
    { requestId: sent.requestId, control: "generator", action: "set", value: false, state: "sent", command: { ...sent, status: "queued" } },
    { requestId: "22222222-0000-4000-8000-000000000001", control: "horn", action: "press", value: null, state: "sending",
      created: 7000 },
    // Refused before the relay queued the later hold, so it stays below that hold.
    { requestId: "22222222-0000-4000-8000-000000000002", control: "flight.goto", action: "set", value: "north", state: "refused",
      error: "The airship's dimension is unknown, so navigation references cannot be checked.", created: 5000 },
    { requestId: "22222222-0000-4000-8000-000000000003", control: "horn", action: "press", value: null, state: "unsent",
      error: "Couldn’t reach Observatory.", created: 3000 },
    { requestId: retained.requestId, control: "throttle", action: "set", value: 4, state: "sent", command: { ...retained, status: "completed" } }
  ];
  const log = commandLog([sent, relayed, later], local);
  assert.deepEqual(log.map(entry => [entry.control, displayStatus(entry), entry.mine]), [
    ["horn", "sending", true], ["flight.hold", "expired", false], ["flight.goto", "refused", true],
    ["flight.stop", "completed", false], ["horn", "unsent", true], ["generator", "accepted", true],
    ["throttle", "completed", true]
  ]);
  // A queued command that the controller has fetched reads as delivered.
  assert.equal(displayStatus({ status: "queued", fetchedAt: 2000 }), "delivered");
  assert.equal(displayStatus({ status: "queued", fetchedAt: null }), "queued");
  assert.equal(log[4].message, "Couldn’t reach Observatory.");
  // The tab's send times estimate the server clock, so its own commands keep their order even when the relay's issue
  // time of a later one reads earlier than the estimate of a refused one.
  const refused = { requestId: "33333333-0000-4000-8000-000000000001", control: "flight.goto", action: "set", value: "north",
    state: "refused", error: "Refused", created: 9000 };
  const winch = command({ control: "cargo", action: "extend", issuedAt: 8800 });
  const own = commandLog([winch], [refused, { requestId: winch.requestId, control: "cargo", action: "extend", value: null,
    state: "sent", command: winch, created: 9200 }]);
  assert.deepEqual(own.map(entry => entry.control), ["cargo", "flight.goto"]);
});

test("steps count from the latest altitude target that still applies, otherwise from telemetry", () => {
  const status = readControls(response(), ship);
  const plan = log => verticalPlan(status, log, 68.4);
  assert.deepEqual(plan([]), { mode: "altitude", base: 68, source: "telemetry" });
  const target = command({ control: "flight.altitude", value: 80 });
  assert.deepEqual(plan(commandLog([target])), { mode: "altitude", base: 80, source: "target" });
  // A replaced, expired, rejected or failed target never applied.
  for (const status of ["superseded", "expired", "rejected", "failed"]) {
    assert.equal(plan(commandLog([{ ...target, status }])).source, "telemetry", status);
  }
  assert.equal(plan(commandLog([{ ...target, status: "completed" }])).base, 80);
  // A later stop, hold or rate hands altitude back to the controller.
  assert.equal(plan(commandLog([target, command({ control: "flight.stop", action: "press" })])).source, "telemetry");
  assert.equal(plan(commandLog([target, command({ control: "flight.vertical", value: 2 })])).source, "telemetry");
  // A heading or speed change doesn't.
  assert.equal(plan(commandLog([target, command({ control: "flight.heading", value: 90 })])).base, 80);
  // A request still sending counts as the newest target.
  assert.equal(plan(commandLog([target], [{ requestId: "r", control: "flight.altitude", action: "set", value: 85,
    state: "sending", created: target.issuedAt + 1 }])).base, 85);
  assert.equal(stepValue({ mode: "altitude", base: 29_999_990 }, 25), 30_000_000);
  // A target from an earlier controller's hold doesn't apply to the controller that holds the craft now.
  const reconnected = readControls(response({ controller: { id: "bridge", label: "Bridge computer", acquiredAt: 50_000,
    publishedAt: 50_000, expiresAt: 80_000, ttlSeconds: 30 } }), ship);
  const earlier = commandLog([{ ...target, status: "completed", issuedAt: 40_000 }]);
  assert.deepEqual(verticalPlan(reconnected, earlier, 68.4), { mode: "altitude", base: 68, source: "telemetry" });
  assert.equal(verticalPlan(reconnected, commandLog([{ ...target, issuedAt: 50_001 }]), 68.4).base, 80);
});

test("without altitude targets or before the altitude is known, steps change the climb rate", () => {
  const rates = readControls(response({ flight: ["flight.vertical", "flight.stop"] }), ship);
  assert.deepEqual(verticalPlan(rates, [], 68), { mode: "rate", base: 0, source: "level" });
  const climbing = commandLog([command({ control: "flight.vertical", value: 5, status: "completed" })]);
  assert.deepEqual(verticalPlan(rates, climbing, 68), { mode: "rate", base: 5, source: "target" });
  const stopped = commandLog([command({ control: "flight.vertical", value: 5 }), command({ control: "flight.hold", action: "press" })]);
  assert.equal(verticalPlan(rates, stopped, 68).base, 0);
  assert.equal(stepValue({ mode: "rate", base: 50 }, 25), 64);
  assert.equal(stepValue({ mode: "rate", base: -50 }, -25), -64);

  const both = readControls(response({ flight: ["flight.altitude", "flight.vertical"] }), ship);
  assert.equal(verticalPlan(both, [], null).mode, "rate", "the altitude isn't known from telemetry");
  const altitudeOnly = readControls(response({ flight: ["flight.altitude"] }), ship);
  assert.deepEqual(verticalPlan(altitudeOnly, [], null), { mode: null, reason: "Waiting for the airship's altitude from telemetry." });
  const neither = readControls(response({ flight: ["flight.stop"] }), ship);
  assert.equal(verticalPlan(neither, [], 70).reason, "The controller does not support this flight intent.");
  assert.equal(currentTarget(commandLog([command({ control: "flight.heading", value: 90 }),
    command({ control: "flight.goto", value: "dock" })]), "flight.heading"), null);
});

test("flight targets offer only referenceable waypoints, approaches with gates, and zones", () => {
  const targets = flightTargets({
    waypoints: [{ id: "6f1c1d1e-5a7e-4a52-9a53-0f3b8f0d2c11", source: "manual", label: "North Pier" },
      { id: "beacon", source: "radar", label: "Contact" }, { id: "Upper", source: "manual", label: "Uppercase" }],
    approaches: [{ id: "harbor", name: "Harbor", landingZoneId: "pad-a", gates: [{ name: "Entry" }, { name: "Dock" }] },
      { id: "draft", name: "Draft", gates: [{ name: "A" }] }, { id: "empty", name: "Empty", gates: [] }],
    zones: [{ id: "pad-a", name: "Pad A" }, { id: "bad id", name: "Bad" }]
  });
  assert.deepEqual(targets.waypoints.map(item => item.label), ["North Pier"]);
  assert.deepEqual(targets.approaches.map(item => [item.option, item.gates.map(gate => gate.label)]),
    [["Harbor → Pad A", ["1 · Entry", "2 · Dock"]]]);
  assert.deepEqual(targets.zones.map(item => item.id), ["pad-a"]);
  assert.equal(describeCommand({ control: "flight.approach", action: "set", value: { approach: "harbor", gate: 1 } }, { targets }),
    "Fly Harbor from 2 · Dock");
  assert.equal(describeCommand({ control: "flight.land", action: "set", value: "pad-a" }, { targets }), "Land at Pad A");
  assert.equal(describeCommand({ control: "flight.vertical", action: "set", value: -5 }), "Vertical rate → −5 b/s");
  assert.equal(describeCommand({ control: "cargo", action: "retract", value: null }, { controls: [winch] }), "Cargo winch: retract");
  assert.equal(describeCommand({ control: "cargo", action: "set", value: 12 }, { controls: [winch] }), "Cargo winch → 12 blocks");
});

test("request IDs are version 4 UUIDs, also without crypto.randomUUID", () => {
  assert.match(newRequestId(), uuid);
  let calls = 0;
  const random = { getRandomValues: bytes => {
    calls++;
    return bytes.fill(0xff);
  } };
  assert.equal(newRequestId(random), "ffffffff-ffff-4fff-bfff-ffffffffffff");
  assert.equal(calls, 1);
});

test("this tab's requests stay in send order when the server-clock estimate moves back", () => {
  const first = sendTime(5000);
  // A newer Date header lowered the clock estimate by most of a second before the next request.
  const second = sendTime(4200, first);
  assert.ok(second > first);
  const local = [
    { requestId: "11111111-0000-4000-8000-00000000aa01", control: "flight.altitude", action: "set", value: 73,
      state: "sending", created: first },
    { requestId: "11111111-0000-4000-8000-00000000aa02", control: "flight.stop", action: "press", value: null,
      state: "sending", created: second }
  ];
  assert.deepEqual(commandLog([], local).map(entry => entry.control), ["flight.stop", "flight.altitude"]);
  assert.equal(sendTime(9000, first), 9000, "A later estimate is used as it is");
});

const drive = { id: "drive", type: "pad", label: "Drive", directions: ["forward", "reverse", "left", "right", "forward-left", "north"],
  value: "forward", latch: true };

test("a pad keeps only known directions and defaults its hold time", () => {
  const status = readControls(response({ controls: [drive, { ...drive, id: "bad", directions: ["north"] },
    { ...drive, id: "slow", holdMillis: 99999, value: "sideways", latch: "yes" }] }), ship);
  assert.deepEqual(status.controls.map(control => control.id), ["drive", "slow"]);
  const [pad, slow] = status.controls;
  assert.deepEqual(pad.directions, ["forward", "reverse", "left", "right", "forward-left"]);
  assert.equal(pad.holdMillis, 1500);
  assert.equal(reportedValue(pad), "Forward");
  assert.equal(slow.holdMillis, 1500);
  assert.equal(slow.value, "neutral");
  assert.equal(slow.latch, false);
  assert.equal(controlProblem(pad, "hold", "left"), null);
  assert.equal(controlProblem(pad, "hold", "neutral"), "Pad direction must be one the pad offers");
  assert.equal(controlProblem(pad, "set", "neutral"), null);
  assert.equal(controlProblem(pad, "release", null), null);
  assert.equal(controlProblem(slow, "set", "left"), "Unsupported action for this control");
  assert.equal(describeCommand({ control: "drive", action: "hold", value: "left" }, { controls: [pad] }), "Drive: Left while held");
  assert.equal(describeCommand({ control: "drive", action: "release", value: null }, { controls: [pad] }), "Drive: released");
  assert.equal(describeCommand({ control: "drive", action: "set", value: "neutral" }, { controls: [pad] }), "Drive → Neutral");
});

test("drive keys make a diagonal only when the pad offers it", () => {
  const all = ["forward", "reverse", "left", "right", "forward-left", "up"];
  assert.equal(keyDirection(["w"], all), "forward");
  assert.equal(keyDirection(["w", "a"], all), "forward-left");
  assert.equal(keyDirection(["w", "d"], all), "right");
  assert.equal(keyDirection(["d", "w"], all), "forward");
  assert.equal(keyDirection(["w", "a", "r"], all), "up");
  assert.equal(keyDirection(["f"], all), null);
  assert.equal(keyDirection([], all), null);
});

test("readouts, the status line and unavailable reasons come only from a connected controller", () => {
  const fields = { controls: [drive], status: "The pilot has the helm.",
    readouts: [{ id: "fuel", label: "Fuel", value: 62.5, unit: "%", tone: "caution" }, { id: "fuel", label: "Again", value: 1 },
      { id: "helm", label: "Helm", value: "Cockpit", tone: "loud" }, { id: "lift", label: "Lift held", value: true },
      { id: "bad", label: "Bad", value: { x: 1 } }],
    unavailable: { drive: "The pilot has the helm.", "flight.altitude": 7 } };
  const status = readControls({ ...response(fields), canCommand: true }, ship);
  assert.equal(status.statusLine, "The pilot has the helm.");
  assert.deepEqual(status.readouts.map(readout => [readout.id, readoutText(readout), readout.tone]),
    [["fuel", "62.5 %", "caution"], ["helm", "Cockpit", null], ["lift", "Yes", null]]);
  assert.deepEqual([...status.unavailable], [["drive", "The pilot has the helm."]]);
  assert.deepEqual([...status.offered], ["flight.altitude", "flight.vertical", "flight.stop"]);
  // A stop is never refused, whatever the controller reports.
  assert.equal(commandProblem(status, "drive", "hold", "left"), "The pilot has the helm.");
  assert.equal(commandProblem(status, "drive", "release", null), null);
  const gone = readControls(response({ ...fields, state: "disconnected" }), ship);
  assert.equal(gone.statusLine, null);
  assert.equal(gone.readouts.length, 0);
  assert.equal(gone.unavailable.size, 0);
});

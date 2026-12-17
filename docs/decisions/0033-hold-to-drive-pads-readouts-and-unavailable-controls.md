# 0033. Hold-to-drive pads, readouts and unavailable controls

Date: 2026-12-17

Status: Accepted

## Context

The owner flies ships from the browser map through an external controller ([ADR 0015](0015-ship-control-relay.md)) and found it clunky. Three gaps were in the contract, not in any one controller:

- **Driving by hand had no control.** A controller could only offer a `select` with a **Set** button. A direction stayed on until someone chose another, so a closed tab left the ship under way.
- **A controller couldn't say anything about itself.** It could report values of writable controls only. Fuel, lift state and who has the helm had no place, and a control that could not be used right now looked usable until the command was rejected.
- **The panel showed all nine flight intents**, most of them disabled for a controller that offers three.

The owner chose hold to drive with a cruise switch, in a structured prompt on 2026-12-17.

## Decision

Extend the manifest. Observatory still validates and relays, and never moves a ship.

- **`pad` control.** It offers a set of directions. `hold` with a direction drives while the sender renews it. `release` ends it. With `latch`, `set` keeps a direction until changed.
- **A hold is one command that its sender renews** by repeating the request with the same `requestId`. The relay ends a hold that isn't renewed within the pad's `holdMillis`, and lists the holds in force in every delivery to the controller. The controller stops when its hold is no longer listed, on `release`, or when it can't reach the relay for `holdMillis`.
- **`status` and `readouts`** on the manifest: one line, and up to 32 display-only values with an optional tone.
- **`unavailable`** on the manifest: a reason per control or offered intent. The relay refuses those commands, except `release`.
- **The browser shows only offered intents** and names the rest in one line. The first pad takes W, A, S, D, R, F and Space.

`schemaVersion` stays 1. Every addition is optional, and an older controller's manifest is still valid. A controller that sends the new fields to an older Observatory gets `400`, so a controller that must work with both publishes the older form after that answer.

## Consequences

- A lost browser, tab or connection stops a held drive within `holdMillis` plus the controller's poll, as long as the controller follows the three stop rules. The relay can't enforce them; [the guide](../SHIP_CONTROL.md#direction-pads) states them as required.
- One hold is one entry in the history however long it lasts.
- The Java records `Manifest`, `Status` and `Delivery` gained components. Their earlier constructors remain.
- Deliveries change while a hold lasts, so a controller's conditional fetch answers `200` during a hold.

## Alternatives considered

- **Repeat a new command for every renewal.** Rejected: it fills the 32-entry history in seconds and makes the deadline depend on queue order.
- **A per-control `disabled` field.** Rejected: one manifest map also covers flight intents and leaves the control records alone.
- **Let the relay queue a stop when a hold lapses.** Rejected: a controller that has lost the relay would never fetch it. The controller must own the stop.
- **Raise `schemaVersion`.** Rejected: nothing existing changes meaning.

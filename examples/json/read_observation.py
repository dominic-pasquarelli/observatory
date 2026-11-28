#!/usr/bin/env python3
"""Read a local Observatory v1 JSON export with the Python standard library."""

import argparse
import json
from pathlib import Path


def summarize(observation):
    if type(observation.get("schemaVersion")) is not int or observation["schemaVersion"] != 1:
        raise ValueError("Expected an Observatory schemaVersion 1 export")

    source = observation["source"]
    snapshot = observation["snapshot"]
    print(f'{snapshot["dimension"]} at tick {snapshot["gameTick"]} ({source})')
    print(f'{len(snapshot["mobs"])} mobs, {len(snapshot["pois"])} points of interest')

    for mob in snapshot["mobs"]:
        position = mob["position"]
        print(f'  {mob["name"]} [{mob["type"]}] at {position["x"]}, {position["y"]}, {position["z"]}')
        if warden := mob["warden"]:
            print(f'    Warden anger: {warden["anger"]} ({warden["state"]})')

    if world := snapshot["world"]:
        sampled = "complete" if world["complete"] else "in progress"
        print(f'World overlay: {world["layer"]}, {len(world["tiles"])} tiles ({sampled})')
    if enclosure := snapshot["enclosure"]:
        print(f'Enclosure: {enclosure["status"]}, {enclosure["totalAnimals"]} animals')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshot", type=Path, help="JSON file from Observatory's export folder")
    args = parser.parse_args()

    try:
        with args.snapshot.open(encoding="utf-8") as file:
            summarize(json.load(file))
    except (AttributeError, KeyError, OSError, TypeError, ValueError) as error:
        parser.exit(1, f"Could not read observation: {error}\n")


if __name__ == "__main__":
    main()

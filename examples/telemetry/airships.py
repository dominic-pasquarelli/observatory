#!/usr/bin/env python3
"""Read the Observatory airship API from a server loopback listener or forwarded port."""

import argparse
import http.client
import json
import os
import re
from urllib.parse import urlsplit
from uuid import UUID


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("airship", nargs="?", type=UUID, help="UUID of the craft to read")
    parser.add_argument("--trajectory", action="store_true", help="Read the selected craft's observed path")
    args = parser.parse_args()
    if args.trajectory and not args.airship:
        parser.error("--trajectory requires an airship UUID")

    token = os.environ.get("OBSERVATORY_TELEMETRY_TOKEN")
    if not token or re.fullmatch(r"[A-Za-z0-9_-]{32,128}", token) is None:
        parser.error("Set OBSERVATORY_TELEMETRY_TOKEN to a valid Observatory access token")
    url = urlsplit(os.environ.get("OBSERVATORY_URL", "http://127.0.0.1:8214"))
    if (url.scheme != "http" or url.hostname not in {"127.0.0.1", "localhost"}
            or url.username is not None or url.path not in {"", "/"} or url.query or url.fragment):
        parser.error("OBSERVATORY_URL must be a loopback HTTP origin such as http://127.0.0.1:8214")
    try:
        port = url.port
    except ValueError as error:
        parser.error(str(error))

    path = "/api/v1/airships"
    if args.airship:
        path += f"/{args.airship}"
    if args.trajectory:
        path += "/trajectory"

    connection = http.client.HTTPConnection(url.hostname, port, timeout=5)
    try:
        connection.request("GET", path, headers={"Authorization": f"Bearer {token}", "Accept": "application/json"})
        with connection.getresponse() as response:
            if response.status != 200:
                parser.exit(1, f"Observatory returned HTTP {response.status}\n")
            print(json.dumps(json.load(response), indent=2))
    except (OSError, http.client.HTTPException, ValueError) as error:
        parser.exit(1, f"Could not read the Observatory response: {error}\n")
    finally:
        connection.close()


if __name__ == "__main__":
    main()

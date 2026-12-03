-- Observatory guidance and contact publishing for CC: Tweaked.
local args = { ... }
local operation, origin = args[1], (args[2] or ""):gsub("/$", "")

local function portIsValid(text)
    local port = tonumber(text)
    return port and port >= 1 and port <= 65535
end

local function originIsValid(value)
    local localPort = value:match("^http://127%.0%.0%.1:(%d+)$")
    if localPort then return portIsValid(localPort) end
    if #value > 240 then return false end
    local host, port = value:match("^https://([%w][%w.-]*):(%d+)$")
    return (host and portIsValid(port)) or value:match("^https://[%w][%w.-]*$") ~= nil
end

local function number(text, minimum, maximum)
    local value = tonumber(text)
    if value and value >= minimum and value <= maximum then return value end
end

local function identifier(text, pattern)
    return text and #text <= 64 and text:match(pattern)
end

if not http then
    printError("The CC: Tweaked HTTP API is unavailable.")
    return
end
if not originIsValid(origin) then
    printError("Use http://127.0.0.1:PORT or an authorized HTTPS relay origin.")
    return
end

local options = { redirect = false, timeout = 5, headers = { Accept = "application/json" } }
local approach, airship, gate, ttl
if operation == "guidance" and #args >= 4 and #args <= 6 then
    approach = identifier(args[3], "^[a-zA-Z0-9][a-zA-Z0-9_%-]*$")
    airship = args[4]
    gate = number(args[5] or "0", 0, 31)
    local bow = number(args[6] or "0", -360, 360)
    if not approach or #airship ~= 36 or not airship:match("^[0-9a-f%-]+$") or not gate or gate % 1 ~= 0 or not bow then
        printError("Use an approach ID, a lowercase airship UUID, and optional gate index and bow offset.")
        return
    end
    options.url = origin .. "/api/v1/approaches/" .. approach .. "/guidance?airshipId=" .. airship
        .. "&gate=" .. gate .. "&bowOffsetDegrees=" .. textutils.urlEncode(tostring(bow))
elseif operation == "contact" and #args == 9 then
    local dimension = args[3]
    local id = identifier(args[4], "^[a-z0-9][a-z0-9_%-]*$")
    local x = number(args[5], -30000000, 30000000)
    local y = number(args[6], -30000000, 30000000)
    local z = number(args[7], -30000000, 30000000)
    ttl = number(args[8], 1, 86400)
    if not id or not dimension:match("^[a-z0-9_.%-]+:[a-z0-9_./%-]+$") or not x or not y or not z
        or not ttl or ttl % 1 ~= 0 then
        printError("Use a namespaced dimension, lowercase marker ID, XYZ and a TTL from 1 to 86400 seconds.")
        return
    end
    options.url = origin .. "/api/v1/markers/" .. id
    options.method = "PUT"
    options.headers["Content-Type"] = "application/json"
    options.body = textutils.serialiseJSON({ dimension = dimension, label = args[9], category = "contact",
        x = x, y = y, z = z, ttlSeconds = ttl })
else
    printError("Usage: obs-nav guidance ORIGIN APPROACH AIRSHIP [GATE] [BOW_OFFSET]")
    printError("       obs-nav contact ORIGIN DIMENSION ID X Y Z TTL_SECONDS LABEL")
    return
end

write(operation == "guidance" and "Telemetry token: " or "Marker publisher token: ")
local token = read("*")
if #token < 32 or #token > 128 or not token:match("^[a-zA-Z0-9_%-]+$") then
    printError("Expected a 32 to 128 character Base64URL token.")
    return
end
options.headers.Authorization = "Bearer " .. token
local send = operation == "guidance" and http.get or http.post
local response, _, failure = send(options)
local handle = response or failure
if not handle then
    printError("Unable to reach Observatory. Check the listener and CC: Tweaked's host and port rules.")
    return
end
local status = handle.getResponseCode()
local content = status == 200 and handle.readAll() or nil
handle.close()
if status ~= 200 then
    printError("Observatory returned HTTP " .. status .. ".")
    return
end

local data = textutils.unserialiseJSON(content or "")
if type(data) ~= "table" or data.schemaVersion ~= 1 then
    printError("Unexpected Observatory response.")
elseif operation == "contact" then
    print("Contact published for " .. ttl .. " seconds.")
elseif data.approachId ~= approach or data.airshipId ~= airship or data.gateIndex ~= gate then
    printError("Guidance did not match the selected approach, ship and gate.")
elseif data.status ~= "ready" then
    print("Guidance unavailable (" .. tostring(data.status) .. ").")
else
    local function display(value, units)
        return type(value) == "number" and string.format("%+.1f %s", value, units) or "Unavailable"
    end
    print(string.format("Gate %d, route v%d", gate + 1, data.revision))
    print("Centerline right: " .. display(data.crossTrack, "blocks"))
    print("Altitude above gate: " .. display(data.altitudeError, "blocks"))
    print("Nose turn clockwise: " .. display(data.headingErrorDegrees, "degrees"))
    if data.withinGate then print("Within gate tolerances.") end
    local zone = data.landingZone
    if type(zone) == "table" and type(zone.horizontalDistance) == "number" then
        print(string.format("Landing zone %s: %.1f blocks from centre%s, %s above surface", tostring(zone.id),
            zone.horizontalDistance, zone.inside and " (inside)" or "", display(zone.heightAboveSurface, "blocks")))
    end
    if type(data.conflicts) == "table" then
        for _, conflict in ipairs(data.conflicts) do
            if conflict.inside then
                printError("Inside obstruction " .. tostring(conflict.name) .. ".")
            elseif type(conflict.secondsToEntry) == "number" then
                printError(string.format("Obstruction %s in %.1f seconds.", tostring(conflict.name), conflict.secondsToEntry))
            end
        end
        if data.conflictsTruncated then printError("More obstructions are predicted.") end
    end
end

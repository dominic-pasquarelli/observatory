-- Observatory ship controller for CC: Tweaked. Untested in CC: Tweaked; see the README before relying on it.
-- It declares a generator toggle, a cargo winch and the flight.vertical intent, then fetches queued commands,
-- drives redstone outputs and reports each outcome. Observatory relays commands only; this program acts.
local args = { ... }

-- Wiring. Change these to match the ship.
local GENERATOR_SIDE = "back"     -- on while the generator should run
local WINCH_EXTEND_SIDE = "left"  -- on while paying out line
local WINCH_RETRACT_SIDE = "right" -- on while hauling in
local LIFT_SIDE = "top"           -- analogue level: 8 holds altitude, 15 climbs fastest, 1 descends fastest
local MAX_RATE = 8                -- the climb or descent rate, in blocks per second, that level 15 or 1 gives
local WINCH_LENGTH = 32           -- usable line, in blocks
local WINCH_SPEED = 2             -- measured line speed, in blocks per second
local LABEL = "Bridge computer"
local TTL = 30                    -- seconds Observatory keeps the manifest without a heartbeat
local HEARTBEAT = 10              -- seconds between manifest publishes
local POLL = 0.25                 -- seconds between command fetches

local origin, airship = (args[1] or ""):gsub("/$", ""), args[2] or ""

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

if not http then
    printError("The CC: Tweaked HTTP API is unavailable.")
    return
end
if #args ~= 2 or not originIsValid(origin) or #airship ~= 36 or not airship:match("^[0-9a-f%-]+$") then
    printError("Usage: obs-control ORIGIN AIRSHIP")
    printError("Use http://127.0.0.1:PORT or an authorized HTTPS relay origin, and a lowercase airship UUID.")
    return
end

write("Controller token: ")
local token = read("*")
if #token < 32 or #token > 128 or not token:match("^[a-zA-Z0-9_%-]+$") then
    printError("Expected a 32 to 128 character Base64URL token.")
    return
end

local base = origin .. "/api/v1/airships/" .. airship
local function now() return os.epoch("utc") end

-- Sends one request and returns the status, decoded body and response headers, or nil when unreachable.
local function call(method, path, body, headers)
    local request = {
        url = base .. path, method = method, redirect = false, timeout = 5,
        headers = { Accept = "application/json", Authorization = "Bearer " .. token },
    }
    for name, value in pairs(headers or {}) do request.headers[name] = value end
    local response, _, failure
    if body then
        request.headers["Content-Type"] = "application/json"
        request.body = textutils.serialiseJSON(body)
        response, _, failure = http.post(request)
    else
        response, _, failure = http.get(request)
    end
    local handle = response or failure
    if not handle then return nil end
    local status, received, content = handle.getResponseCode(), handle.getResponseHeaders(), handle.readAll()
    handle.close()
    local decoded = status == 200 and textutils.unserialiseJSON(content or "") or content
    return status, decoded, received
end

local function header(headers, wanted)
    for name, value in pairs(headers or {}) do
        if name:lower() == wanted then return value end
    end
end

-- The winch has no length sensor, so its length is estimated from run time.
local winch = { length = 0, motion = "stopped", target = nil, command = nil, moved = now() }

local function driveWinch()
    redstone.setOutput(WINCH_EXTEND_SIDE, winch.motion == "extending")
    redstone.setOutput(WINCH_RETRACT_SIDE, winch.motion == "retracting")
end

local function manifest()
    return {
        label = LABEL, ttlSeconds = TTL, flight = { "flight.vertical" },
        controls = {
            { id = "generator", label = "Generator", group = "Power", type = "toggle",
              value = redstone.getOutput(GENERATOR_SIDE) },
            { id = "cargo", label = "Cargo winch", group = "Winches", type = "winch", min = 0, max = WINCH_LENGTH,
              unit = "blocks", value = math.floor(winch.length * 10 + 0.5) / 10, motion = winch.motion,
              description = "Length estimated from run time" },
        },
    }
end

local function acknowledge(command, status, message)
    local code, reply = call("POST", "/commands/" .. command.commandId, { status = status, message = message })
    if code ~= 200 then printError("Acknowledgement for " .. command.control .. " returned HTTP " .. tostring(code)) end
    return code == 200 and reply
end

local function finishWinch(status, message)
    if winch.command then acknowledge(winch.command, status, message) end
    winch.motion, winch.target, winch.command = "stopped", nil, nil
    driveWinch()
end

local function startWinch(command, target)
    if winch.command then finishWinch("failed", "Interrupted by a newer winch command") end
    target = math.max(0, math.min(WINCH_LENGTH, target))
    if math.abs(target - winch.length) < 0.05 then
        acknowledge(command, "completed", "Already at " .. target .. " blocks")
        return
    end
    winch.motion = target > winch.length and "extending" or "retracting"
    winch.target, winch.command, winch.moved = target, command, now()
    driveWinch()
    acknowledge(command, "accepted", winch.motion == "extending" and "Paying out" or "Hauling in")
end

local function updateWinch()
    local time = now()
    local step = (time - winch.moved) / 1000 * WINCH_SPEED
    winch.moved = time
    if winch.motion == "extending" then
        winch.length = math.min(winch.target, winch.length + step)
    elseif winch.motion == "retracting" then
        winch.length = math.max(winch.target, winch.length - step)
    else
        return
    end
    if winch.length == winch.target then
        finishWinch("completed", string.format("At %.1f blocks", winch.length))
    end
end

local function liftLevel(rate)
    local level = 8 + math.floor(rate / MAX_RATE * 7 + 0.5)
    return math.max(1, math.min(15, level))
end

local function act(command)
    if command.expiresAt and command.expiresAt <= now() then return end
    if command.control == "generator" then
        redstone.setOutput(GENERATOR_SIDE, command.value == true)
        acknowledge(command, "completed", command.value and "Generator on" or "Generator off")
    elseif command.control == "flight.vertical" then
        local level = liftLevel(command.value)
        redstone.setAnalogOutput(LIFT_SIDE, level)
        local clamped = math.abs(command.value) > MAX_RATE and " (clamped)" or ""
        acknowledge(command, "completed", "Lift level " .. level .. clamped)
    elseif command.control == "cargo" then
        if command.action == "extend" then
            startWinch(command, WINCH_LENGTH)
        elseif command.action == "retract" then
            startWinch(command, 0)
        elseif command.action == "set" then
            startWinch(command, command.value)
        else
            finishWinch("failed", "Stopped by request")
            acknowledge(command, "completed", string.format("Stopped at %.1f blocks", winch.length))
        end
    else
        acknowledge(command, "rejected", "This computer is not wired for that control")
    end
end

redstone.setAnalogOutput(LIFT_SIDE, 8)
driveWinch()
local cursor, etag, nextBeat = 0, nil, 0
print("Controlling " .. airship .. ". Hold Ctrl+T to stop.")
while true do
    updateWinch()
    if now() >= nextBeat then
        local code, hold = call("PUT", "/controls", manifest())
        if code == 200 then
            -- A new hold starts a new queue, so read it from the beginning.
            if hold.acquired then cursor, etag = 0, nil end
            nextBeat = now() + HEARTBEAT * 1000
        else
            printError(code == 409 and "Another controller holds this airship." or
                "Publishing the manifest returned HTTP " .. tostring(code) .. ".")
            nextBeat = now() + 5000
        end
    end
    local code, delivery, headers = call("GET", "/commands?after=" .. cursor, nil,
        etag and { ["If-None-Match"] = etag } or nil)
    if code == 200 and type(delivery) == "table" and delivery.schemaVersion == 1 then
        etag = header(headers, "etag")
        for _, command in ipairs(delivery.commands) do act(command) end
        cursor = delivery.cursor
    elseif code == 409 then
        nextBeat = 0
    elseif code ~= 304 then
        printError("Fetching commands returned HTTP " .. tostring(code) .. ".")
        sleep(2)
    end
    sleep(POLL)
end

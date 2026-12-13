// Run with: node --test "src/test/js/*.test.mjs"
import assert from "node:assert/strict";
import test from "node:test";
import {
  areaFromCorners, areaProblem, areaSize, describeSurvey, laneEstimate, readSurveyResponse, resumesByItself
} from "../../main/resources/observatory-map/area-survey.js";

const ship = "8ff26128-4042-4a65-af17-7ab6b69f7b7c";

function survey(fields = {}) {
  return {
    airshipId: ship, dimension: "minecraft:overworld", area: { minX: 0, minZ: 0, maxX: 255, maxZ: 127 }, altitude: 120,
    laneSpacing: 96, state: "running", reason: null, message: null, pass: 0, legIndex: 1,
    legs: [{ x: .5, z: 21.3, kind: "lane" }, { x: 255.5, z: 21.3, kind: "lane" }], mappedChunks: 40, totalChunks: 128,
    startedAt: 1000, updatedAt: 2000, ...fields
  };
}

test("corners picked either way round give the same whole-block area", () => {
  const area = areaFromCorners({ x: 40.7, z: -3.2 }, { x: -10.1, z: 30.9 });
  assert.deepEqual(area, { minX: -11, minZ: -4, maxX: 40, maxZ: 30 });
  assert.deepEqual(areaFromCorners({ x: -10.1, z: 30.9 }, { x: 40.7, z: -3.2 }), area);
});

test("areas follow the server's side and chunk limits, counting chunks the area touches", () => {
  assert.deepEqual(areaSize({ minX: -1, minZ: 0, maxX: 16, maxZ: 15 }), { width: 18, depth: 16, chunks: 3 });
  assert.equal(areaProblem({ minX: 0, minZ: 0, maxX: 15, maxZ: 15 }), null);
  assert.match(areaProblem({ minX: 0, minZ: 0, maxX: 14, maxZ: 100 }), /at least 16/);
  assert.match(areaProblem({ minX: 0, minZ: 0, maxX: 2048, maxZ: 100 }), /at most 2048/);
  // 1024 × 1040 blocks is within the sides but covers 64 × 65 chunks.
  assert.match(areaProblem({ minX: 0, minZ: 0, maxX: 1023, maxZ: 1039 }), /4160 chunks/);
  assert.match(areaProblem(null), /Draw an area/);
});

test("the lane estimate runs along the longer side, as the planner does", () => {
  const wide = laneEstimate({ minX: 0, minZ: 0, maxX: 511, maxZ: 191 }, 96);
  assert.equal(wide.lanes, 2);
  assert.equal(wide.distance, 2 * 511 + 96);
  assert.equal(laneEstimate({ minX: 0, minZ: 0, maxX: 191, maxZ: 511 }, 96).lanes, 2);
  assert.equal(laneEstimate({ minX: 0, minZ: 0, maxX: 31, maxZ: 31 }, 512).lanes, 1);
});

test("responses are read only for the asked craft and with the documented shapes", () => {
  const read = readSurveyResponse({ schemaVersion: 1, survey: survey(),
    suggestion: { laneSpacing: 96, basis: "Terrain detail is captured 4 chunks around the nearest player.", altitude: 71.5 } },
  ship.toUpperCase());
  assert.equal(read.survey.legs.length, 2);
  assert.equal(read.suggestion.altitude, 71.5);
  assert.equal(read.survey.finishedAt, null);
  assert.deepEqual(readSurveyResponse({ schemaVersion: 1 }, ship), { survey: null, suggestion: null });
  assert.equal(readSurveyResponse({ schemaVersion: 2 }, ship), null);
  assert.equal(readSurveyResponse({ schemaVersion: 1, survey: survey({ airshipId: "00000000-0000-4000-8000-000000000000" }) }, ship), null);
  assert.equal(readSurveyResponse({ schemaVersion: 1, survey: survey({ state: "flying" }) }, ship), null);
  assert.equal(readSurveyResponse({ schemaVersion: 1, survey: survey({ legs: [{ x: 1, z: 2, kind: "warp" }] }) }, ship), null);
  assert.equal(readSurveyResponse({ schemaVersion: 1, survey: survey({ area: { minX: 5, minZ: 0, maxX: 4, maxZ: 9 } }) }, ship), null);
  assert.equal(readSurveyResponse({ schemaVersion: 1, survey: survey() }, "not-a-uuid"), null);
});

test("the description names the leg and pass while running and the server's message otherwise", () => {
  assert.deepEqual(describeSurvey(survey()), { title: "Running", detail: "40 of 128 chunks mapped · leg 2 of 2, lanes",
    progress: 40 / 128, waiting: false });
  assert.match(describeSurvey(survey({ pass: 2, legIndex: 0 })).detail, /leg 1 of 2, fill pass 2/);
  const paused = describeSurvey(survey({ state: "paused", reason: "no_player", message: "No player is aboard." }));
  assert.equal(paused.title, "Paused");
  assert.equal(paused.detail, "No player is aboard.");
  assert.equal(describeSurvey(survey({ state: "complete", message: "Every chunk is mapped.", mappedChunks: 128 })).progress, 1);
  assert.equal(describeSurvey(null), null);
  assert.equal(resumesByItself("no_player"), true);
  assert.equal(resumesByItself("taken_over"), false);
});

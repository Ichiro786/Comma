import { CoreClient } from "@comma/core-kernel/client";
import { describe, expect, it } from "vitest";
import {
  FakeHost,
  inProcessOpener,
  json,
  signedIn,
  startTestCore,
  TestTime,
} from "../src/testing/index.ts";

const BASE = "/v1/comma/groups/g1/standing-memory";

function setup() {
  const host = new FakeHost({ time: new TestTime(1_500_000) });
  const core = startTestCore(host);
  const client = new CoreClient(inProcessOpener(core, host), {
    schedule: () => undefined,
  });
  core.observeSession(signedIn());
  return { host, client };
}

describe("standing memory", () => {
  it("reads the statements and sends one change in the server's form", async () => {
    const { host, client } = setup();
    host.api.on(
      "GET",
      BASE,
      json(200, {
        enabled: true,
        workspace_enabled: true,
        org_disabled: false,
        statements: [{ id: "s1", text: "Prefers short answers.", origin: "auto" }],
      })
    );
    host.api.on("POST", `${BASE}/operations`, json(200, {}));

    const read = client.call("standingMemory.read", { group: "g1" });
    await host.time!.pass(100);
    await expect(read).resolves.toMatchObject({
      enabled: true,
      statements: [{ id: "s1", origin: "auto", pinned: false }],
    });

    const removed = client.call("standingMemory.apply", {
      group: "g1",
      operation: { op: "remove", id: "s1" },
    });
    await host.time!.pass(100);
    await expect(removed).resolves.toBeNull();
  });
});

import { CoreClient, type Topic } from "@comma/core-kernel/client";
import { expect, it } from "vitest";
import type { ChatViewValue } from "../../src/contract.ts";
import {
  FakeHost,
  inProcessOpener,
  json,
  signedIn,
  startTestCore,
} from "../../src/testing/index.ts";

const base = "/v1/comma/groups/grp_1/conversations/cnv_1";
const named = {
  workspace: "wsp_1",
  group: "grp_1",
  conversation: "cnv_1",
  surface: "win_main",
};
const conversation = {
  group_id: "grp_1",
  id: "cnv_1",
  kind: "user_chat",
  title: "Thread",
  status: "completed",
  messages: [],
};

it("sends a view's quote and reactions to the agent, and shows the quote alone", async () => {
  const host = new FakeHost();
  const sent: string[] = [];
  host.api
    .onStream(`${base}/events`)
    .onStream("/v1/comma/groups/grp_1/conversations/events")
    .on("GET", base, conversation)
    .on("POST", `${base}/messages`, (request) => {
      sent.push((request.body as { message: { text: string } }).message.text);
      return json(200, conversation);
    });
  const core = startTestCore(host);
  core.observeSession(signedIn());
  const client = new CoreClient(inProcessOpener(core, host, "win_main"), {
    schedule: () => undefined,
  });
  const pending: unknown[] = [];
  client.subscribe(
    { topic: "chatView", ...named } as Topic,
    (v) => {
      const last = (v as ChatViewValue).state?.messages.at(-1);
      if (last?.source === "pending") pending.push(last.display);
    },
    () => undefined
  );
  const reactions = [{ emoji: "👍", author: "agent" as const, excerpt: "Pier 3" }];
  await host.time!.pass(100);
  void client.call("chatView.send", {
    ...named,
    text: "Book it",
    quotes: ["The last ferry leaves at 18:40."],
    reactions,
  });
  await host.time!.pass(100);
  void client.call("chatView.send", { ...named, text: "/compact", reactions });
  await host.time!.pass(100);
  expect(sent[0]).toMatch(/^Quoted from this conversation:\n\n?> The last ferry/);
  expect(sent[0]).toContain('reacted 👍 to your message: "Pier 3"');
  // A command is read by its exact text.
  expect(sent[1]).toBe("/compact");
  expect(pending[0]).toMatchObject({
    body: "Book it",
    quotes: ["The last ferry leaves at 18:40."],
  });
  client.close();
});

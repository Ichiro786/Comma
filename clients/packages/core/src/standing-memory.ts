// Standing memory: what a Group's Router keeps about its sole owner between conversations. The owner reads it, edits
// or forgets a statement, and turns it off. The server decides who that owner is and refuses everyone else.
//
// Bounds: each call is one request; the server caps the statements.
import { lazySchema } from "@comma/chat-contract";
import { CoreError } from "@comma/core-kernel";
import { Effect } from "effect";
import { z } from "zod";
import { route } from "./api.ts";
import type { StandingMemoryOperation, StandingMemoryView } from "./contract.ts";
import type { Ctx } from "./ctx.ts";

const statementSchema = lazySchema(() =>
  z.object({
    id: z.string().min(1).max(16),
    text: z.string(),
    kind: z.string().nullish(),
    origin: z.string().nullish(),
    pinned: z.boolean().nullish(),
    source_session_id: z.string().nullish(),
    created_at: z.string().nullish(),
    confirmed_at: z.string().nullish(),
    expires_at: z.string().nullish(),
  })
);
const viewSchema = lazySchema(() =>
  z.object({
    enabled: z.boolean(),
    workspace_enabled: z.boolean(),
    org_disabled: z.boolean(),
    statements: z.array(statementSchema),
  })
);
const changedSchema = lazySchema(() => z.object({}));

const view = (answer: z.output<typeof viewSchema>): StandingMemoryView => ({
  enabled: answer.enabled,
  workspaceEnabled: answer.workspace_enabled,
  orgDisabled: answer.org_disabled,
  statements: answer.statements.map((statement) => ({
    id: statement.id,
    text: statement.text,
    kind: statement.kind ?? null,
    origin: statement.origin ?? null,
    pinned: statement.pinned ?? false,
    sourceSessionId: statement.source_session_id ?? null,
    createdAt: statement.created_at ?? null,
    confirmedAt: statement.confirmed_at ?? null,
    expiresAt: statement.expires_at ?? null,
  })),
});

const field = (params: unknown, name: string): unknown =>
  (params as Record<string, unknown> | null)?.[name];

const text = (value: unknown, name: string, max: number): string => {
  if (typeof value !== "string" || value.trim() === "" || value.length > max)
    throw CoreError.invalid(`${name} is required`);
  return value;
};

/** The server's form of one change; anything else is refused before a request is made. */
function operation(raw: unknown): StandingMemoryOperation {
  const value = (raw ?? {}) as Record<string, unknown>;
  switch (value.op) {
    case "add":
      return { op: "add", text: text(value.text, "text", 4_096) };
    case "replace":
      return {
        op: "replace",
        id: text(value.id, "id", 16),
        text: text(value.text, "text", 4_096),
      };
    case "remove":
    case "pin":
    case "unpin":
      return { op: value.op, id: text(value.id, "id", 16) };
    case "clear_all":
      return { op: "clear_all" };
    default:
      throw CoreError.invalid("operation is unknown");
  }
}

export function registerStandingMemory(ctx: Ctx): void {
  const api = ctx.api;
  const path = (group: unknown) =>
    route`/v1/comma/groups/${text(group, "group", 256)}/standing-memory`;
  ctx.kernel.calls({
    "standingMemory.read": {
      run: (p) => {
        const at = path(field(p, "group"));
        return ctx.session.account().pipe(
          Effect.flatMap((account) => api.request(account, "GET", at, viewSchema)),
          Effect.map(view)
        );
      },
    },
    "standingMemory.apply": {
      doing: true,
      run: (p) => {
        const at = path(field(p, "group"));
        const change = operation(field(p, "operation"));
        return ctx.session.account().pipe(
          Effect.flatMap((account) =>
            api.request(account, "POST", `${at}/operations`, changedSchema, {
              operations: [change],
            })
          ),
          Effect.as(null)
        );
      },
    },
    "standingMemory.setEnabled": {
      doing: true,
      run: (p) => {
        const at = path(field(p, "group"));
        const enabled = field(p, "enabled");
        if (typeof enabled !== "boolean")
          throw CoreError.invalid("enabled is required");
        const body = { enabled };
        return ctx.session.account().pipe(
          Effect.flatMap((account) =>
            api.request(account, "PUT", `${at}/settings`, changedSchema, body)
          ),
          Effect.as(null)
        );
      },
    },
  });
}

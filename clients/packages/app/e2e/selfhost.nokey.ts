import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { openFloatingRouter } from "../../../e2e/helpers/floating-router";

// Run against an isolated instance that has no model key and no Google app.
// Nothing reaches a model provider: background work uses a saved profile, so
// the profile added here points at the reserved example domain.

const api = process.env.COMMA_SELFHOST_API_URL || "http://localhost:8081";
const mailpit = process.env.COMMA_SELFHOST_MAILPIT_URL || "http://localhost:8025";

test.use({ deviceScaleFactor: 2, viewport: { width: 1280, height: 860 } });

async function loginCode(request: APIRequestContext, email: string) {
  let code = "";
  await expect
    .poll(async () => {
      const messages = await (await request.get(`${mailpit}/api/v1/messages`)).json();
      const message = messages.messages?.find((item: { To?: { Address: string }[] }) =>
        item.To?.some((to) => to.Address === email)
      );
      if (!message) return false;
      const body = await (
        await request.get(`${mailpit}/api/v1/message/${message.ID}`)
      ).json();
      code = (body.Text as string).match(/\b\d{6}\b/)?.[0] || "";
      return code.length === 6;
    })
    .toBe(true);
  return code;
}

const shot = (page: Page, name: string) =>
  page.screenshot({ path: `test-results/selfhost-shots/${name}.png` });

test("a new Workspace with no model key asks for a model profile", async ({
  page,
  request,
}) => {
  const email = "selfhost-owner@example.com";
  await page.goto("/");
  await page.getByRole("textbox", { name: /email/i }).fill(email);
  await page.getByRole("button", { name: "Send code" }).click();
  await page
    .getByRole("textbox", { name: /verification code/i })
    .fill(await loginCode(request, email));
  await page.getByRole("button", { name: "Verify code" }).click();
  await expect(page.getByRole("complementary", { name: "App sidebar" })).toBeVisible();
  const intro = page.getByRole("complementary", { name: "Comma on the web" });
  await intro.getByRole("button", { name: "Close" }).click();

  const preflight = await request.fetch(`${api}/v1/comma/me`, {
    method: "OPTIONS",
    headers: {
      Origin: new URL(page.url()).origin,
      "Access-Control-Request-Method": "GET",
    },
  });
  expect(preflight.status()).toBe(204);

  await openFloatingRouter(page);
  await page.getByRole("textbox", { name: "AI prompt" }).fill("Hello without a model");
  await page.getByRole("button", { name: /^Send(?: message)?$/ }).click();
  // The assistant answers in the chat with what to do.
  await expect(page.getByText(/add a model profile there/).first()).toBeVisible();
  await shot(page, "chat-no-model");

  await page.goto("/#/settings?category=models");
  await expect(page.getByText("Add a model profile to chat.").first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Add profile" })).toBeEnabled();
  await shot(page, "settings-no-model");

  await page.getByRole("button", { name: "Add profile" }).click();
  await page.getByRole("button", { name: "Quotum", exact: true }).click();
  await expect(page.getByRole("textbox", { name: "Base URL" })).toHaveValue(
    "https://api.quotum.org/v1"
  );
  await expect(
    page.getByRole("switch", { name: "Send Idempotency-Key" })
  ).toBeChecked();
  await page.getByLabel("API key", { exact: true }).fill("dummy-key-not-a-real-one");
  await shot(page, "quotum-preset");
  await page
    .getByRole("textbox", { name: "Base URL" })
    // The server takes only a public host, so this is the reserved example domain.
    .fill("https://example.com/v1");
  await page.getByRole("button", { name: "Connect", exact: true }).click();
  await expect(page.getByRole("button", { name: "Connect", exact: true })).toHaveCount(
    0
  );

  await page.goto("/#/plugins");
  // The list shows a few plugins of each group.
  await page.getByRole("textbox", { name: "Search plugins" }).fill("Google Workspace");
  await expect(page.getByText("Google Workspace").first()).toBeVisible();
  await expect(page.getByText("Server OAuth app not configured").first()).toBeVisible();
  await shot(page, "plugins-not-set-up");
});

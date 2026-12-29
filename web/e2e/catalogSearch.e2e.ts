import { expect, test } from "@playwright/test";

/**
 * slk-20261214-12ce34 (AC-2/AC-3) — the first repeatable browser scenario:
 * catalog search on the app's own preview, in a real chromium.
 *
 * The assertions are ported from the component round-trip in
 * `src/ui/catalogSearchReturn.test.tsx` (complete search shows no
 * partial-result warning, the results heading carries the honest count,
 * the found Work's card is visible) and observe only what a listener
 * sees, plus the outgoing search request at the network boundary.
 *
 * The deterministic boundary data: the same two Works the component
 * round-trip asserts on (`catalogSearchReturn.test.tsx`), served at the
 * browser network boundary in the same `{ok, data}` envelope the real
 * worker answers with. Live Sources never enter this scenario (spec:
 * the stub imitates the search surface, not an internal API marriage).
 */
const workPage = {
  works: [
    {
      id: "w-more",
      mergeKey: "старий і море|ернест гемінґвей",
      title: "Старий і море",
      author: "Ернест Гемінґвей",
      editions: [
        {
          id: "e1",
          sources: [{ sourceId: "sound-books", url: "https://s/old-man" }],
        },
      ],
    },
    {
      id: "w-short",
      mergeKey: "гайдамаки|тарас шевченко",
      title: "Гайдамаки",
      author: "Тарас Шевченко",
      editions: [
        {
          id: "e2",
          sources: [
            { sourceId: "fourread", url: "https://4read.org/haidamaky" },
          ],
        },
      ],
    },
  ],
};

const bookDetail = {
  url: "https://s/old-man",
  title: "Старий і море",
  author: "Ернест Гемінґвей",
  genres: [],
  // The card's availability preflight reads chapters; an honest empty
  // detail keeps the preflight offline and never fabricates audio.
  chapters: [],
  otherNarrations: [],
  relatedBooks: [],
};

test("catalog search: query shows the honest count and the found Work card", async ({
  page,
}) => {
  const searchRequests: string[] = [];
  page.on("request", (request) => {
    const url = request.url();
    if (url.includes("/api/work-search")) searchRequests.push(url);
  });

  const envelope = (data: unknown): string => JSON.stringify({ ok: true, data });
  // Registered first, so the specific routes below win: anything unstubbed
  // answers honestly empty instead of leaking to a live Source.
  await page.route("**/api/**", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({ ok: false, reason: "unstubbed-e2e" }),
    })
  );
  await page.route("**/api/work-feed*", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/json",
      body: envelope({ works: workPage.works.slice(1) }),
    })
  );
  await page.route("**/api/work-search*", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/json",
      body: envelope(workPage),
    })
  );
  await page.route("**/api/catalog*", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/json",
      body: envelope({ sections: [] }),
    })
  );
  await page.route("**/api/book*", (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/json",
      body: envelope(bookDetail),
    })
  );

  await page.goto("/");

  await page.getByRole("button", { name: "Пошук" }).click();
  await expect(page.getByRole("button", { name: "Відкрити книгу: Гайдамаки" }).first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Відкрити книгу: Старий і море" })).toHaveCount(0);
  const searchResponse = page.waitForResponse((response) =>
    response.url().includes("/api/work-search")
  );
  await page.getByRole("searchbox").pressSequentially("мор");
  await searchResponse;

  // The results heading carries the honest count of the stubbed answer.
  await expect(
    page.getByRole("heading", { level: 2, name: /Усі джерела · 2$/ })
  ).toBeVisible();
  // The found Work's card is on screen, opened by its accessible name.
  await expect(
    page.getByRole("button", { name: "Відкрити книгу: Старий і море" })
  ).toBeVisible();
  // A complete answer never claims a partial one.
  await expect(
    page.getByText("Частина джерел не відповіла. Показано доступні результати.")
  ).toHaveCount(0);
  // The query really reached the search endpoint (the stubbed boundary).
  expect(
    searchRequests.some(
      (url) => new URL(url).searchParams.get("q") === "мор"
    )
  ).toBe(true);
});

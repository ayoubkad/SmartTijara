# Frontend audit and validation — 22 September 2026

## Initial read-only audit

SmartTijara is an existing commerce operations workspace for merchants handling WhatsApp customers, product inventory and customer orders. Entry is the dashboard or customer list; the first decision is which customer needs attention. Success is reviewing context, taking the appropriate action and seeing its feedback. Search, filters, retry states and preserved message drafts support recovery. At narrow widths, customer selection, conversation and context remain separate views.

Keep: Next.js/React/Tailwind, navigation routes, conversation selection, context tabs, compact order disclosures, query/cache/SSE ownership, form validation and API handlers. The customer workspace already contained uncommitted work; this refactor builds on it. Orders have no separate route and remain in customer context.

Findings: competing blue/teal brand definitions; inconsistent page titles, spacing and control heights; random avatar colors; tiny supporting labels; English/French copy mixed within tasks; crowded dashboard metrics; decorative shadows and blur; zoom disabled; offscreen navigation keyboard access; no reusable dialog focus containment.

Refactor depth: shared component layer plus presentation changes. No backend, API, SSE, order/pricing/stock calculations, AI behavior or authentication changes.

## Implemented system

See DESIGN.md. Shared primitives and compatibility classes unify controls and surfaces. Teal anchors navigation/actions; blue identifies AI/information; success/warning/danger remain semantic. Inter and Noto Sans Arabic load through Next fonts. Mixed-direction instructions use native direction detection and paragraph direction. Cards and tables use borders, compact type and consistent gutters.

## Verification

- Production `npm run build`: passed, including lint and TypeScript validation. Initial sandbox font-fetch failure was resolved by running the build with network access.
- `npm run typecheck`: passed.
- `npx eslint app/dashboard app/layout.tsx components/Overview.tsx components/overview components/ui/commerce.tsx`: passed.
- `node --test tests/*.test.cjs`: 14 passed. Existing catalog recovery test now loads the shared primitives and UI focus hook.
- Customer browser regression: passed against production. Covers keyboard tabs, context focus/return, order disclosure/status changes, edit dialog, takeover/send/resolve/release, stream message handling, order invalidation, single subscription, customer switching and empty orders.
- Commerce visual browser audit: all five routes plus the order surface rendered at 1440, 1280, 1024 and 390px. No document horizontal overflow, unnamed visible controls, or failures in the targeted text size/composited contrast checks. Product dialogs at 1024/390 verify focus containment and return.
- Screenshots inspected after rendering; fixes included e-mail input padding, stock-card wrapping, badge/currency wrapping, performance-panel density, chart alignment and mixed Arabic/French text direction.

The shared visual runtime's raw lint flags intentional scrolling, text truncation, screen-reader-only labels and tinted backgrounds. Its RGB contrast calculation discards alpha; `tests/commerce-accessibility.cjs` composites backgrounds before checking text. Raw reports remain available alongside screenshots for review. These checks are targeted UI coverage, not a complete assistive-technology certification.

Browser tests render actual application routes with intercepted deterministic API/SSE fixtures. They do not contact or modify merchant records. The user’s existing localhost dashboard was also refreshed and visually inspected with its live data. Write workflows were validated only with fixtures; live backend mutations were not exercised.

Reproduce with the production frontend on 127.0.0.1:3000:

```sh
CUSTOMER_TEST_URL=http://127.0.0.1:3000/dashboard/customers node tests/customer-workspace.browser.cjs
node tests/commerce-visual.browser.cjs
```

Set `VISUAL_OUTPUT` to choose the screenshot directory (default `/tmp/smarttijara-visual`). Optionally set `VISUAL_LINT_RUNTIME` to the shared runtime's `scripts/visual_lint.mjs` to retain its raw reports.

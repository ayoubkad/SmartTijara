# SmartTijara Arabic/French localization report

Verified on 4 November 2026. Implementation scope: frontend only (`web-widget`).

## Architecture

One `I18nProvider` drives the complete interface, document `lang`/`dir`, shared accessible native language selectors, and locale-bound Intl formatting. Five domain catalogs contain 1,106 Arabic keys and 1,106 matching French keys. Arabic uses the already bundled, licensed Noto Sans Arabic; French retains Inter and the existing teal commerce design.

A `smarttijara_locale` cookie supplies server-rendered language and direction. The same preference is saved in localStorage and synchronized through storage events. Cookie preference takes precedence; valid existing frontend `locale`/`language` values are migrated when available. With no saved preference, browser evidence of an existing account (`token`, `sellerId`, or `seller_name`) retains the former French interface; other visitors default to Arabic. A pre-paint bootstrap masks only a first-visit migration until the matching React locale is ready. No reload, logout, provider remount, or QueryClient reset is used for switching.

Dates, quantities, currency, percentages, relative time, chart axes/tooltips, and Arabic plural categories use Intl with the interface locale. Chart date labels retain Africa/Casablanca; other date helpers retain their previous timezone semantics. Decimal-string currency formatting preserves exact decimal input. Existing numeric business calculations and API payloads remain intact.

Logical CSS follows writing direction. Navigation arrows mirror; charts retain chronological order and media/brands/QR codes retain their orientation. Merchant/customer text uses automatic direction where appropriate; phone/email/password inputs and identifiers retain intentional LTR/bidi handling. Toasts retain translation keys and parameters so visible feedback changes language too.

## Route coverage

“Yes” means localized source and the observed rendered route; it does not imply every possible backend/provider outcome was exercised.

| Page / Feature | Arabic | French | RTL | Verified |
| --- | --- | --- | --- | --- |
| `/` — marketing, previews, FAQ, calculator | Yes | Yes | Yes | Source; mobile/desktop; both motion preferences; state preservation |
| `/auth` — redirect | Inherits | Inherits | Inherits | Redirect to login checked in both locales |
| `/auth/login` | Yes | Yes | Yes | Source; 320/375/390/768/1280/1440px; validation; drafts; persistence |
| `/auth/register` | Yes | Yes | Yes | Source; mobile route/form rendering; auth regression tests |
| `/auth/phone` | Yes | Yes | Yes | Source; mobile; synthetic Google continuation; field rejection tests |
| `/auth/onboarding` — WhatsApp QR | Yes | Yes | Yes | Source; mobile; synthetic QR; status/error mappings |
| `/auth/google/callback` | Yes | Yes | Yes | Source; synthetic callback/loading route; no live OAuth handshake |
| `/dashboard` — navigation, KPIs, charts | Yes | Yes | Yes | Source; 320/375/768/1024/1440px; chart/data labels; empty/error views |
| `/dashboard/customers` — WhatsApp/Instagram inbox | Yes | Yes | Yes | Source; 320/375/768/1024/1440px; mixed-script messages; selection/draft preservation |
| Embedded orders/customer context on `/dashboard/customers` | Yes | Yes | Yes | 320px expanded order details; status mappings; regression tests |
| `/dashboard/products` — list, editor, CSV | Yes | Yes | Yes | Source; 320/375/768/1024/1440px; editor/import dialogs; draft preservation; empty/error views |
| `/dashboard/personalization` | Yes | Yes | Yes | Source; 375/768/1024/1440px; unsaved instructions preserved |
| `/dashboard/settings` — profile, plans, channel settings | Yes | Yes | Yes | Source; 375/768/1024/1440px; owned channel labels and safe error mappings |
| Shared loading, toast, error and not-found UI | Yes | Yes | Yes | Source and tests; not-found rendered; global error boundary not deliberately crashed |

All 12 actual page routes were audited. There is no standalone order page in this frontend; order UI is embedded in the customer workspace.

## Automated evidence

| Check | Result |
| --- | --- |
| `npm run check:localization` | PASS — strict TypeScript AST scan of 121 app/component/hook/helper files and 12 routes |
| Catalog key parity | PASS — 1,106 keys in each locale; no duplicates, empty values, missing keys, malformed or incompatible interpolation |
| Referenced keys | PASS — 1,094 static referenced keys; zero missing references |
| Owned hardcoded text candidates | Zero remaining findings; five exact sample/brand literals documented by the scanner |
| Known status mappings | PASS — all discovered conversation and order status values covered |
| Dynamic translation expressions | 43 requiring flow review, manually reviewed: owned feedback keys, finite status/tab/plan/plural maps, structured error mappings, validated toast keys |
| `node --test tests/*.test.cjs` | PASS — 178/178 tests |
| `npm run typecheck` | PASS |
| `npm run lint` | PASS — no ESLint warnings/errors |
| `npm run build` | PASS — production compilation, types, lint, route generation and optimization |
| API request comparison | PASS — 42 existing api/longRunningApi/axios expressions unchanged across 71 changed TS/TSX source files |
| `git diff --check` | PASS |

Catalog domains: common/navigation/overview 124; customers/orders 181; landing 351; products/import 196; auth/settings/agent/integrations 254.

The scanner analyzes JSX text and accessible attributes, UI metadata, feedback calls, visible conditional branches, and directly displayed state defaults. It validates actual status unions and catalog references. Five illustrative brand/sample literals are explicitly classified rather than silently ignored. Merchant names, descriptions, messages, notes, saved instructions, addresses, identifiers and third-party text are preserved. Browser text detection explicitly preserves the fixture’s merchant-authored Casablanca address.

## Browser and visual evidence

The final main route suite passed 67 scenes against the production build with zero contrast, runtime, label, French-copy or document-overflow findings; the narrow-workflow suite captured 14; the production smoke suite checked 14 rendered route/locale combinations and SSR locale attributes. Additional auth/landing QA covered 320/390/768/1440px auth and 320/390/1440px landing, including normal and reduced motion. These scene counts overlap and should not be read as unique route counts.

Observed checks include locale defaults and valid-preference migration, refresh persistence, French LTR restoration, server-rendered language/direction, hydration, visible names for icon buttons, associated form labels, page overflow, keyboard Escape/focus restoration for the mobile drawer, dialogs, chart text, mixed-script messages, localized safe errors, and preserving login/product/assistant/chat drafts and calculator/FAQ state. The existing rendered-commerce contrast checker was run against observed text. A product error banner measured 4.47:1 during review; its background was changed to the existing lighter error-surface token and reverified.

Screenshots were actually inspected, including Arabic/French desktop/mobile contact sheets, Arabic production dashboard, Arabic 320px expanded order details and product editor, Arabic narrow products, French mobile landing, and auth RTL/LTR views. Screenshot/report files are local ignored QA artifacts under `output/playwright/`.

- [Arabic production dashboard](output/playwright/localization/ar-1440-production--dashboard.png)
- [Arabic 320px order details](output/playwright/localization/ar-320-order-details.png)
- [Arabic 320px product editor](output/playwright/localization/ar-320-narrow-product-dialog.png)
- [French mobile landing](output/playwright/localization-extra/landing-fr-320.png)
- [Main browser report](output/playwright/localization/report.json)
- [Narrow workflow report](output/playwright/localization/workflows-report.json)
- [Production smoke report](output/playwright/localization/production-report.json)
- [Source audit](output/playwright/localization/evidence/source-audit.json)
- [Unit-test log](output/playwright/localization/evidence/unit-tests.log)
- [Build log](output/playwright/localization/evidence/build.log)
- [API contract comparison](output/playwright/localization/evidence/api-contract-comparison.json)

Reproduce while the frontend is running at `http://127.0.0.1:3107`, or set `FRONTEND_URL`:

```sh
npm run check:localization
node --test tests/*.test.cjs
npm run typecheck
npm run lint
npm run build
node tests/localization.browser.cjs
node tests/localization-workflows.browser.cjs
node tests/localization-auth-landing.browser.cjs
REDUCED_MOTION=no-preference node tests/localization-auth-landing.browser.cjs
node tests/localization-production.browser.cjs
```

The browser launcher uses installed Playwright browsers and supports `CHROME_PATH` for another installed Chromium/Chrome. Browser suites intercept API calls and use synthetic content.

## Limits and preserved boundaries

No discovered application-owned untranslated source strings remain according to the AST audit, and no French owned labels were detected in the observed Arabic browser scenes. This is not a claim of exhaustive runtime coverage for every conditional provider response. Arbitrary merchant/customer/third-party content is intentionally not translated.

Live OAuth authorization, real WhatsApp pairing/reconnection, Instagram provider operations, production backend mutations, and real payment/checkout were not exercised. CRUD/import/conversation/order behavior was covered by existing frontend regression tests and fixture-backed UI checks, plus unchanged request expressions. No manual screen-reader session, formal WCAG certification, or separate 200% browser-zoom audit was performed. The new global error boundary was source/type checked without intentionally crashing production.

Existing dependency/tooling notices remain: Next.js reports multiple workspace lockfiles and deprecates `next lint`; Browserslist data is six months old. These did not fail verification. No dependency updates or unrelated configuration changes were made.

Language migration can identify only preferences/account evidence still present in that browser. A browser with no surviving preference or account artifacts is treated as a new visitor.

`api-gateway`, `ai-service`, database schemas/data, PostgreSQL, Redis, Flyway, API contracts, WhatsApp/Instagram integration logic, saved AI prompts, order/checkout/payment logic, and deployment/infrastructure were not changed. No commit, push, reset, stash, branch switch, deployment, or backend restart was performed. Temporary frontend QA servers were started for testing and stopped afterward.

## Changed frontend files

The inventory below includes each changed/new frontend source, test, or documentation file. Generated build caches are excluded; screenshot evidence is ignored by the existing Git rules.

| File | Purpose |
| --- | --- |
| [LOCALIZATION_REPORT.md](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/LOCALIZATION_REPORT.md) | Architecture, route coverage, verification evidence and limitations |
| [app/auth/_components/auth-form.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/_components/auth-form.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/_components/auth-shell.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/_components/auth-shell.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/_components/google-auth-button.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/_components/google-auth-button.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/_components/password-input.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/_components/password-input.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/auth.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/auth.css) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/google/callback/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/google/callback/page.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/layout.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/layout.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/loading.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/loading.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/login/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/login/page.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/onboarding/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/onboarding/page.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/phone/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/phone/page.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/auth/register/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/auth/register/page.tsx) | Localized auth/onboarding copy, validation, direction or accessible labels |
| [app/commerce.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/commerce.css) | Arabic typography, logical layout, RTL controls or accessible surface styling |
| [app/dashboard/customers/components/ChannelTabs.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ChannelTabs.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/ChatBubble.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ChatBubble.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CompactOrderCard.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CompactOrderCard.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/ConfirmDeleteDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ConfirmDeleteDialog.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/ContextMenu.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ContextMenu.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/ConversationRow.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/ConversationRow.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerContextDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerContextDialog.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerContextPanel.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerContextPanel.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerHeader.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerHeader.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerInfoTab.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerInfoTab.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerNotes.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerNotes.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerPhoneNumbers.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerPhoneNumbers.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/CustomerSummaryChips.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/CustomerSummaryChips.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/EditCustomerDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/EditCustomerDialog.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/EmptyState.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/EmptyState.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/LoadingState.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/LoadingState.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/MessageAttachment.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/MessageAttachment.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/NewCustomerDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/NewCustomerDialog.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/OrdersTab.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/OrdersTab.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/RelativeTime.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/RelativeTime.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/components/conversation-components.module.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/components/conversation-components.module.css) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/customers.module.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/customers.module.css) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/hooks/useChannelConversations.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/hooks/useChannelConversations.ts) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/page.tsx) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/types.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/types.ts) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/utils/conversationIdentity.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/utils/conversationIdentity.ts) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/customers/utils/formatTime.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/customers/utils/formatTime.ts) | Localized inbox/customer/order UI, state feedback, formatting or RTL layout |
| [app/dashboard/layout.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/layout.tsx) | Localized dashboard navigation, account labels and selector |
| [app/dashboard/loading.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/loading.tsx) | Localized shared UI/status/loading/error presentation |
| [app/dashboard/personalization/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/personalization/page.tsx) | Localized assistant configuration UI while preserving saved instructions |
| [app/dashboard/products/components/ProductCsvImportDialog.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/products/components/ProductCsvImportDialog.tsx) | Localized catalog/editor/CSV UI, formatting, validation or RTL layout |
| [app/dashboard/products/components/ProductMobileCards.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/products/components/ProductMobileCards.tsx) | Localized catalog/editor/CSV UI, formatting, validation or RTL layout |
| [app/dashboard/products/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/products/page.tsx) | Localized catalog/editor/CSV UI, formatting, validation or RTL layout |
| [app/dashboard/products/utils.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/products/utils.ts) | Localized catalog/editor/CSV UI, formatting, validation or RTL layout |
| [app/dashboard/settings/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/dashboard/settings/page.tsx) | Localized profile, plan and channel settings interface |
| [app/error.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/error.tsx) | Localized shared UI/status/loading/error presentation |
| [app/globals.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/globals.css) | Arabic typography, logical layout, RTL controls or accessible surface styling |
| [app/landing.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/landing.css) | Localized marketing/previews and responsive bilingual rendering |
| [app/layout.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/layout.tsx) | Server locale/direction/metadata and single shared locale provider |
| [app/not-found.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/not-found.tsx) | Localized shared UI/status/loading/error presentation |
| [app/page.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/page.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [app/providers.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/app/providers.tsx) | Server locale/direction/metadata and single shared locale provider |
| [components/ConversationStatusBadge.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/ConversationStatusBadge.tsx) | Localized shared UI/status/loading/error presentation |
| [components/InstagramMediaControls.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/InstagramMediaControls.tsx) | Localized channel status/help/error presentation; integration behavior preserved |
| [components/InstagramSettingsControls.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/InstagramSettingsControls.tsx) | Localized channel status/help/error presentation; integration behavior preserved |
| [components/LanguageSelector.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/LanguageSelector.tsx) | Accessible language selection shared by dashboard/auth/landing |
| [components/Overview.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/Overview.tsx) | Localized KPI/chart/recent-activity UI and locale-bound formatting |
| [components/PageLoading.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/PageLoading.tsx) | Localized shared UI/status/loading/error presentation |
| [components/ToastHost.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/ToastHost.tsx) | Language-reactive keyed toast feedback with backward-compatible event payloads |
| [components/WhatsAppDegradedMode.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/WhatsAppDegradedMode.tsx) | Localized channel status/help/error presentation; integration behavior preserved |
| [components/landing/DashboardInteractivePreview.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/DashboardInteractivePreview.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/FaqAccordion.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/FaqAccordion.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/HomeContent.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/HomeContent.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/InteractiveAiDemo.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/InteractiveAiDemo.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/LandingNavigation.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/LandingNavigation.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/ProductPreview.module.css](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/ProductPreview.module.css) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/ProductPreview.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/ProductPreview.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/ScrollReveal.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/ScrollReveal.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/landing/SmartRoiCalculator.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/landing/SmartRoiCalculator.tsx) | Localized marketing/previews and responsive bilingual rendering |
| [components/overview/OrdersChart.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/overview/OrdersChart.tsx) | Localized KPI/chart/recent-activity UI and locale-bound formatting |
| [components/overview/StatsBar.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/components/overview/StatsBar.tsx) | Localized KPI/chart/recent-activity UI and locale-bound formatting |
| [hooks/useDashboardOverview.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/hooks/useDashboardOverview.ts) | Preserve absent merchant names for locale-bound rendering of fallback labels |
| [hooks/useWhatsAppOnboarding.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/hooks/useWhatsAppOnboarding.ts) | Localized channel status/help/error presentation; integration behavior preserved |
| [hooks/useWhatsAppReconnectionPoller.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/hooks/useWhatsAppReconnectionPoller.ts) | Localized channel status/help/error presentation; integration behavior preserved |
| [lib/api.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/api.ts) | Localized frontend onboarding-reason mapping; request expressions unchanged |
| [lib/appToast.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/appToast.ts) | Language-reactive keyed toast feedback with backward-compatible event payloads |
| [lib/formatRelativeTime.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/formatRelativeTime.ts) | Locale-aware relative/date presentation preserving refresh timing |
| [lib/i18n/bootstrap.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/bootstrap.ts) | Shared locale, persistence/bootstrap, translation or formatting foundation |
| [lib/i18n/catalogs/common.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/catalogs/common.ts) | Central paired Arabic/French domain translations |
| [lib/i18n/catalogs/customers.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/catalogs/customers.ts) | Central paired Arabic/French domain translations |
| [lib/i18n/catalogs/landing.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/catalogs/landing.ts) | Central paired Arabic/French domain translations |
| [lib/i18n/catalogs/products.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/catalogs/products.ts) | Central paired Arabic/French domain translations |
| [lib/i18n/catalogs/settings.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/catalogs/settings.ts) | Central paired Arabic/French domain translations |
| [lib/i18n/core.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/core.ts) | Shared locale, persistence/bootstrap, translation or formatting foundation |
| [lib/i18n/index.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/index.ts) | Shared locale, persistence/bootstrap, translation or formatting foundation |
| [lib/i18n/preferences.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/preferences.ts) | Shared locale, persistence/bootstrap, translation or formatting foundation |
| [lib/i18n/provider.tsx](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/i18n/provider.tsx) | Shared locale, persistence/bootstrap, translation or formatting foundation |
| [lib/instagramIntegration.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/instagramIntegration.ts) | Localized channel status/help/error presentation; integration behavior preserved |
| [lib/productImport.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/productImport.ts) | Localized CSV display/error mappings; schema and parsing contracts preserved |
| [lib/whatsappConnectivity.ts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/lib/whatsappConnectivity.ts) | Localized channel status/help/error presentation; integration behavior preserved |
| [package.json](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/package.json) | Reproducible strict localization-check script; no dependency changes |
| [scripts/check-localization.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/scripts/check-localization.cjs) | Strict AST translation, status, interpolation and hardcoded-copy audit |
| [tests/auth-google-phone.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/auth-google-phone.browser.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/auth-google-phone.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/auth-google-phone.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/browser-runtime.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/browser-runtime.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/catalog-coverage.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/catalog-coverage.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/channel-aware-customer.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/channel-aware-customer.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/channel-inbox.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/channel-inbox.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/i18n-render-helpers.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/i18n-render-helpers.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/i18n-toasts.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/i18n-toasts.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/i18n.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/i18n.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/load-typescript.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/load-typescript.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/localization-auth-landing.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/localization-auth-landing.browser.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/localization-production.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/localization-production.browser.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/localization-workflows.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/localization-workflows.browser.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/localization.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/localization.browser.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/product-csv-import.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/product-csv-import.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/product-import.browser.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/product-import.browser.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |
| [tests/products-form.test.cjs](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/tests/products-form.test.cjs) | Localization coverage/browser verification or preserved frontend regression assertions |

# Google identity and manual personal phone

The existing emerald authentication shell, light forms, spacing, controls, product illustration and password handlers are retained. Login and registration add one shared white secondary « Continuer avec Google » button. It clears a stale browser session and navigates the whole browser to Spring's `/oauth2/authorization/google`.

Spring remains the authentication authority. `/auth/google/callback` restores seller/name metadata through cookie-authenticated `GET /api/auth/session`. Password login, registration and session restoration never consume or store a JavaScript JWT. Both Axios clients use credentials and retain CSRF protection; they do not generate bearer headers. Older JWTs are removed from localStorage and sessionStorage when the API module initializes. No token appears in a redirect URL or SSE URL, and EventSource uses cookie credentials.

Stream sharing is scoped internally by seller ID so a cookie-authenticated connection cannot carry over to another account. Identity changes and logout close existing streams; cross-tab identity changes reload the page to restore the authoritative cookie session and discard old caches.

`/auth/phone` bootstraps that session even when OAuth sent the browser directly to the completion route. It renders a blank, labelled personal telephone input with `type="tel"`, `autocomplete="tel"`, field-associated errors, loading protection and a logout recovery action. It never receives or prefills Google phone data, and does not request name, email or password. The existing Moroccan normalization and gateway's 10–15 digit rule are mirrored centrally in `lib/phone.ts`; existing customer/conversation phone behavior remains unchanged.

The only completion payload is `{ personalPhone }` to `POST /api/auth/profile/phone`. The client then reads the authoritative session route and continues existing WhatsApp onboarding or the dashboard. A completed account skips the form. Dashboard profile guards and both Axios clients recognize the backend phone-completion gate. Logout clears the backend JWT cookie before removing the existing browser identity.

## Evidence and scope

The auth browser runner writes login and register screenshots at 390, 430 and 1440px; phone completion at 390, 430, 768 and 1440px; additional error and 390px compact-height screenshots; `browser-results.json`; and the shared-runtime `visual-lint.json` audit. `VISUAL_OUTPUT` controls the evidence directory.

The 2026-10-02 hardening verification used compiled production Next.js 15.5.24 routes on isolated port 3202 with Chrome 154. Browser API responses, the HttpOnly session cookie and the OIDC-completed identity are synthetic fixtures. They do not claim a live Google grant, real merchant data, or a physical mobile keyboard. The compact-height check focuses the phone and verifies that scrolling brings the complete primary action into the viewport.

All ten required viewport captures pass actionable layout checks: no horizontal scroll, clipped form text, missing field labels, unnamed buttons, or page exceptions. Mobile/tablet shared visual lint reports no findings. Desktop raw lint identifies the preserved decorative illustration's 10px details, three contrast readings inside its `aria-hidden` preview, the visually hidden alternative and floating/rotated illustration wrapper overflow. Screenshot review confirms that these wrappers do not clip the form or primary actions; they are retained as existing decorative design rather than changing the user's current illustration. New Google/completion controls have no major visual-lint findings.

The browser checks cover manual empty and invalid fields, error association/focus, server rejection, normalized phone-only payload, existing onboarding continuation, completed-phone bypass, stale bearer suppression, callback session restore, dashboard and direct onboarding gates, cookie logout, Google cancellation/full navigation, existing password login and registration, and a compact mobile viewport. Focused Node tests cover these API/storage/controller boundaries with the real shared React fields and buttons. Browser APIs are mocked only in tests.

## Validation

- `npm run lint`: passes (Next 15 emits its existing `next lint` deprecation and workspace-lockfile notices).
- `npm run typecheck`: passes.
- `npm run build`: passes; includes the callback and phone routes.
- `npm ci`: passes with the committed lockfile.
- `npm test`: 54 pass, including authentication, CSRF, credentialed SSE, account isolation, image policy, recovery and existing Instagram spike tests.
- Auth browser suite: ten viewport captures and thirteen functional groups pass.
- Existing customer-workspace, commerce-visual, cross-page-polish and final-polish browser runners pass with metadata-only fixtures and current UI selectors.
- `git diff --check`: passes for frontend changes.

Node controller tests and the auth browser suite have reproducible development dependencies. Run `npm test` for Node tests and `npm run test:auth:browser` against a running production frontend after installing Chromium with `npx playwright install chromium`, or set `PLAYWRIGHT_BROWSER_CHANNEL=chrome` to use installed Chrome. `FRONTEND_URL` and `VISUAL_OUTPUT` select another preview and evidence directory. The customer-workspace runner uses `CUSTOMER_TEST_URL` for its full route URL. The browser suite exercises cookie session restoration, legacy JWT cleanup, CSRF, dashboard navigation and credentialed SSE using synthetic API responses; gateway integration tests verify server-side cookie acceptance.

# SmartTijara authentication

The login and registration pages keep the established concept: an inset dark emerald brand panel, the headline « Votre commerce. Tout se connecte. », a conversation illustration and its floating order card, and a light authentication area. Refinement is local to authentication; the landing and dashboard identity remain independent.

## Shared design system

`app/auth/auth.css` owns the scoped authentication colors, spacing, control size/radius, focus rings and 180ms transitions. Desktop proportions are 45% brand and 55% authentication. Forms have a 430px maximum width. Below 1024px the marketing panel is hidden; mobile keeps the brand, top account-switch link and form with 24px horizontal padding.

Both modes use the same `AuthShell` header, 42px store symbol with a subtle green tint, 32px/650 title, 15px description, 14px labels, 52px white inputs and 52px green buttons with 12px corners. Inter is retained. `AuthField` and `AuthButton` live in `app/auth/_components/auth-form.tsx`; `PasswordInput` retains its keyboard-accessible 44px visibility control.

Each field reserves 24px for helper/error feedback, with a 4px text inset, a 16px form gap and an extra 8px before the CTA. The registration password hint ends 26px above the button. Native registration errors are translated into inline French messages without preventing the existing native validation or adding constraints. Explicit login errors use the same visual treatment and accessible field associations. Input values, native props and controller callbacks are forwarded. Buttons retain disabled/loading states, an idle arrow, a 1px hover lift and an active reset; reduced motion disables the lift and transitions. Only the top account-switch link remains.

The product illustration stays static. Its rotation is −0.75°, the floating card 0.5°, and its enlarged text, gentle layering and diffuse shadows improve readability. A positive 12px card gap keeps the composer unobstructed. The eyebrow, paragraph and a labeled reply now show SmartTijara’s WhatsApp AI agent; the established hero headline is retained. Radial lighting is low-opacity; no glass or entrance animation is added.

The wrapper uses `min-height: 100svh` with 16px padding. The desktop story has `height: calc(100svh - 32px)`, `align-self: start` and `position: sticky; top: 16px`, so its geometry is identical across authentication routes even when registration needs document scrolling. Below 850px viewport height its spacing and preview become more compact. Below 700px height the secondary paragraph, benefits and footer are hidden to keep the conversation and detached card visible. Internal scrolling remains available for unusually short windows.

Input borders use #809184 in normal/filled states (3.33:1 against white; 3.24:1 against the page), #627c6d on hover (4.54:1 / 4.42:1), brand green on focus and red on error. Placeholder #596b61 reaches 5.68:1 / 5.52:1. These ratios are calculated from sRGB luminance. The password eye occupies its own 44px button in a 50px grid column beside the input, leaving native password-manager controls inside the input; autocomplete attributes are retained. The unsupported generic security sentence below the form is removed.

## Authentication boundaries

Credential validation, normalization, request payloads, session storage, duplicate login submission protection, errors and redirects remain in their original page controllers. Registration still leads into the existing WhatsApp initialization/QR/expired/failed/retry/connected lifecycle. Only registration requires a minimum 8-character password; login retains its existing nonempty rule.

Password recovery is not implemented in the project: no route, API endpoint or reset-token/mail flow exists. The requested forgot-password link is therefore omitted rather than linking to an inactive feature. No social authentication or unsupported security claims are added.

## Verification

Current evidence is in `output/playwright/auth-fixes/`; earlier screenshots remain in `output/playwright/auth-refinement/` and `output/playwright/auth-saas/` for comparison. Both routes are checked at 1440×900, 1600×900, 1280×800, 1024×768, 1280×650, 900×800, 390×844 and 320×740. Smaller heights may scroll vertically while preserving full-size controls and reachable actions. Layout assertions verify the 16px panel insets, identical panel/content geometry across routes, unobstructed composer, visible detached card and sticky position after document scrolling/navigation.

Browser fixtures intercept backend requests and use synthetic account data. Checks cover keyboard/skip navigation, native and login validation, inline error associations and clearing, password visibility, loading/disabled behavior, duplicate login prevention, 401 recovery, registration normalization and WhatsApp onboarding. Equivalent browser audits are used because the skill's shared visual-runtime scripts are unavailable; they cover horizontal/text overflow, labels, image alternatives, control names and text contrast. Tiny text is confined to the decorative preview and story eyebrow.

The existing login regression tests use the real shared components. Their missing `react-test-renderer` dependency is provided from a temporary directory without modifying project manifests. Both regression tests, scoped ESLint and the normal production build (including type checks) pass. Browser checks cover validation/focus, password reveal and autocomplete/ARIA retention, pending/disabled state, duplicate-submit protection, 401 recovery and native registration requirements with mocked backend requests. At both mobile widths, the password group matches other controls at 52px; the inner input is 50px within its border and the eye is 44×44px with 3px separation. Chromium verifies the separate layout areas; native Safari Passwords UI was not exercised. Browser results and state screenshots are recorded in `output/playwright/auth-fixes/functional-qa.json` and adjacent PNG files.

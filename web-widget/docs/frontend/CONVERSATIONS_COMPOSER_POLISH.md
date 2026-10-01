# Conversations — compact controls and composer

## Scope and intent

SmartTijara merchants read customer messages, take over an AI conversation and reply. This small polish affects the AI, human and resolved conversation surfaces. The main risks are shrinking touch targets, losing drafts, changing the send shortcut, clipping Arabic or presenting an unfocused field as focused. Existing components, handlers, API payloads and conversation statuses remain the foundation.

## Changes

- Mobile takeover remains 44px tall with a calmer 6px corner radius.
- “Géré par l’IA” uses 2px × 6px padding and a 4px icon gap.
- “Résoudre” has a neutral outline and dark ink; its target remains at least 44px.
- Desktop message spacing is 8px from 1024px upwards; mobile/tablet spacing is 12px.
- The composer starts at 54px desktop and 50px mobile, radius 16px. Its normal border is #DCE5EB. Focus adds a 2px #0C7C61 outline and a very faint halo, without changing layout.
- The textarea grows with wrapped content, up to four 24px lines plus padding (104px), then scrolls. It shrinks when text is removed or sent and recalculates when the available width changes. Text is 16px to keep mobile input legible.
- Send is 44 × 44px: #0C7C61 with a white icon when available; pale grey-green with a muted icon when disabled. Placeholder is #7A8C96. The keyboard helper below the field is removed; Enter and Shift+Enter retain their existing behavior.

## Verification

Development: 223/223 focused mocked browser checks across 316, 390, 640, 641, 768, 1024, 1280 and 1440px. The resize check changes 1440 → 390 → 1440 with the same draft: text is preserved, height grows to the cap, shrinks again and no send is triggered. Single-line, four-line, overflow, focus/blur, enabled/disabled, whitespace, Arabic input, send failure recovery and keyboard sending are covered.

The existing customer workspace browser suite passes. A TypeScript AST comparison against this request's exact source snapshot confirms all 31 checked business declarations unchanged, including sending and keyboard handlers. Lint, typecheck and the production build pass.

Shared visual lint: 207 raw findings, all classified as existing intentional truncation/scroll, a decorative separator or alpha-background measurement limitations. Zero unclassified findings, zero composited text contrast findings, zero runtime errors. Normal, focused, multiline and error captures were inspected at mobile and desktop sizes. Initial intermediate QA artifacts are retained separately; the final development pass is `after-dev-complete`.

Artifacts: [focused report](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/after-dev-complete/report.json), [visual lint review](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/after-dev-complete/visual-lint-review.json), [business preservation](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/preservation.json).

The frontend Docker build and local update succeeded. The deployed pass on `localhost:3000` also passes **223/223**, with the same 207 classified lint findings and no runtime, overflow or composited contrast failures. The three changed presentation source files match the hashes taken before the build. The user's real browser tab was refreshed and the same resolved discussion reopened for reading: Arabic directions remain RTL, no horizontal overflow, and the mobile reopen button is 44px tall with 6px corners. No actual business action was invoked.

Production evidence: [report](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/deployed/report.json), [normal mobile field](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/deployed/human-neutral-390.png), [four-line field](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/deployed/human-multiline-390.png), [real browser tab](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/deployed/actual-browser.jpg).

## Safari and device coverage

Arabic customer and AI messages were visually inspected in the actual authenticated application in Safari 27 on macOS 27. This is native Safari rendering, with connected Arabic characters and readable direction. No real message, takeover or resolve action was executed. Functional composer checks use Chromium fixtures. A physical iPhone, iOS keyboard and iOS Safari have not been tested. The exported static Safari fixture is supplementary and is not evidence of a physical phone or full application interaction test.

The native Safari inspection preceded this local deployment and covered the unchanged Arabic message content/rendering, rather than the new composer interaction. [Native Safari screenshot](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/web-widget/output/visual-qa/conversations-polish/safari/actual-safari-before.png).

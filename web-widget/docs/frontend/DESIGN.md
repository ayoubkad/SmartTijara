# SmartTijara frontend

Calm commerce operations for French-speaking merchants, with Arabic/Darija content support. Preserve conversations → customer context → orders and existing catalog/settings workflows. Orders remain inside the customer workspace.

## Foundation

`app/commerce.css` is the scoped commerce token source. Primitive HSL values feed semantic colors, then control/panel tokens. Deep teal is brand/navigation/action, blue is AI/information, green is success, amber is warning/hot lead, red is destructive/error. Never assign page-specific colors. Authentication styling and all business/API/SSE behavior are outside this refactor.

Inter for Latin; Noto Sans Arabic for Arabic/Darija. Titles 24/32, section headings 16–18, body/controls 14/20, supporting text 12/20. Spacing follows 4px increments: 8 within controls, 12 in compact rows, 16–20 within panels, 24 between sections. Controls are 40px high, radius 8px; panels radius 12px. Borders establish hierarchy; shadows are reserved for floating surfaces.

Shared primitives live in `components/ui/commerce.tsx`: Button, Input, Card, Badge, Tab, Table, PageHeader. Tab consumers retain their existing keyboard/selection logic. Existing `.btn-*` and `.input-premium` classes use the same component tokens for incremental compatibility.

## Elevated glass surfaces

Liquid Glass is reserved for elevated UI that temporarily floats above the commerce workspace: dropdowns, popovers, dialogs and small floating controls. Use the shared `GlassSurface` variants and the `--glass-*` tokens in `app/commerce.css`; do not recreate blur, translucency, borders or shadows in page files.

KPI cards, tables, customer rows, order cards, chat bubbles, forms and primary content panels remain opaque. Glass text stays fully opaque, focus treatment remains unchanged, and controls inside glass dialogs retain solid backgrounds. The system provides solid-surface fallbacks for unsupported `backdrop-filter`, `prefers-reduced-transparency`, and the explicit `data-reduce-transparency="true"` accessibility state.

Primary actions are teal; secondary actions are white bordered; utility actions are quiet. Hover, visible keyboard focus, disabled, selected and validation states must remain distinct. Status always has a text label. Keep one h1 per page. Maintain French labels and visible form labels. Do not block zoom.

## Validation

Render the actual Next.js routes at 1440, 1280 and 1024px plus mobile. Browser fixtures intercept requests only in tests and must never alter production authentication or business logic. Check customer selection, context tabs/keyboard focus, order disclosure, long text, Arabic content, form controls, page overflow, and loading/empty/error states. Preserve existing business regression tests.

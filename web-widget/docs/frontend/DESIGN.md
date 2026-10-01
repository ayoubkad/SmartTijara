# SmartTijara frontend

Calm commerce operations for French-speaking merchants, with Arabic/Darija content support. Preserve conversations → customer context → orders and existing catalog/settings workflows. Orders remain inside the customer workspace.

## Foundation

`app/commerce.css` is the scoped commerce token source. Preserve the light design explicitly chosen by the user: white cards, a pale neutral page and the original deep petrol sidebar explicitly preserved by the user. Primitive `--dash-*` HSL values feed semantic colors, then control/panel tokens. Petrol teal is the primary action/focus color. Blue is a secondary information/state accent. Green is reserved for success/revenue, blue is orders/information, cyan is communication, violet is AI, amber is warning/hot lead, red is destructive/error. Preserve existing sidebar membership colors. Never assign page-specific colors. Authentication styling and all business/API/SSE behavior are outside this work.

Palette: page `#F5F7FC`, cards `#FFFFFF`, secondary surfaces `#F0F3FA`, selected surface `#E6F2F1`, ink `#202E49`, supporting text `#5B6780`, borders `#DCE3EF`. Actions `#176B70` (hover `#12565B`), success `#047857`, orders `#1D4ED8`, communication `#00778B`, AI `#7C3AED`, warning `#A94C08`, error `#C81E45`. Sidebar `#0B2D39`, selected navigation `#174B52`, active icon `#70D9B4`. Use darker accents on white surfaces for readable text.

Status badges and indicator icon tiles use explicit, brighter paired tints: success `#D5F8E7`, information `#E1EAFF`, communication `#D9F5FA`, AI `#EFE5FF`, warning `#FFF0D6`, danger `#FFE4EB`. The paired foreground/background contrasts are at least 4.5:1. Keep these scoped to the dashboard; the petrol primary and sidebar colors are preserved.

Legacy French Tailwind utilities resolve to these semantics through scoped `--commerce-*` aliases. Their fallbacks preserve the original colors outside the dashboard. Do not introduce another palette or modify the landing/auth theme to style the dashboard.

Inter for Latin; Noto Sans Arabic for Arabic/Darija. Titles 24/32, section headings 16–18, body/controls 14/20, supporting text 12/20. Spacing follows 4px increments: 8 within controls, 12 in compact rows, 16–20 within panels, 24 between sections. Controls are 40px high, radius 8px; panels radius 12px. Borders establish hierarchy; shadows are reserved for floating surfaces.

Shared primitives live in `components/ui/commerce.tsx`: Button, Input, Card, Badge, Tab, Table, PageHeader. Tab consumers retain their existing keyboard/selection logic. Existing `.btn-*` and `.input-premium` classes use the same component tokens for incremental compatibility.

## Surface hierarchy and accents

Dropdowns and dialogs use opaque white fills, neutral borders and restrained shadows. The existing `GlassSurface` API is retained; its dashboard tokens resolve to opaque surfaces without blur. The manual Conversations composer is a user-requested, locally scoped exception described below. Use shared variants and tokens.

Keep the grouped KPI layout. Main numbers use neutral ink; small icon containers, short top markers and deltas carry semantic color. `components/ui/dashboard-glyph.tsx` supplies original two-tone inline SVGs for KPI and stock indicators. Glyphs inherit currentColor, use a 24px viewBox, have no repeated IDs, and are decorative alongside visible labels. Overview containers are 36px with 20px glyphs; product containers are 44px with 24px glyphs; badges use a compact 16px glyph. Preserve a neutral intervention indicator when its value is zero. The downward trend glyph uses a clean descending curve and arrowhead without an area fill. The orders chart is blue with a 16% to transparent fill. Conversation statuses share `ConversationStatusBadge` and `STATUS_META`; every badge combines icon, label and color. Order statuses follow the existing model: confirmed/delivered green, shipped blue, cancelled red. Chat body text stays neutral with very lightly tinted merchant/AI bubbles.

Primary actions are petrol teal with white text; secondary actions are white bordered; utility actions are quiet. Hover, visible keyboard focus, disabled, selected and validation states must remain distinct. Use explicit color/border/shadow transitions near 180ms. Status always has a text label. Keep one h1 per page. Maintain French labels, visible form labels and all Arabic direction/alignment behavior. Do not block zoom.

## Mobile navigation

The drawer stays mounted so its 280ms transform transition can run in both directions and reverse on rapid input. Its backdrop fades with opacity; do not add a backdrop blur. Delay visibility hiding until the exit ends, while making the closed drawer inert immediately. Reuse `useDialogFocus`, restore opener focus and close on Escape, outside click, route selection or entering the desktop breakpoint. Promote the drawer only during movement and respect reduced motion.

## Mobile product catalog

At 640px and below, the product list uses `ProductMobileCards` with the same filtered data and edit/delete handlers as the desktop table. Above 640px the existing table and interactions remain unchanged. Card images are 56px and contained; missing or failed sources use the existing Package placeholder. Names wrap to two lines, the price is prominent and availability/real stock sit in the footer. Do not show a quantity for null/undefined stock or introduce a new availability state; keep the existing `stockQuantity > 0` badge predicate. Null stock opens the existing edit form with an empty quantity field.

The user’s mobile card brief adds scoped catalog surfaces: page `#F5F8FA`, ink `#17313E`, secondary text `#586B77`, border `#DCE5EB`, success tint `#D1FAE5`, danger `#BE123C` on `#FFE4E6`. Preserve the shared petrol primary and sidebar. Cards have 16px radii, 12px padding/gaps and a restrained shadow. The desktop palette is unaffected.

Use `ActionMenu` for product actions: a 44px MoreVertical control, opaque 12px menu, labelled Modifier/Supprimer items and the existing deletion confirmation. Keep a single controlled open menu. The fixed menu portals into the commerce root to retain tokens and escape card clipping; clamp to the viewport and mirror its alignment in RTL. Support arrows/Home/End, Tab, Escape, outside click and focus return. Close on page movement/resize. Close and restore the trigger before opening the edit dialog so its existing focus hook records the correct opener.

## Validation

Render the actual Next.js routes at 1440, 1280 and 1024px plus mobile. Browser fixtures intercept requests only in tests and must never alter production authentication or business logic. Check customer selection, context tabs/keyboard focus, order disclosure, long text, Arabic content, form controls, page overflow, and loading/empty/error states. Preserve existing business regression tests.

## Conversations workspace V2

The messaging brief explicitly adds a scoped palette inside `commerce-conversations`: page#F5F8FA, ink#17313E, muted#586B77, border#DCE5EB, primary#0C7C61. Shared petrol sidebar tokens stay unchanged. Existing status mapping is reused through ConversationStatusBadge; AI bubbles use#F5F3FF/#DDD6FE with#6D28D9 labels, merchant messages light cyan with#0E7490 labels, customer messages white. Keep language direction on message content (`dir=auto`) and sender labels separate.

Up to640px, show list or chat and hide the page title only in chat. Mobile AI takeover has one bottom primary; desktop has one header primary. Manual composer remains gated by HUMAN_TAKEN. At641px+, use an adaptive two-column layout, list256–340px; keep the native customer context dialog and its orders/focus behavior. Structural height uses100dvh minus the56px shell header, min-height0 and independent message/list scrolling. Preserve the reader's position when prepending history or returning to a mobile chat; follow live messages only when already near the bottom. Reuse ActionMenu for row actions and keep all interactive targets44px.

The manual composer starts at 54px desktop and 50px mobile. The user's latest correction removes its ordinary border and green focus outline; a stronger neutral separation shadow marks focus while the send control keeps its keyboard focus state. Keep the send control 44×44px; enabled uses green/white, disabled uses pale grey-green without reducing the whole control's opacity. Textarea text is 16px/24px and grows with content up to four lines, then scrolls internally; resizing the page recalculates wrapping. No keyboard helper below the field. Mobile takeover keeps its 44px touch target with 6px corners; AI badges use 2px×6px padding. Resolve stays neutral, outlined and 44px.

Conversation row actions use a transparent 44px three-dot trigger at rest, on hover and while open, as requested by the user. Hover/open states tint the icon petrol teal; retain the existing keyboard focus and opaque action menu.

Adjacent messages from the same displayed author form a visual group when their valid, chronological timestamps are within five minutes on the same local calendar day. The user's messaging reference now uses compact bubbles with 22px corners, fit-content width and an individual visible time on every message. Short content shares its line with the time; longer paragraphs keep metadata at the end. Author labels stay accessible but visually hidden; a compact 12px IA mark distinguishes AI messages. Use a decorative SVG tail only at a group's end and do not invent delivery/read receipts. Continuations use a 4px gap and connected corners; separate groups use 8px at 1024px+ and 12px below. Day separators combine a small neutral pill with short hairlines. Message text, Markdown, chronology and RTL isolation are preserved.

The requested web Liquid Glass composer reuses `GlassSurface` through `ComposerGlass`, with capsule corners (26px desktop, 24px mobile), a fine neutral rim, directional highlight and separation shadow. Keep the wrapper unfiltered so its one decorative backdrop layer samples the actual chat content. A static mint/cyan wash at the bottom of the chat gives the more transparent material a visible backdrop. An SDF edge map and one SVG `feDisplacementMap`, adapted from Zettersten's liquid-glass technique, refract only the borders in the verified Chromium path; regenerate the map only when dimensions or corner radius change. The layer adds an 8px blur. Other engines retain the separately authored 12px frosted fallback; without backdrop-filter the base stays opaque. No pointer tracking, animated filter, chromatic aberration or nested blur. The send button is circular and solid; children have no filters.

Float the composer over the message viewport, reserve its height plus safe-area space, and keep the final message clear as the textarea grows. Cache viewport dimensions before native resize scroll events so following the latest message survives width/height changes without pulling a reader away from history. Reduced transparency (OS or existing app preference) and forced colors hide the lens and use opaque, unfiltered surfaces; reduced motion removes transitions. This is a web refraction technique, not Apple's native adaptive material. Verify rendered pixels against a scale-zero control as well as checking CSS values.

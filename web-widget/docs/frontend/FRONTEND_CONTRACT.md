# Frontend change contract

Read DESIGN.md before changing commerce surfaces. Use `components/ui/commerce.tsx` and the scoped tokens in `app/commerce.css`. Existing sidebar items and compatibility control classes must follow those same tokens. Extend semantic variants centrally; do not add page-specific palettes or hardcoded chart colors.

Keep business handlers, queries, API payloads, SSE subscriptions, order transitions, price/stock calculations, authentication and AI behavior separate from presentation. Do not invent operational status badges without a backing value.

Preserve one page heading, visible field labels, named icon controls, keyboard focus, dialog focus return, tab navigation, loading/error/empty feedback and RTL content. Truncate list previews only where the full detail remains reachable. Keep data tables scrollable within their panel on narrow screens.

Validate the browser-rendered application at 1440, 1280 and 1024px, plus mobile for shared shell changes. Run the existing regression tests and relevant browser scenarios. Do not treat compilation or screenshots alone as proof of usability.

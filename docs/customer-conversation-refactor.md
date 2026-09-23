# Customer conversation workspace

## Refactor plan implemented

1. Give the active conversation the largest column; reserve 320px for the customer list and 360px for context.
2. Replace the large page introduction and status-filter toolbar with a compact title bar and a list-scoped filter. Preserve every filter and its count.
3. Keep customer identity and takeover, release, resolve, and reopen actions pinned above the chat. Give messages their own scroll viewport and keep the composer below it.
4. Move metrics and order history out of the chat into an independently scrolling context panel. Use Overview, Orders, and Customer Info tabs, localized as Aperçu, Commandes, and Infos client.
5. Collapse each order to its number, status, total, date, and one-line product summary. Expand details for products, unit prices, discounts, delivery data, and the existing shipping/delivery actions.
6. Preserve the current API contracts, SSE connection, message reconciliation/pagination, list virtualization, query invalidation, and ten-second order refresh.

## Exact component changes

All component paths below are relative to `web-widget/app/dashboard/customers/`.

| File | Responsibility |
| --- | --- |
| `components/CustomerHeader.tsx` | Replaces `ChatHeader`; sticky identity and conversation actions, responsive context toggle. |
| `components/CustomerSummaryChips.tsx` | Compact order count, spend, and average basket; cancelled orders remain excluded. |
| `components/OrdersTab.tsx` | Order history, loading/empty/mutation-error states, and existing status mutation with cache invalidation. |
| `components/CompactOrderCard.tsx` | Compact summary, status badge, native keyboard-accessible disclosure, delivery/product details, shipping/delivery actions. |
| `components/CustomerInfoTab.tsx` | Customer identity, phone, activity, copy number, WhatsApp, edit, and delete. |
| `components/CustomerContextPanel.tsx` | Accessible tabs, Overview, one shared orders query, loading/error/retry behavior. Replaces `CustomerStatsStrip`. |
| `components/ConversationRow.tsx` | Stronger selected state, quieter badges, one-line preview, timestamp, stable memoized row callbacks. |
| `components/ChatBubble.tsx` | Memoized message rendering and wrapping for long unbroken content. |
| `page.tsx` | Composes the three columns, compact toolbar/filter, responsive views and focus restoration. Retains business and SSE handlers. |
| `customers.module.css` | Container-aware three-column layout and responsive context view. |

## Responsive behavior and hierarchy

At 1120px of workspace width (after dashboard navigation), all three columns are visible. The center receives at least 440px and grows; context and list retain their fixed widths. Smaller desktop workspaces keep a 320px list with a flexible conversation. The Details action switches that conversation pane to context. Below the desktop breakpoint, list, conversation, and context appear as separate navigable views.

Only the message viewport scrolls inside the conversation; order expansion cannot displace it. Muted context backgrounds, fewer borders, consistent spacing, text truncation, and a colored selection rail make the active conversation easier to scan. Full message content stays readable without truncation. Tab selection and expanded orders survive refreshes and tab changes; selecting a different customer resets context to Overview.

The orders query remains mounted across tab changes and uses the same `customer-orders` key as existing SSE invalidation. Memoized rows, messages, context, summaries, and order cards avoid unchanged rendering during composer input. The tab bar supports Left/Right/Home/End keys, with focus restored when switching responsive views.

## Scope limitation

There is no authenticated merchant order-creation endpoint or existing manual order form. Creation currently uses `/api/internal/orders` for the AI service. This frontend refactor preserves existing actions and does not expose that internal endpoint or add a placeholder Create order action. Manual order creation requires a separate authenticated API/form extension.

## Validation

- `cd web-widget && npm run typecheck`
- `cd web-widget && ./node_modules/.bin/eslint app/dashboard/customers --ext .ts,.tsx`
- `cd web-widget && node --test tests/event-stream.test.cjs`
- Start the Next.js dev server on port 3100, then run `node web-widget/tests/customer-workspace.browser.cjs` from the repository root. Set `CUSTOMER_TEST_URL` to use another local preview URL.

The browser check mocks every API request and EventSource. It covers desktop column proportions, compact orders, status mutation, keyboard tabs, editing, takeover/send/resolve/release, incoming SSE messages, order invalidation while another tab is active, one live subscription, small-desktop context navigation, mobile overflow, customer changes, and empty orders. Desktop and mobile screenshots are written to the system temporary directory for visual inspection. These are frontend integration checks, not a live backend end-to-end test.

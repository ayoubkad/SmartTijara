import { translate } from '@/lib/i18n/core';
import axios, {
  AxiosError,
  InternalAxiosRequestConfig,
  AxiosResponse,
} from 'axios';
import { installReadRateLimitRetry } from './rateLimitRetry';

// ─── Auth Storage ────────────────────────────────────────────────────────────
// Raw JWTs are never persisted in localStorage; authentication uses the HttpOnly `jwt` cookie.
const LEGACY_TOKEN_KEY = 'token';
const SESSION_MARKER_KEY = 'smarttijara_session';
const SELLER_ID_KEY = 'sellerId';
const SELLER_NAME_KEY = 'seller_name';
const configuredApiBaseUrl = process.env.NEXT_PUBLIC_API_URL ?? 'http://localhost:8080';

function browserApiBaseUrl(): string {
  if (typeof window === 'undefined') return configuredApiBaseUrl;
  try {
    const page = new URL(window.location.origin);
    const configured = new URL(configuredApiBaseUrl);
    // Dev quick tunnels rotate independently of Next's inlined build values.
    // The public dashboard already proxies Spring under its own /api routes.
    if (page.protocol === 'https:' && page.hostname.endsWith('.trycloudflare.com')
      && configured.hostname.endsWith('.trycloudflare.com')) return page.origin;
  } catch {
    // Preserve the configured API contract for ordinary deployments and SSR.
  }
  return configuredApiBaseUrl;
}

export const API_BASE_URL = browserApiBaseUrl();
const XSRF_COOKIE_NAME = 'XSRF-TOKEN';
const XSRF_HEADER_NAME = 'X-XSRF-TOKEN';
const UNSAFE_METHODS = new Set(['post', 'put', 'patch', 'delete']);

let csrfWarmupPromise: Promise<void> | null = null;

function isBrowser(): boolean {
  return typeof document !== 'undefined';
}

function isUnsafeMethod(method: string | undefined): boolean {
  return UNSAFE_METHODS.has((method ?? 'get').toLowerCase());
}

function readCookie(name: string): string | null {
  if (!isBrowser()) return null;

  const cookies = document.cookie || '';
  const cookie = cookies
      .split('; ')
      .find((row) => row.startsWith(`${name}=`));

  return cookie ? decodeURIComponent(cookie.substring(name.length + 1)) : null;
}

async function ensureCsrfCookie(): Promise<void> {
  if (!isBrowser() || readCookie(XSRF_COOKIE_NAME)) return;

  if (!csrfWarmupPromise) {
    csrfWarmupPromise = axios.get('/health', {
      baseURL: API_BASE_URL,
      withCredentials: true,
      headers: {
        'Cache-Control': 'no-cache',
        'Pragma': 'no-cache',
      },
    }).then(() => undefined)
        .finally(() => {
          csrfWarmupPromise = null;
        });
  }

  await csrfWarmupPromise;
}

// FIX[5]: guard SSR pour tous les accès localStorage
const isBrowserEnv = typeof window !== 'undefined';
export const AUTH_SESSION_CHANGE_EVENT = 'smarttijara:session-change';

export interface SessionSnapshot {
  generation: number;
  sellerId: string | null;
  token: string | null;
}

function computeOpaqueSessionMarker(sellerId: string, credentialHint?: string | null): string {
  // Non-reversible 64-bit FNV-1a fingerprint used solely for cross-tab session-generation tracking.
  const input = `${sellerId}:${credentialHint ?? ''}`;
  let h1 = 0x811c9dc5;
  let h2 = 0x01000193;
  for (let i = 0; i < input.length; i++) {
    const code = input.charCodeAt(i);
    h1 = Math.imul(h1 ^ code, 0x01000193) >>> 0;
    h2 = Math.imul(h2 ^ (code + i), 0x85ebca6b) >>> 0;
  }
  return `s1_${h1.toString(16).padStart(8, '0')}${h2.toString(16).padStart(8, '0')}`;
}

function purgeLegacyTokenStorage(): void {
  if (!isBrowserEnv) return;
  try {
    localStorage.removeItem?.(LEGACY_TOKEN_KEY);
  } catch {}
}

purgeLegacyTokenStorage();

let sessionGeneration = 0;
let observedSellerId = isBrowserEnv ? localStorage.getItem(SELLER_ID_KEY) : null;
let observedMarker = isBrowserEnv
    ? (localStorage.getItem(SESSION_MARKER_KEY) ?? (observedSellerId ? computeOpaqueSessionMarker(observedSellerId) : null))
    : null;

function syncSessionIdentity(): SessionSnapshot {
  const sellerId = isBrowserEnv ? localStorage.getItem(SELLER_ID_KEY) : null;
  const rawMarker = isBrowserEnv ? localStorage.getItem(SESSION_MARKER_KEY) : null;
  const marker = sellerId ? (rawMarker ?? computeOpaqueSessionMarker(sellerId)) : null;
  if (marker !== observedMarker || sellerId !== observedSellerId) {
    observedMarker = marker;
    observedSellerId = sellerId;
    sessionGeneration += 1;
    // Metadata refreshes deliberately leave the identity generation unchanged.
    window.dispatchEvent?.(new Event(AUTH_SESSION_CHANGE_EVENT));
  }
  return { generation: sessionGeneration, sellerId, token: null };
}

if (isBrowserEnv) {
  window.addEventListener?.('storage', (event: StorageEvent) => {
    if (event.key === null || event.key === SESSION_MARKER_KEY || event.key === SELLER_ID_KEY || event.key === LEGACY_TOKEN_KEY) {
      if (event.key === LEGACY_TOKEN_KEY) purgeLegacyTokenStorage();
      syncSessionIdentity();
    }
  });
}

export const authStorage = {
  getToken: (): string | null => {
    syncSessionIdentity();
    return null;
  },

  getSellerId: (): string | null =>
      syncSessionIdentity().sellerId,

  getSessionSnapshot: (): SessionSnapshot => syncSessionIdentity(),

  getGeneration: (): number => syncSessionIdentity().generation,

  isCurrentSession: (snapshot: SessionSnapshot): boolean => {
    const current = syncSessionIdentity();
    return snapshot.generation === current.generation
        && snapshot.sellerId === current.sellerId;
  },

  setSession: (token: string | null | undefined, sellerId: string, name?: string): void => {
    if (isBrowserEnv) {
      purgeLegacyTokenStorage();
      const marker = token
          ? computeOpaqueSessionMarker(sellerId, token)
          : (localStorage.getItem(SESSION_MARKER_KEY) ?? computeOpaqueSessionMarker(sellerId));
      localStorage.setItem(SESSION_MARKER_KEY, marker);
      localStorage.setItem(SELLER_ID_KEY, sellerId);
      if (name) {
        localStorage.setItem(SELLER_NAME_KEY, name);
      }
      syncSessionIdentity();
    }
  },

  clearSession: (): void => {
    if (isBrowserEnv) {
      purgeLegacyTokenStorage();
      localStorage.removeItem?.(SESSION_MARKER_KEY);
      localStorage.removeItem(SELLER_ID_KEY);
      localStorage.removeItem(SELLER_NAME_KEY);
      syncSessionIdentity();
    }
  },
};

/** Google redirects through Spring; the existing JWT session is restored afterward. */
export function startGoogleAuthentication(): void {
  if (typeof window === 'undefined') return;
  authStorage.clearSession();
  window.location.assign(`${API_BASE_URL.replace(/\/$/, '')}/oauth2/authorization/google`);
}

// ─── Types ───────────────────────────────────────────────────────────────────

export type WhatsAppProvisioningStatus =
    | 'PENDING_ONBOARDING'
    | 'PENDING'
    | 'PROVISIONING'
    | 'AWAITING_SCAN'
    | 'READY'
    | 'DISCONNECTED'
    | 'DISCONNECTED_MANUAL'
    | 'FAILED';

/** Public state machine returned by /api/whatsapp/onboarding/{sellerId}. */
export type WhatsAppOnboardingStatus =
    | 'INITIALIZING'
    | 'QR_READY'
    | 'CONNECTED'
    | 'EXPIRED'
    | 'FAILED';

export interface RegisterRequest {
  name: string;       // required
  email: string;
  password: string;
  personalPhone: string;
}

export interface RegisterResponse {
  sessionMarker?: string | null;
  sellerId: string;
  name: string;
  qrCodeBase64: string | null;
  whatsappProvisioningStatus: WhatsAppProvisioningStatus;
  registrationMessage: string;
}

export interface LoginRequest {
  email: string;      // required
  password: string;
}

export interface LoginResponse {
  sessionMarker?: string | null;
  sellerId: string;
  name: string;
  whatsappProvisioningStatus?: WhatsAppProvisioningStatus;
  redirectTo: string;
}

export interface OnboardingRequiredError {
  error: 'ONBOARDING_REQUIRED' | 'PHONE_COMPLETION_REQUIRED';
  redirect: string;
}

export interface WhatsAppOnboardingResponse {
  status: WhatsAppOnboardingStatus;
  qrCodeBase64: string | null;
  errorMessage: string | null;
}

export interface ProfileResponse {
  id: string;
  name: string;
  email: string;
  personalPhone: string | null;
  plan: 'FREE' | 'STARTER' | 'PRO';
  whatsappStatus: WhatsAppProvisioningStatus | null;
  lastConnectedAt?: string | null;
  onboardingDismissed?: boolean;
  phoneCompletionRequired: boolean;
  whatsappAiEnabled?: boolean;
  instagramAiEnabled?: boolean;
}

export const ONBOARDING_REASON_PARAM = 'reason';
export const ONBOARDING_REASON_REQUIRED = 'onboarding_required';

export const ONBOARDING_REASON_MESSAGES: Record<string, string> = {
  [ONBOARDING_REASON_REQUIRED]:
      'integrations.whatsapp.completeSetup',
};

/** Builds a tab-safe onboarding URL (query params work across concurrent browser tabs). */
export function buildOnboardingRedirectUrl(
    reason: string = ONBOARDING_REASON_REQUIRED
): string {
  const params = new URLSearchParams({ [ONBOARDING_REASON_PARAM]: reason });
  return `/auth/onboarding?${params.toString()}`;
}

export function resolveOnboardingBannerMessage(reason: string | null, t: typeof translate = translate): string | null {
  if (!reason) return null;
  const key = ONBOARDING_REASON_MESSAGES[reason];
  return key ? t(key) : null;
}

export function normalizePostLoginRedirect(redirectTo: string): string {
  if (redirectTo === '/auth/onboarding' || redirectTo.startsWith('/auth/onboarding?')) {
    return buildOnboardingRedirectUrl(ONBOARDING_REASON_REQUIRED);
  }
  return redirectTo;
}

export interface UpdateProfileRequest {
  name: string;
  personalPhone: string;
  currentPassword?: string;
}

export interface ProblemDetail {
  status?: number;
  code?: string;
  detail: string;
  type?: string;
  title?: string;
  instance?: string;
}

export type ConversationStatus =
    | 'REQUIRES_ATTENTION'
    | 'HOT_LEAD'
    | 'AI_HANDLING'
    | 'ORDER_CONFIRMED'
    | 'HUMAN_TAKEN'
    | 'RESOLVED';

export type ConversationStatusFilter = ConversationStatus | 'ALL';

export interface PageResponse<T> {
  content: T[];
  number: number;
  size: number;
  totalElements: number;
  totalPages: number;
  last: boolean;
}

export type ConversationChannel = 'WHATSAPP' | 'INSTAGRAM';

export interface ConversationSummary {
  id: string;
  channel?: ConversationChannel;
  providerExternalId?: string | null;
  integrationId?: string | null;
  customerPhone: string | null;
  customerName: string | null;
  lastMessage: string | null;
  lastMessageRole?: 'AI' | 'CUSTOMER' | 'HUMAN';
  lastMessageId?: string | null;
  status: ConversationStatus;
  priorityScore: number;
  unreadCount: number;
  lastActivity: string;
  instagramUsername?: string | null;
  customerAvatarUrl?: string | null;
}

export interface ChatMessage {
  id?: string;
  role: 'CUSTOMER' | 'AI' | 'HUMAN';
  senderType?: 'CUSTOMER' | 'AI' | 'MERCHANT';
  content: string;
  createdAt: string | null;
  clientSideCorrelationId?: string;
  deliveryStatus?: 'SENDING' | 'SENT' | 'FAILED' | null;
  attachments?: MessageAttachmentDTO[];
  mediaRevision?: number;
}

export interface MessageAttachmentDTO {
  id: string;
  position: number;
  providerType: string;
  mediaType: string | null;
  status: 'PENDING' | 'PROCESSING' | 'READY' | 'UNSUPPORTED' | 'FAILED' | 'EXPIRED';
  mimeType?: string | null;
  sizeBytes?: number | null;
  failureReason?: string | null;
  revision: number;
  productId?: string | null;
  thumbnailUrl?: string | null;
  durationSeconds?: number | null;
  deliveryUrl?: string | null;
}

export interface MessageAttachmentAccess {
  url: string;
  expiresAt: string;
}

export interface ConversationDetail {
  summary: ConversationSummary;
  messages: ChatMessage[];
  nextCursor: string | null;
}

export interface CreateCustomerRequest {
  name?: string | null;
  phone: string; // E.164 format, e.g. +212600000000
}

export interface UpdateCustomerRequest {
  name?: string | null;
  phone?: string | null;
}

export interface ConversationCounts {
  all: number;
  requiresAttention: number;
  hotLead: number;
  aiHandling: number;
  humanTaken: number;
  resolved: number;
  orderConfirmed?: number;
}

// ─── Axios Instance ──────────────────────────────────────────────────────────

const api = axios.create({
  baseURL: API_BASE_URL,
  timeout: 10_000,
  withCredentials: true,
  xsrfCookieName: XSRF_COOKIE_NAME,
  xsrfHeaderName: XSRF_HEADER_NAME,
  headers: {
    'Content-Type': 'application/json',
    'Cache-Control': 'no-cache',
    'Pragma': 'no-cache',
  },
});

/** Restores the same browser session used by password login from the JWT cookie. */
export async function restoreAuthenticatedSession(): Promise<LoginResponse> {
  const session = authStorage.getSessionSnapshot();
  const { data } = await api.get<LoginResponse>('/api/auth/session', {
    // A previous tab's bearer must not supersede the OAuth callback's cookie.
    headers: { Authorization: false },
  });
  if (!authStorage.isCurrentSession(session)) throw new axios.CanceledError('Session changed');
  authStorage.setSession(data.sessionMarker, data.sellerId, data.name);
  return data;
}

// FIX[8]: instance longue durée pour QR polling + CSV upload
export const longRunningApi = axios.create({
  baseURL: API_BASE_URL,
  timeout: 90_000,
  withCredentials: true,
  xsrfCookieName: XSRF_COOKIE_NAME,
  xsrfHeaderName: XSRF_HEADER_NAME,
  headers: {
    'Content-Type': 'application/json',
    'Cache-Control': 'no-cache',
    'Pragma': 'no-cache',
  },
});

export function extractErrorMessage(err: unknown, fallback = 'Something went wrong'): string {
  if (axios.isAxiosError(err)) {
    const data = err.response?.data as ProblemDetail | undefined;
    return data?.detail ?? err.message ?? fallback;
  }
  if (err instanceof Error) {
    return err.message || fallback;
  }
  return fallback;
}

// ─── Request Interceptor ─────────────────────────────────────────────────────

type SessionRequestConfig = InternalAxiosRequestConfig & { authSession?: SessionSnapshot };

[api, longRunningApi].forEach(instance => {
  installReadRateLimitRetry(instance, {
    isCurrentRequest: (config) => !((config as SessionRequestConfig).authSession)
        || authStorage.isCurrentSession((config as SessionRequestConfig).authSession!),
    getSessionKey: (config) => {
      const session = (config as SessionRequestConfig).authSession;
      return session ? `${session.generation}:${session.sellerId ?? 'anonymous'}` : 'anonymous';
    },
    subscribeSessionChange: (listener) => {
      if (!isBrowserEnv) return () => undefined;
      window.addEventListener?.(AUTH_SESSION_CHANGE_EVENT, listener);
      return () => window.removeEventListener?.(AUTH_SESSION_CHANGE_EVENT, listener);
    },
  });
  instance.interceptors.request.use(async (config: SessionRequestConfig) => {
    // Capture credentials before CSRF warmup. A retry must retain its original identity.
    config.authSession ??= authStorage.getSessionSnapshot();
    if (!authStorage.isCurrentSession(config.authSession)) throw new axios.CanceledError('Session changed');
    if (isUnsafeMethod(config.method)) {
      await ensureCsrfCookie();
      const csrfToken = readCookie(XSRF_COOKIE_NAME);
      if (csrfToken && !config.headers[XSRF_HEADER_NAME]) {
        config.headers[XSRF_HEADER_NAME] = csrfToken;
      }
    }

    if (!authStorage.isCurrentSession(config.authSession)) throw new axios.CanceledError('Session changed');
    return config;
    // No error handler here; Axios naturally propagates the error.
  });
});

// ─── Response Interceptor ────────────────────────────────────────────────────

/** 401 on login/register means invalid credentials; let the page handle the error. */
function isCredentialAuthRequest(url: string | undefined): boolean {
  if (!url) return false;
  return url.includes('/api/auth/login') || url.includes('/api/auth/register');
}

function isOnboardingRequiredError(data: unknown): data is OnboardingRequiredError {
  if (!data || typeof data !== 'object') return false;
  const payload = data as OnboardingRequiredError;
  return (payload.error === 'ONBOARDING_REQUIRED' || payload.error === 'PHONE_COMPLETION_REQUIRED')
      && typeof payload.redirect === 'string';
}

function redirectToOnboarding(redirect: string): void {
  if (typeof window === 'undefined') return;
  window.location.replace(redirect === '/auth/phone'
      ? '/auth/phone'
      : buildOnboardingRedirectUrl(ONBOARDING_REASON_REQUIRED));
}

// FIX[5]: Setup function pour l'intercepteur 401
export function setupAxiosInterceptors() {
  if ((api as any).__interceptorsRegistered) return;
  (api as any).__interceptorsRegistered = true;

  [api, longRunningApi].forEach(instance => {
    instance.interceptors.response.use(
        (response: AxiosResponse) => response,
        (error: AxiosError<ProblemDetail | OnboardingRequiredError>) => {
          const requestSession = (error.config as SessionRequestConfig | undefined)?.authSession;
          const currentRequest = !requestSession || authStorage.isCurrentSession(requestSession);
          if (currentRequest && error.response?.status === 403 && isOnboardingRequiredError(error.response.data)) {
            redirectToOnboarding(error.response.data.redirect);
            return Promise.reject(error);
          }

          if (error.response?.status === 401) {
            const requestUrl = error.config?.url;
            const authorization = error.config?.headers?.get?.('Authorization');
            const usesCurrentCredentials = authorization === undefined || authorization === null
                || authorization === false;
            if (requestSession && currentRequest && usesCurrentCredentials && !isCredentialAuthRequest(requestUrl)) {
              authStorage.clearSession();
              if (typeof window !== 'undefined') {
                window.location.href = '/auth/login';
              }
            }
          }
          return Promise.reject(error);
        }
    );
  });
}

// ─── Conversations ──────────────────────────────────────────────────────────

export async function listConversations(
    status: ConversationStatusFilter = 'ALL',
    page = 0,
    size = 20,
    signal?: AbortSignal,
    channel?: ConversationChannel
): Promise<PageResponse<ConversationSummary>> {
  const response = await api.get<PageResponse<ConversationSummary>>('/api/conversations', {
    params: { status, page, size, ...(channel ? { channel } : {}) },
    signal,
  });
  return response.data;
}

export async function listConversationCounts(signal?: AbortSignal, channel?: ConversationChannel): Promise<ConversationCounts> {
  const response = await api.get<ConversationCounts>('/api/conversations/counts', { signal, ...(channel ? { params: { channel } } : {}) });
  return response.data;
}

export async function getConversationDetail(
    conversationId: string,
    before?: string | null,
    limit = 20,
    cacheBuster?: number,
    signal?: AbortSignal
): Promise<ConversationDetail> {
  const url = new URL(`/api/conversations/${conversationId}`, API_BASE_URL);
  if (before) url.searchParams.set('before', before);
  url.searchParams.set('limit', limit.toString());
  if (cacheBuster) url.searchParams.set('_t', cacheBuster.toString());

  const response = await api.get<ConversationDetail>(url.toString(), { signal });
  return response.data;
}

export async function getConversationAttachmentAccess(
    conversationId: string,
    attachmentId: string,
    signal?: AbortSignal
): Promise<MessageAttachmentAccess> {
  const response = await api.get<MessageAttachmentAccess>(
      `/api/conversations/${encodeURIComponent(conversationId)}/attachments/${encodeURIComponent(attachmentId)}/access`,
      { signal }
  );
  return response.data;
}

export async function takeoverConversation(conversationId: string): Promise<ConversationSummary> {
  const response = await api.post<ConversationSummary>(`/api/conversations/${conversationId}/takeover`);
  return response.data;
}

export async function releaseConversation(conversationId: string): Promise<ConversationSummary> {
  const response = await api.post<ConversationSummary>(`/api/conversations/${conversationId}/release`);
  return response.data;
}

export async function resolveConversation(conversationId: string): Promise<ConversationSummary> {
  const response = await api.post<ConversationSummary>(`/api/conversations/${conversationId}/resolve`);
  return response.data;
}

export async function sendConversationMessage(
    conversationId: string,
    message: string,
    clientSideCorrelationId?: string
): Promise<ConversationSummary> {
  const payload: any = { message };
  if (clientSideCorrelationId) {
    payload.clientSideCorrelationId = clientSideCorrelationId;
  }
  const response = await api.post<ConversationSummary>(`/api/conversations/${conversationId}/send`, payload);
  return response.data;
}

export function conversationStreamUrl(): string {
  const url = new URL('/api/conversations/stream', API_BASE_URL);
  return url.toString();
}

// ─── Customers ──────────────────────────────────────────────────────────────

export async function createCustomer(payload: CreateCustomerRequest): Promise<ConversationSummary> {
  const response = await api.post<ConversationSummary>('/api/customers', payload);
  return response.data;
}

export async function updateCustomer(customerId: string, payload: UpdateCustomerRequest): Promise<ConversationSummary> {
  const response = await api.patch<ConversationSummary>(`/api/customers/${customerId}`, payload);
  return response.data;
}

export async function deleteCustomer(customerId: string): Promise<void> {
  await api.delete(`/api/customers/${customerId}`);
}

export async function deleteConversation(conversationId: string): Promise<void> {
  await api.delete(`/api/conversations/${encodeURIComponent(conversationId)}`);
}

// ─── Orders ─────────────────────────────────────────────────────────────────

export interface OrderItemDTO {
  id: string;
  productId?: string;
  productName: string;
  quantity: number;
  catalogUnitPrice?: number;
  unitPrice?: number;
  agreedUnitPrice: number;
  discountAmount?: number;
  lineTotal?: number;
  subtotal?: number;
}

export interface OrderDTO {
  id: string;
  orderNumber: number | string;
  sellerId: string;
  conversationId?: string;
  deliveryPhone?: string | null;
  deliveryName?: string | null;
  shippingAddress?: string;
  shippingCity?: string;
  status: 'CONFIRMED' | 'SHIPPED' | 'DELIVERED' | 'CANCELLED';
  subtotalAmount: number;
  discountAmount: number;
  totalAmount: number;
  currency: string;
  confirmedAt?: string;
  deliveredAt?: string;
  cancelledAt?: string;
  cancellationReason?: string;
  createdAt: string;
  updatedAt: string;
  items: OrderItemDTO[];
}

export interface GetCustomerOrdersParams {
  conversationId: string;
  signal?: AbortSignal;
}

export async function getCustomerOrders(
  paramsOrId: string | GetCustomerOrdersParams
): Promise<OrderDTO[]> {
  const conversationId = typeof paramsOrId === 'string' ? paramsOrId : paramsOrId?.conversationId;
  if (!conversationId) {
    throw new Error('conversationId is required to fetch customer orders');
  }
  const response = await api.get<OrderDTO[]>('/api/orders/customer', {
    params: { conversationId },
    signal: typeof paramsOrId === 'string' ? undefined : paramsOrId.signal,
  });
  return response.data;
}

export async function listOrders(
  page = 0,
  size = 20,
  signal?: AbortSignal
): Promise<PageResponse<OrderDTO>> {
  const response = await api.get<PageResponse<OrderDTO>>('/api/orders', {
    params: { page, size },
    signal,
  });
  return response.data;
}

export async function updateOrderStatus(
  orderId: string,
  status: OrderDTO['status'],
  cancellationReason?: string
): Promise<OrderDTO> {
  const response = await api.patch<OrderDTO>(`/api/orders/${orderId}/status`, {
    status,
    cancellationReason,
  });
  return response.data;
}

// ─── Notifications ──────────────────────────────────────────────────────────

export type SellerNotificationType = 'ORDER_CONFIRMED' | 'URGENT_ESCALATION' | 'LOW_STOCK';

export interface SellerNotificationDTO {
  id: string;
  type: SellerNotificationType;
  title: string;
  body: string;
  referenceId: string | null;
  channel: string | null;
  metadata?: Record<string, unknown> | null;
  isRead: boolean;
  createdAt: string;
}

export interface NotificationsResponse {
  notifications: SellerNotificationDTO[];
  unreadCount: number;
}

export interface NotificationReadResponse {
  notification: SellerNotificationDTO;
  unreadCount: number;
}

export interface MarkAllReadResponse {
  updatedCount: number;
  unreadCount: number;
}

export async function listNotifications(limit = 30, signal?: AbortSignal): Promise<NotificationsResponse> {
  const response = await api.get<NotificationsResponse>('/api/notifications', {
    params: { limit },
    signal,
  });
  return response.data;
}

export async function markNotificationRead(notificationId: string): Promise<NotificationReadResponse> {
  const response = await api.patch<NotificationReadResponse>(
    `/api/notifications/${encodeURIComponent(notificationId)}/read`,
  );
  return response.data;
}

export async function markAllNotificationsRead(): Promise<MarkAllReadResponse> {
  const response = await api.post<MarkAllReadResponse>('/api/notifications/read-all');
  return response.data;
}

export default api;

import api, {
  ProfileResponse,
  WhatsAppProvisioningStatus,
  authStorage,
} from '@/lib/api';

/** Dispatched after a successful profile fetch so layout guards can re-evaluate live state. */
export const PROFILE_REFRESH_EVENT = 'smarttijara:profile-refresh';

const WHATSAPP_STATUS_CACHE_KEY = 'seller_whatsapp_status';

// ── Module-level request deduplication ────────────────────────────────────────
// Guards against concurrent hammering: if 8 parallel dashboard components all
// call fetchSellerProfile() on mount (via layout + hooks + event listeners),
// only one HTTP request is fired. All callers receive the same in-flight Promise.
let inFlightProfilePromise: Promise<ProfileResponse | null> | null = null;

function isBrowser(): boolean {
  return typeof window !== 'undefined';
}

export function isWhatsAppReady(
    status: WhatsAppProvisioningStatus | null | undefined
): boolean {
  return status === 'READY';
}

export function cacheWhatsAppStatus(status: WhatsAppProvisioningStatus | null): void {
  if (!isBrowser() || !status) return;
  sessionStorage.setItem(WHATSAPP_STATUS_CACHE_KEY, status);
}

export function getCachedWhatsAppStatus(): WhatsAppProvisioningStatus | null {
  if (!isBrowser()) return null;
  const value = sessionStorage.getItem(WHATSAPP_STATUS_CACHE_KEY);
  return value as WhatsAppProvisioningStatus | null;
}

/**
 * Fetches authoritative seller profile from PostgreSQL (via API gateway).
 * Never relies on JWT claims or login-time snapshots.
 *
 * Module-level deduplication: concurrent callers share a single in-flight
 * HTTP request. The Promise is cleared in a finally block so subsequent
 * calls (e.g. polling ticks) always get fresh data.
 */
export async function fetchSellerProfile(): Promise<ProfileResponse | null> {
  if (!authStorage.getToken()) {
    return null;
  }

  // Deduplication: if a request is already in flight, return the existing Promise.
  // This prevents layout + hooks + event listeners from stacking concurrent calls.
  if (inFlightProfilePromise !== null) {
    return inFlightProfilePromise;
  }

  inFlightProfilePromise = (async () => {
    const response = await api.get<ProfileResponse>('/api/auth/profile', {
      headers: { 'Cache-Control': 'no-cache', Pragma: 'no-cache' },
    });

    const profile = response.data ?? null;
    if (profile?.name) {
      authStorage.setSession(
          authStorage.getToken()!,
          profile.id,
          profile.name
      );
    }
    if (profile?.whatsappStatus) {
      cacheWhatsAppStatus(profile.whatsappStatus);
    }

    if (isBrowser()) {
      window.dispatchEvent(new Event(PROFILE_REFRESH_EVENT));
    }

    return profile;
  })();

  try {
    return await inFlightProfilePromise;
  } finally {
    // Clear the lock so the next deliberate call (polling tick, user action)
    // triggers a fresh fetch rather than returning a stale cached Promise.
    inFlightProfilePromise = null;
  }
}

/** Alias for onboarding completion — forces a live profile re-fetch. */
export async function refreshUserProfile(): Promise<ProfileResponse | null> {
  return fetchSellerProfile();
}

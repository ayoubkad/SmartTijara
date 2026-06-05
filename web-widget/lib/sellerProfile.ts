import api, {
  ProfileResponse,
  WhatsAppProvisioningStatus,
  authStorage,
} from '@/lib/api';

/** Dispatched after a successful profile fetch so layout guards can re-evaluate live state. */
export const PROFILE_REFRESH_EVENT = 'smarttijara:profile-refresh';

const WHATSAPP_STATUS_CACHE_KEY = 'seller_whatsapp_status';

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
 */
export async function fetchSellerProfile(): Promise<ProfileResponse | null> {
  if (!authStorage.getToken()) {
    return null;
  }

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
}

/** Alias for onboarding completion — forces a live profile re-fetch. */
export async function refreshUserProfile(): Promise<ProfileResponse | null> {
  return fetchSellerProfile();
}

import axios from 'axios';
import api, {
  ProfileResponse,
  WhatsAppProvisioningStatus,
  type SessionSnapshot,
  authStorage,
  AUTH_SESSION_CHANGE_EVENT,
} from '@/lib/api';

/** Carries the fetched profile so consumers do not fetch it again. */
export const PROFILE_REFRESH_EVENT = 'smarttijara:profile-refresh';
export interface ProfileRefreshDetail {
  profile: ProfileResponse;
  sellerId: string;
  generation: number;
}

const WHATSAPP_STATUS_CACHE_KEY = 'seller_whatsapp_status';
const PROFILE_SNAPSHOT_CACHE_KEY = 'seller_profile_snapshot';
const PROFILE_CACHE_MS = 1_000;

interface ProfileEntry {
  session: SessionSnapshot;
  profile: ProfileResponse | null;
  fetchedAt: number;
  promise: Promise<ProfileResponse | null> | null;
  controller: AbortController | null;
  refreshPending: boolean;
  notify: boolean;
}

const entries = new Map<string, ProfileEntry>();

function isBrowser(): boolean {
  return typeof window !== 'undefined';
}

function sessionKey(session: SessionSnapshot): string {
  return `${session.generation}:${session.sellerId}`;
}

if (isBrowser()) {
  window.addEventListener(AUTH_SESSION_CHANGE_EVENT, () => {
    for (const entry of entries.values()) entry.controller?.abort();
    entries.clear();
    sessionStorage.removeItem(WHATSAPP_STATUS_CACHE_KEY);
    sessionStorage.removeItem(PROFILE_SNAPSHOT_CACHE_KEY);
  });
}

export function cacheProfileSnapshot(profile: ProfileResponse | null): void {
  if (!isBrowser() || !profile || typeof sessionStorage === 'undefined') return;
  try {
    const session = authStorage.getSessionSnapshot();
    sessionStorage.setItem(PROFILE_SNAPSHOT_CACHE_KEY, JSON.stringify({
      profile,
      sellerId: session.sellerId,
      generation: session.generation,
    }));
  } catch {}
}

/** Synchronous Stale-While-Revalidate profile snapshot for instant initial rendering without skeleton flashes. */
export function getCachedSellerProfile(): ProfileResponse | null {
  if (!isBrowser() || typeof authStorage?.getSessionSnapshot !== 'function') return null;
  const session = authStorage.getSessionSnapshot();
  if (!session.token || !session.sellerId) return null;
  const inMemory = entries.get(sessionKey(session))?.profile;
  if (inMemory && inMemory.id === session.sellerId) return inMemory;
  if (typeof sessionStorage === 'undefined') return null;
  try {
    const cached = JSON.parse(sessionStorage.getItem(PROFILE_SNAPSHOT_CACHE_KEY) ?? 'null');
    return cached?.sellerId === session.sellerId && cached?.generation === session.generation
      ? (cached.profile as ProfileResponse)
      : null;
  } catch {
    return null;
  }
}

export function isWhatsAppReady(status: WhatsAppProvisioningStatus | null | undefined): boolean {
  return status === 'READY';
}

export function cacheWhatsAppStatus(status: WhatsAppProvisioningStatus | null): void {
  if (!isBrowser() || !status) return;
  const session = authStorage.getSessionSnapshot();
  sessionStorage.setItem(WHATSAPP_STATUS_CACHE_KEY, JSON.stringify({
    status, sellerId: session.sellerId, generation: session.generation,
  }));
}

export function getCachedWhatsAppStatus(): WhatsAppProvisioningStatus | null {
  if (!isBrowser()) return null;
  try {
    const cached = JSON.parse(sessionStorage.getItem(WHATSAPP_STATUS_CACHE_KEY) ?? 'null');
    const session = authStorage.getSessionSnapshot();
    return cached?.sellerId === session.sellerId && cached?.generation === session.generation
      ? cached.status : null;
  } catch {
    return null;
  }
}

/** A state change during a read requires one subsequent authoritative read. */
export function invalidateSellerProfileCache(): void {
  const entry = entries.get(sessionKey(authStorage.getSessionSnapshot()));
  if (!entry) return;
  entry.fetchedAt = 0;
  entry.profile = null;
  if (entry.promise) entry.refreshPending = true;
}

function notifyProfile(entry: ProfileEntry, profile: ProfileResponse): void {
  if (isBrowser() && entry.notify && authStorage.isCurrentSession(entry.session)) {
    const detail: ProfileRefreshDetail = {
      profile, sellerId: profile.id, generation: entry.session.generation,
    };
    window.dispatchEvent(new CustomEvent<ProfileRefreshDetail>(PROFILE_REFRESH_EVENT, { detail }));
  }
}

function waitForProfile(promise: Promise<ProfileResponse | null>, signal?: AbortSignal): Promise<ProfileResponse | null> {
  if (!signal) return promise;
  if (signal.aborted) return Promise.reject(new axios.CanceledError());
  // Cancelling one consumer must not cancel the shared request needed by other consumers.
  return new Promise((resolve, reject) => {
    const cancel = () => {
      signal.removeEventListener('abort', cancel);
      reject(new axios.CanceledError());
    };
    signal.addEventListener('abort', cancel, { once: true });
    promise.then(resolve, reject).finally(() => signal.removeEventListener('abort', cancel));
  });
}

/** Shared, session-scoped authoritative profile read with a one-second cache. */
export function fetchSellerProfile(
  notify = true,
  options: { force?: boolean; signal?: AbortSignal } = {},
): Promise<ProfileResponse | null> {
  if (typeof authStorage?.getSessionSnapshot !== 'function') return Promise.resolve(null);
  const session = authStorage.getSessionSnapshot();
  if (!session.token || !session.sellerId) return Promise.resolve(null);
  if (options.signal?.aborted) return Promise.reject(new axios.CanceledError());

  const key = sessionKey(session);
  let entry = entries.get(key);
  if (!entry) {
    entry = { session, profile: null, fetchedAt: 0, promise: null, controller: null, refreshPending: false, notify: false };
    entries.set(key, entry);
  }
  if (entry.promise) {
    entry.notify ||= notify;
    if (options.force) entry.refreshPending = true;
    return waitForProfile(entry.promise, options.signal);
  }
  if (!options.force && entry.profile && Date.now() - entry.fetchedAt < PROFILE_CACHE_MS) {
    return waitForProfile(Promise.resolve(entry.profile), options.signal);
  }

  entry.notify = notify;
  entry.controller = new AbortController();
  const currentEntry = entry;
  entry.promise = (async () => {
    let profile: ProfileResponse | null;
    do {
      currentEntry.refreshPending = false;
      if (!api?.get) return null;
      const response = await api.get<ProfileResponse>('/api/auth/profile', {
        headers: { 'Cache-Control': 'no-cache', Pragma: 'no-cache' },
        signal: currentEntry.controller!.signal,
      });
      profile = response.data ?? null;
      if (!authStorage.isCurrentSession(session) || profile?.id !== session.sellerId) return null;
    } while (currentEntry.refreshPending);

    if (profile?.name) authStorage.setSession(session.token!, session.sellerId!, profile.name);
    if (profile?.whatsappStatus) cacheWhatsAppStatus(profile.whatsappStatus);
    if (profile) cacheProfileSnapshot(profile);
    currentEntry.profile = profile;
    currentEntry.fetchedAt = Date.now();
    if (profile) notifyProfile(currentEntry, profile);
    return profile;
  })().finally(() => {
    currentEntry.promise = null;
    currentEntry.controller = null;
    currentEntry.notify = false;
  });
  return waitForProfile(entry.promise, options.signal);
}

/** Alias for onboarding completion — forces a live profile re-fetch. */
export async function refreshUserProfile(): Promise<ProfileResponse | null> {
  return fetchSellerProfile(true, { force: true });
}

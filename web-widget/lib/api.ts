import axios, {
  AxiosError,
  InternalAxiosRequestConfig,
  AxiosResponse,
} from 'axios';

// ─── Auth Storage ────────────────────────────────────────────────────────────

const TOKEN_KEY = 'token';
const SELLER_ID_KEY = 'sellerId';
const SELLER_NAME_KEY = 'seller_name';

export const authStorage = {
  getToken: (): string | null =>
      typeof window !== 'undefined' ? localStorage.getItem(TOKEN_KEY) : null,

  getSellerId: (): string | null =>
      typeof window !== 'undefined' ? localStorage.getItem(SELLER_ID_KEY) : null,

  setSession: (token: string, sellerId: string, name?: string): void => {
    localStorage.setItem(TOKEN_KEY, token);
    localStorage.setItem(SELLER_ID_KEY, sellerId);
    if (name) {
      localStorage.setItem(SELLER_NAME_KEY, name);
    }
  },

  clearSession: (): void => {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(SELLER_ID_KEY);
    localStorage.removeItem(SELLER_NAME_KEY);
  },
};

// ─── Types ───────────────────────────────────────────────────────────────────

export type WhatsAppProvisioningStatus =
    | 'PENDING'
    | 'PROVISIONING'
    | 'READY'
    | 'FAILED';

export interface RegisterRequest {
  name: string;       // required — pas optionnel
  email: string;
  password: string;
  personalPhone: string;
}

export interface RegisterResponse {
  token: string;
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
  token: string;
  sellerId: string;
  name: string;
}

export interface WhatsAppOnboardingResponse {
  status: WhatsAppProvisioningStatus;
  qrCodeBase64: string | null;
  detail: string | null;
}

export interface ProfileResponse {
  id: string;
  name: string;
  email: string;
  personalPhone: string;
  plan: 'FREE' | 'STARTER' | 'PRO';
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

// ─── Axios Instance ──────────────────────────────────────────────────────────

const api = axios.create({
  baseURL: process.env.NEXT_PUBLIC_API_URL ?? 'http://localhost:8080',
  withCredentials: true,
  timeout: 10_000,                          // évite les requêtes qui pendent
  headers: {
    'Content-Type': 'application/json',
  },
});

// ─── Request Interceptor ─────────────────────────────────────────────────────

api.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  if (!config.headers.Authorization) {
    const token = authStorage.getToken();
    if (token) {
      config.headers.Authorization = `Bearer ${token}`;
    }
  }
  return config;
  // pas de error handler → Axios propage l'erreur naturellement
});

// ─── Response Interceptor ────────────────────────────────────────────────────

/** 401 sur login/register = identifiants invalides : laisser la page gérer l'erreur (pas de reload). */
function isCredentialAuthRequest(url: string | undefined): boolean {
  if (!url) return false;
  return url.includes('/api/auth/login') || url.includes('/api/auth/register');
}

api.interceptors.response.use(
    (response: AxiosResponse) => response,
    (error: AxiosError<ProblemDetail>) => {
      if (error.response?.status === 401) {
        const requestUrl = error.config?.url;
        if (!isCredentialAuthRequest(requestUrl)) {
          authStorage.clearSession();
          if (typeof window !== 'undefined') {
            window.location.href = '/auth/login';
          }
        }
      }
      return Promise.reject(error);
    }
);

export default api;

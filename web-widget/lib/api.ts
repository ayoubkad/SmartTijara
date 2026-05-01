import axios, { AxiosError, InternalAxiosRequestConfig } from 'axios';

export interface RegisterRequest {
  name?: string;
  email?: string;
  password?: string;
}

export interface RegisterResponse {
  token: string;
  sellerId: string;
  name: string;
  qrCodeBase64: string | null;
  whatsappProvisioningStatus: WhatsAppProvisioningStatus;
  registrationMessage: string;
}

export type WhatsAppProvisioningStatus = 'PENDING' | 'PROVISIONING' | 'READY' | 'FAILED';

export interface WhatsAppOnboardingResponse {
  status: WhatsAppProvisioningStatus;
  qrCodeBase64: string | null;
  detail: string | null;
}

export interface ProblemDetail {
  status?: number;
  code?: string;
  detail: string;
  type?: string;
  title?: string;
  instance?: string;
}

const api = axios.create({
  baseURL: process.env.NEXT_PUBLIC_API_URL ?? 'http://localhost:8080',
  withCredentials: true,
  headers: {
    'Content-Type': 'application/json',
  },
});

api.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    if (!config.headers.Authorization && typeof window !== 'undefined') {
      const token = window.localStorage.getItem('token');
      if (token) {
        config.headers.Authorization = `Bearer ${token}`;
      }
    }
    return config;
  },
  (error: AxiosError) => {
    return Promise.reject(error);
  }
);

export default api;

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
  qrCodeBase64: string;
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
  headers: {
    'Content-Type': 'application/json',
  },
});

api.interceptors.request.use(
  (config: InternalAxiosRequestConfig) => {
    if (typeof window !== 'undefined') {
      const token = localStorage.getItem('token');
      if (token && config.headers) {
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

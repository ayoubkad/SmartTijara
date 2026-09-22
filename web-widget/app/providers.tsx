'use client';

import ToastHost from '@/components/ToastHost';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ReactNode, useState, useEffect } from 'react';
import { setupAxiosInterceptors } from '@/lib/api';

export function Providers({ children }: { children: ReactNode }) {
  const [queryClient] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            staleTime: 10 * 60 * 1000,
            gcTime: 30 * 60 * 1000,
            refetchOnWindowFocus: false,
            retry: (failureCount, error) => {
              const status = (error as { response?: { status?: number } }).response?.status;
              // Auth and validation failures cannot recover by retrying and only add latency.
              // 429 reads already have a bounded, Retry-After-aware retry in Axios.
              return ![400, 401, 403, 404, 429].includes(status ?? 0) && failureCount < 2;
            },
            retryDelay: (attempt) => Math.min(1_000 * 2 ** attempt, 8_000),
          },
        },
      })
  );

  useEffect(() => {
    // FIX[5]: enregistrement de l'intercepteur 401 côté client uniquement
    setupAxiosInterceptors();
  }, []);

  return (
    <QueryClientProvider client={queryClient}>
      {children}
      <ToastHost />
    </QueryClientProvider>
  );
}

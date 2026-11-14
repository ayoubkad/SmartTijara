'use client';

import ToastHost from '@/components/ToastHost';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ReactNode, useState, useEffect } from 'react';
import { setupAxiosInterceptors } from '@/lib/api';
import { I18nProvider, type Locale } from '@/lib/i18n';
import { ThemeProvider } from '@/lib/theme';

export function Providers({ children, initialLocale = 'ar' }: { children: ReactNode; initialLocale?: Locale }) {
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
    <ThemeProvider>
      <I18nProvider initialLocale={initialLocale}><QueryClientProvider client={queryClient}>
        {children}
        <ToastHost />
      </QueryClientProvider></I18nProvider>
    </ThemeProvider>
  );
}

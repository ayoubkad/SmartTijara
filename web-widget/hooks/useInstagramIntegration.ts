'use client';

import { useQuery } from '@tanstack/react-query';
import api from '@/lib/api';
import type { InstagramIntegration } from '@/lib/instagramIntegration';
import { useAuthSession } from './useAuthSession';

export function useInstagramIntegration() {
  const session = useAuthSession();
  return useQuery({
    queryKey: ['settings', 'instagram', session.sellerId, session.generation],
    queryFn: async ({ signal }) => (await api.get<InstagramIntegration>('/api/integrations/instagram', { signal })).data,
    enabled: !!session.sellerId,
    staleTime: 5_000,
    refetchInterval: 60_000,
    refetchOnWindowFocus: true,
    retry: 1,
  });
}

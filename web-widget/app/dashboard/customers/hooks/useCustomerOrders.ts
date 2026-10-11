'use client';

import { useQuery } from '@tanstack/react-query';
import { useAuthSession } from '@/hooks/useAuthSession';
import { authStorage, getCustomerOrders } from '@/lib/api';
import { customerOrderQueryKey } from '@/lib/customerOrders';

export function useCustomerOrders(conversationId: string) {
  const session = useAuthSession();
  return useQuery({
    queryKey: customerOrderQueryKey(session, conversationId),
    queryFn: async ({ signal }) => {
      const orders = await getCustomerOrders({ conversationId, signal });
      // A completed request from a replaced session must never populate its cache.
      if (signal.aborted || !authStorage.isCurrentSession(session)) throw new Error('Order history request superseded');
      return orders;
    },
    enabled: !!conversationId && !!session.sellerId && !!session.token,
    staleTime: 5_000,
    refetchInterval: 10_000,
  });
}

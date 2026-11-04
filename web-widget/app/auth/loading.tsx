'use client';

import { useI18n } from '@/lib/i18n';
import { Loader2 } from 'lucide-react';

export default function AuthLoading() {
  const { t: translate } = useI18n();
  return (
    <div className="auth-experience auth-loading" role="status">
      <div className="flex items-center gap-3 text-sm">
        <Loader2 size={20} className="animate-spin" aria-hidden="true" />
        {translate('auth.loading')}</div>
    </div>
  );
}

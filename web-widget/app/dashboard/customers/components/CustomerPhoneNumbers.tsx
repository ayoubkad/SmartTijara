'use client';

import { useI18n } from '@/lib/i18n';
import { Copy } from 'lucide-react';
import { OrderDTO } from '@/lib/api';
import { getContactPhone, type ContactPhone } from '@/lib/customerContact';
import { toastError, toastSuccess } from '@/lib/appToast';

export function CustomerPhoneNumbers({
  channel = 'WHATSAPP',
  whatsappPhone,
  deliveryOrder,
  isLoading = false,
  isError = false,
}: {
  channel?: 'WHATSAPP' | 'INSTAGRAM';
  whatsappPhone: string | null | undefined;
  deliveryOrder?: OrderDTO;
  isLoading?: boolean;
  isError?: boolean;
}) {
  const { t } = useI18n();
  const whatsapp = channel === 'INSTAGRAM' ? null : getContactPhone(whatsappPhone);
  const delivery = getContactPhone(deliveryOrder?.deliveryPhone);
  const copyPhone = async (phone: ContactPhone) => {
    try {
      await navigator.clipboard.writeText(phone.canonical);
      toastSuccess("customers.ui.numero_de_telephone_copie");
    } catch {
      toastError("customers.ui.impossible_de_copier_le_numero");
    }
  };
  const rows = [
    ...(channel === 'INSTAGRAM' ? [] : [{ label: t("customers.ui.numero_whatsapp"), phone: whatsapp, missing: t("customers.ui.non_renseigne"), busy: false }]),
    {
      label: t("customers.ui.telephone_de_livraison"),
      phone: delivery,
      missing: isLoading ? t("customers.ui.chargement") : isError ? t("customers.ui.indisponible") : t("customers.ui.non_renseigne"),
      busy: isLoading && !deliveryOrder,
    },
  ];

  return (
    <dl className="space-y-3 text-sm">
      {rows.map((row) => (
        <div key={row.label}>
          <dt className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 text-xs text-muted-foreground">
            <bdi>{row.label}</bdi>
            {row.label === t("customers.ui.telephone_de_livraison") && deliveryOrder && (
              <bdi>{t("customers.ui.derniere_commande")}</bdi>
            )}
          </dt>
          <dd aria-busy={row.busy}
            className="mt-1 flex min-h-11 items-center justify-between gap-2 rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-white/[0.04] py-1 ps-3 pe-1">
            <span className={`min-w-0 flex-1 tabular-nums text-start ${row.phone ? 'font-medium text-slate-900 dark:text-slate-100 whitespace-nowrap' : 'text-slate-500 dark:text-slate-300'}`}>
              {row.phone ? (
                <span dir="ltr" className="inline-block whitespace-nowrap tabular-nums [unicode-bidi:isolate]">{row.phone.display}</span>
              ) : (
                row.missing
              )}
            </span>
            {row.phone && (
              <button type="button" onClick={() => void copyPhone(row.phone!)}
                aria-label={row.label === t("customers.ui.numero_whatsapp") ? t("customers.ui.copier_le_numero_whatsapp") : t("customers.ui.copier_le_telephone_de_livraison")}
                className="flex h-11 w-11 shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primaire">
                <Copy className="h-4 w-4" aria-hidden="true" />
              </button>
            )}
          </dd>
        </div>
      ))}
    </dl>
  );
}

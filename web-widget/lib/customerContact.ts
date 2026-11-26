import { normalizePersonalPhone } from './phone';

export interface ContactPhone {
  canonical: string;
  display: string;
}

/** Display a phone number without exposing WhatsApp addressing metadata. */
export function getContactPhone(rawPhone: string | null | undefined): ContactPhone | null {
  if (!rawPhone?.trim()) return null;
  let source = rawPhone.trim();
  if (source.includes('@')) {
    const jid = source.match(/^([0-9]+)(?::[0-9]+)?@(s\.whatsapp\.net|c\.us)$/i);
    if (!jid) return null;
    source = jid[1];
  }
  if (!/^\+?[0-9\s().-]+$/.test(source)) return null;
  const digits = normalizePersonalPhone(source.replace(/^00/, '+'));
  if (digits.length < 10 || digits.length > 15) return null;
  const canonical = `+${digits}`;
  const moroccan = digits.match(/^212([5-7])([0-9]{2})([0-9]{2})([0-9]{2})([0-9]{2})$/);
  return {
    canonical,
    display: moroccan
      ? `+212 ${moroccan[1]} ${moroccan[2]} ${moroccan[3]} ${moroccan[4]} ${moroccan[5]}`
      : canonical,
  };
}

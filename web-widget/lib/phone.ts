export function normalizePhone(rawPhone: string) {
  const digits = rawPhone.replace(/[^0-9]/g, '');
  if (digits.startsWith('0') && digits.length >= 9) {
    return `212${digits.slice(1)}`;
  }
  if (digits.length === 9 && (digits.startsWith('6') || digits.startsWith('7'))) {
    return `212${digits}`;
  }
  return digits;
}

/** Personal account phone follows the gateway's Moroccan storage normalization. */
export function normalizePersonalPhone(rawPhone: string): string {
  let digits = rawPhone.replace(/[^0-9]/g, '');
  if (digits.startsWith('00212')) {
    digits = `212${digits.slice(5).replace(/^0+/, '')}`;
  } else if (digits.startsWith('2120') && digits.length === 13) {
    digits = `212${digits.slice(4)}`;
  }
  if (digits.startsWith('0') && digits.length === 10) {
    return `212${digits.slice(1)}`;
  }
  if (digits.length === 9 && ['5', '6', '7'].includes(digits[0])) {
    return `212${digits}`;
  }
  return digits;
}

/** Reuses PhoneNumberUtils.isValid: normalized phone contains 10–15 digits. */
export function isValidPersonalPhone(rawPhone: string): boolean {
  const normalized = normalizePersonalPhone(rawPhone);
  return normalized.length >= 10 && normalized.length <= 15;
}

export function maskPhone(phone: string) {
  if (!phone || phone.length <= 4) {
    return phone || 'Unknown customer';
  }
  return `Client • ${phone.slice(-4)}`;
}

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

export function maskPhone(phone: string) {
  if (!phone || phone.length <= 4) {
    return phone || 'Unknown customer';
  }
  return `Client • ${phone.slice(-4)}`;
}

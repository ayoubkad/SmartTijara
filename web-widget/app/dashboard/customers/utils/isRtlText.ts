const RTL_REGEX = /[\u0590-\u08FF]/;

export function isRtlText(value: string | null | undefined): boolean {
  if (!value) {
    return false;
  }
  return RTL_REGEX.test(value);
}

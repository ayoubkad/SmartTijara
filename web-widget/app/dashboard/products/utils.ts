import { translate } from '@/lib/i18n';

/** Built-in category values are stable API values; custom merchant categories stay verbatim. */
export function productCategoryLabel(category: string | null | undefined, t = translate): string {
  switch (category) {
    case 'General': return t('products.category.general');
    case 'Fashion': return t('products.category.fashion');
    case 'Electronics': return t('products.category.electronics');
    case 'Home': return t('products.category.home');
    default: return category || translate('products.category.general');
  }
}

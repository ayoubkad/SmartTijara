"""Small language helpers for the existing catalog search, never catalog data.

Aliases can resolve only to categories that actually exist for the seller.
They do not supply product properties, prices, stock, or product identities.
"""
import re
import unicodedata
from typing import Iterable, Optional


class CatalogSearchUnavailable(RuntimeError):
    """Relational catalog lookup failed; this is not an empty inventory."""


def normalize_catalog_text(value: str) -> str:
    value = re.sub(r"(?<=[\u0600-\u06ff])(?=[A-Za-z0-9])|(?<=[A-Za-z0-9])(?=[\u0600-\u06ff])", " ", value or "")
    value = "".join(char for char in unicodedata.normalize("NFKD", value.lower())
                    if not unicodedata.combining(char) and char != "ـ")
    return " ".join(re.sub(r"[^\w]+", " ", value, flags=re.UNICODE).replace("_", " ").split())


_CATEGORY_FAMILIES = (
    ("femme", "femmes", "women", "womens", "woman", "mode femme", "modefemme", "نسائية", "نسائي", "نساء", "النساء", "عيالات", "العيالات", "l3yalat", "3yalat", "khatibti", "خطيبتي"),
    ("homme", "hommes", "men", "mens", "mode homme", "رجالي", "رجال", "الرجال", "rjal"),
    ("informatique", "computer", "computers", "pc", "gaming", "ssd", "ordinateur", "ordinateurs", "حاسوب", "حواسيب", "بيسي"),
    ("electronique", "electronics", "electroniques", "الكترونيات", "الالكترونيات", "هاتف", "هواتف", "تليفون", "تيليفونات", "telephones", "telephone", "phones", "phone"),
    ("beaute", "beauty", "cosmetique", "cosmetics", "parfum", "parfums", "deodorant", "تجميل", "عطر", "عطور"),
    ("maison", "home", "meuble", "meubles", "منزل", "دار", "الدار"),
    ("sport", "sports", "رياضة", "رياضية", "رياضي"),
    ("cadeau", "cadeaux", "gift", "gifts", "هدية", "هدايا"),
)


def _contains_alias(text: str, alias: str) -> bool:
    alias = normalize_catalog_text(alias)
    if f" {alias} " in f" {text} ":
        return True
    if " " not in alias and re.search(r"[\u0600-\u06ff]", alias):
        return any(token in {prefix + alias for prefix in ("و", "ف", "ب", "ل", "ك", "ال", "فال", "بال", "وال", "لل")}
                   for token in text.split())
    return False


def _families(text: str) -> set[int]:
    normalized = normalize_catalog_text(text)
    return {index for index, aliases in enumerate(_CATEGORY_FAMILIES)
            if any(_contains_alias(normalized, alias) for alias in aliases)}


def resolve_catalog_categories(categories: Iterable[str], query: str, category: Optional[str] = None) -> list[str]:
    categories = list(categories)
    if category:
        normalized = normalize_catalog_text(category)
        exact = [candidate for candidate in categories if normalize_catalog_text(candidate) == normalized]
        if exact:
            return exact
        literal = [candidate for candidate in categories if normalized and normalized in normalize_catalog_text(candidate)]
        if literal:
            return literal
    requested = _families(category or query)
    return [candidate for candidate in categories if requested & _families(candidate)]


_BROWSE_PHRASES = (
    "show me what you have", "show your products", "browse", "catalogue", "catalog",
    "montre moi ce que vous avez", "montrez moi vos produits", "que vendez vous", "qu est ce que vous vendez",
    "شنو كتبيعو", "اش كتبيعو", "اش تبيعو", "وريني شنو عندك", "وريني شنو عندكم",
    "عطيني داكشي لي عندك", "عطيني داكشي اللي عندك", "عطيني داكشي لي عندكم",
    "عرض المنتجات", "ارني المنتجات", "ماذا تبيعون", "عرض ما لديكم",
    "werini chno 3ndkom", "werini chno 3andkom", "chno katbi3o",
)


def is_catalog_browse_query(query: str) -> bool:
    normalized = normalize_catalog_text(query)
    if any(_contains_alias(normalized, phrase) for phrase in _BROWSE_PHRASES):
        return True
    # Context is necessary: AXE alone remains a possible product brand.
    return bool(re.search(r"\b(?:ach|ash|axe|chno|shno)\s+(?:ka?t?bi3o|ttbi3o|katbi3ou|tbi3o)\b", normalized))


def is_general_catalog_browse_query(query: str) -> bool:
    """A question about what the shop sells must survive provider rewrites."""
    normalized = normalize_catalog_text(query)
    phrases = ("what do you sell", "que vendez vous", "qu est ce que vous vendez",
               "شنو كتبيعو", "اش كتبيعو", "اش تبيعو", "ماذا تبيعون", "chno katbi3o")
    return any(_contains_alias(normalized, phrase) for phrase in phrases) or bool(
        re.search(r"\b(?:ach|ash|axe|chno|shno)\s+(?:ka?t?bi3o|ttbi3o|katbi3ou|tbi3o)\b", normalized))


def has_catalog_discovery_intent(query: str) -> bool:
    return is_catalog_browse_query(query) or is_catalog_lowest_price_query(query) or bool(_families(query))


_LOWEST_PRICE_PHRASES = (
    "moins cher", "moins chere", "lowest price", "least expensive", "cheapest",
    "ارخص", "الارخص", "arkhas", "arkhass",
)


def is_catalog_lowest_price_query(query: str) -> bool:
    normalized = normalize_catalog_text(query)
    return any(_contains_alias(normalized, phrase) for phrase in _LOWEST_PRICE_PHRASES)


_SEARCH_STOPWORDS = frozenset("""
    عندكم عندك شنو اش واش عطيني وريني بغيت شي ليا ديال ديالو ف في من مع
    chno shno ach ash wach wash 3ndkom 3andkom andkom bghit baghi lia dyal f fi
    montre montrez moi les le la des du de un une vous avez avezvous est ce que
    show me your the a an do you have please
""".split())


def catalog_keyword_query(query: str, strip_price_intent: bool = False) -> str:
    normalized = normalize_catalog_text(query)
    generic_words = frozenset()
    if strip_price_intent:
        for phrase in _LOWEST_PRICE_PHRASES:
            normalized = re.sub(r"(?<!\w)" + re.escape(phrase) + r"(?!\w)", " ", normalized)
        generic_words = frozenset("حاجة شي شيء فهاد هاد الفئة categorie category cette this thing item produit produits product products".split())
    tokens = [token for token in normalized.split() if token not in _SEARCH_STOPWORDS and token not in generic_words]
    return " ".join(tokens)

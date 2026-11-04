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
    ("electronique", "electronics", "electroniques", "الكترونيات", "الالكترونيات"),
    ("هاتف", "هواتف", "تليفون", "تيليفونات", "telephones", "telephone", "phones", "phone"),
    ("beaute", "beauty", "cosmetique", "cosmetics", "تجميل"),
    ("parfum", "parfums", "deodorant", "عطر", "عطور"),
    ("maison", "home", "منزل", "دار", "الدار"),
    ("meuble", "meubles"),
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


_CONTEXT_ALIASES = frozenset({"gaming", "ssd", "deodorant", "khatibti", "خطيبتي"})


def _category_identity(value: str) -> tuple[str, str | int]:
    """Only complete configured labels are equivalent, never shared modifiers."""
    normalized = normalize_catalog_text(value)
    for index, aliases in enumerate(_CATEGORY_FAMILIES):
        for alias in aliases:
            if alias in _CONTEXT_ALIASES:
                continue
            if normalized == normalize_catalog_text(alias) or (
                " " not in normalized and _contains_alias(normalized, alias)
            ):
                return "family", index
    return "label", normalized


def resolve_catalog_categories(categories: Iterable[str], query: str, category: Optional[str] = None) -> list[str]:
    categories = sorted({value for value in categories or () if value and value.strip()},
                        key=lambda value: (normalize_catalog_text(value), value))
    term = category if category and category.strip() else query
    normalized = normalize_catalog_text(term)
    if not normalized:
        return []
    identity = _category_identity(term)
    exact = [candidate for candidate in categories if _category_identity(candidate) == identity]
    if exact:
        return exact
    if category:
        # A unique partial label is useful; a broad alias or ambiguous prefix
        # must not merge distinct categories such as Home and Home Security.
        if identity[0] == "family":
            return []
        partial = [candidate for candidate in categories
                   if normalize_catalog_text(candidate).startswith(normalized) and len(normalized) >= 3]
        identities = {_category_identity(candidate) for candidate in partial}
        return [candidate for candidate in categories if _category_identity(candidate) in identities] if len(identities) == 1 else []
    requested = _families(query)
    return [candidate for candidate in categories if requested & _families(candidate)]


def customer_category_constraint(categories: Iterable[str], query: str,
                                 hint: Optional[str] = None) -> Optional[list[str]]:
    """None means a hint; [] means an evidenced category absent from this seller.

    The caller supplies original customer text, never Gemini's rewritten query.
    Recognize category-only requests and explicit restriction cues. Product names
    containing Home/PC/Sport alone are not evidence of a category restriction.
    """
    categories = list(categories)
    normalized = normalize_catalog_text(query)
    labels = set(categories) | {alias for family in _CATEGORY_FAMILIES for alias in family
                                if alias not in _CONTEXT_ALIASES}
    if hint and hint.strip():
        labels.add(hint)
    request_words = frozenset("""
        show browse catalog catalogue products product category categorie produits produit
        montre montrez uniquement seulement only just categories categorie
        وريني عرض ارني غير فقط حصريا المنتجات منتجات منتوجات المنتوجات الصنف صنف الفئة فئة
        in dans en and et ou or و او في ف ديال under below budget max maximum mad dh
        price prix moins cher chere jusqu a avec je cherche اقل من درهم حتى تحت
    """.split())
    matches = [label for label in labels if label and _contains_alias(normalized, label)]
    # Preserve the whole label: 'Maison de jardin' is not a request for Maison.
    longest = [label for label in matches if not any(
        normalize_catalog_text(label) != normalize_catalog_text(other)
        and _contains_alias(normalize_catalog_text(other), label) for other in matches
    )]
    patterns = {}
    remainder = catalog_keyword_query(query)
    for label in longest:
        alias = normalize_catalog_text(label)
        prefix = r"(?:و|ف|ب|ل|ك|ال|فال|بال|وال|لل)?" if " " not in alias and re.search(r"[\u0600-\u06ff]", alias) else ""
        patterns[label] = prefix + re.escape(alias)
        remainder = re.sub(r"(?<!\w)" + patterns[label] + r"(?!\w)", " ", remainder)
    # Remove amounts only with a budget cue. A bare number may be part of a
    # product identity (Home 3000), not permission to restrict its category.
    remainder = re.sub(
        r"\b(?:under|below|budget|max|maximum|moins|اقل|حتى|تحت)\s+\d+(?:\s+\d{1,2})?(?:\s*(?:mad|dh|درهم))?\b",
        " ", remainder,
    )
    category_only = all(word in request_words for word in remainder.split())
    resolved = set()
    evidenced = False
    for label in longest:
        qualified = re.search(
            r"\b(?:category|categorie|categories|صنف|فئة|الفئة|in|dans|في)\s+" + patterns[label] + r"(?!\w)", normalized
        ) or re.search(r"(?<!\w)" + patterns[label] + r"\s+(?:products|produits|منتجات|المنتجات)\b", normalized)
        if not category_only and not qualified:
            continue
        evidenced = True
        resolved.update(resolve_catalog_categories(categories, "", label))
    return sorted(resolved, key=lambda value: (normalize_catalog_text(value), value)) if evidenced else None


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

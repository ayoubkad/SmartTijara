"""Small language helpers for the existing catalog search, never catalog data.

Aliases can resolve only to categories that actually exist for the seller.
They do not supply product properties, prices, stock, or product identities.
"""
from dataclasses import dataclass
import re
import unicodedata
from typing import Any, Dict, Iterable, List, Optional, Tuple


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


def _matches_non_context_alias(normalized: str, alias: str) -> bool:
    if alias in _CONTEXT_ALIASES:
        return False
    if normalized == normalize_catalog_text(alias):
        return True
    return " " not in normalized and _contains_alias(normalized, alias)


def _category_identity(value: str) -> tuple[str, str | int]:
    """Only complete configured labels are equivalent, never shared modifiers."""
    normalized = normalize_catalog_text(value)
    for index, aliases in enumerate(_CATEGORY_FAMILIES):
        if any(_matches_non_context_alias(normalized, alias) for alias in aliases):
            return "family", index
    return "label", normalized


def _unique_sorted_categories(categories: Iterable[str]) -> list[str]:
    cleaned = {value for value in categories or () if value and value.strip()}
    return sorted(cleaned, key=lambda value: (normalize_catalog_text(value), value))


def _matching_categories_by_identity(
    categories: list[str], target_identities: set[tuple[str, str | int]]
) -> list[str]:
    return [cand for cand in categories if _category_identity(cand) in target_identities]


def _resolve_partial_category(
    categories: list[str], normalized: str, identity: tuple[str, str | int]
) -> list[str]:
    # A unique partial label is useful; a broad alias or ambiguous prefix
    # must not merge distinct categories such as Home and Home Security.
    if identity[0] == "family" or len(normalized) < 3:
        return []
    identities = {
        _category_identity(cand)
        for cand in categories
        if normalize_catalog_text(cand).startswith(normalized)
    }
    return _matching_categories_by_identity(categories, identities) if len(identities) == 1 else []


def _resolve_query_family_categories(categories: list[str], query: str) -> list[str]:
    requested = _families(query)
    return [cand for cand in categories if requested & _families(cand)]


def resolve_catalog_categories(
    categories: Iterable[str], query: str, category: Optional[str] = None
) -> list[str]:
    clean_categories = _unique_sorted_categories(categories)
    term = category.strip() if category and category.strip() else query
    normalized = normalize_catalog_text(term)
    if not normalized:
        return []
    identity = _category_identity(term)
    exact = _matching_categories_by_identity(clean_categories, {identity})
    if exact:
        return exact
    if category:
        return _resolve_partial_category(clean_categories, normalized, identity)
    return _resolve_query_family_categories(clean_categories, query)


_CATEGORY_REQUEST_WORDS = frozenset("""
    show browse catalog catalogue products product category categorie produits produit
    montre montrez uniquement seulement only just categories categorie
    وريني عرض ارني غير فقط حصريا المنتجات منتجات منتوجات المنتوجات الصنف صنف الفئة فئة
    in dans en and et ou or و او في ف ديال under below budget max maximum mad dh
    price prix moins cher chere jusqu a avec je cherche اقل من درهم حتى تحت
""".split())

_BUDGET_CUE_RE = re.compile(
    r"\b(?:under|below|budget|max|maximum|moins|اقل|حتى|تحت)\s+\d+(?:\s+\d{1,2})?(?:\s*(?:mad|dh|درهم))?\b"
)


def _candidate_category_labels(categories: list[str], hint: Optional[str]) -> set[str]:
    labels = set(categories) | {
        alias for family in _CATEGORY_FAMILIES for alias in family if alias not in _CONTEXT_ALIASES
    }
    if hint and hint.strip():
        labels.add(hint)
    return labels


def _is_subsumed_label(label: str, matches: list[str]) -> bool:
    norm_label = normalize_catalog_text(label)
    return any(
        norm_label != normalize_catalog_text(other) and _contains_alias(normalize_catalog_text(other), label)
        for other in matches
    )


def _longest_matched_labels(normalized: str, labels: set[str]) -> list[str]:
    matches = [label for label in labels if label and _contains_alias(normalized, label)]
    # Preserve the whole label: 'Maison de jardin' is not a request for Maison.
    return [label for label in matches if not _is_subsumed_label(label, matches)]


def _label_regex_pattern(label: str) -> str:
    alias = normalize_catalog_text(label)
    is_single_arabic = " " not in alias and bool(re.search(r"[\u0600-\u06ff]", alias))
    prefix = r"(?:و|ف|ب|ل|ك|ال|فال|بال|وال|لل)?" if is_single_arabic else ""
    return prefix + re.escape(alias)


def _strip_labels_and_budget(query: str, longest: list[str]) -> tuple[dict[str, str], bool]:
    patterns: dict[str, str] = {}
    remainder = catalog_keyword_query(query)
    for label in longest:
        patterns[label] = _label_regex_pattern(label)
        remainder = re.sub(r"(?<!\w)" + patterns[label] + r"(?!\w)", " ", remainder)
    # Remove amounts only with a budget cue. A bare number may be part of a
    # product identity (Home 3000), not permission to restrict its category.
    remainder = _BUDGET_CUE_RE.sub(" ", remainder)
    category_only = all(word in _CATEGORY_REQUEST_WORDS for word in remainder.split())
    return patterns, category_only


def _is_qualified_category_mention(normalized: str, pattern: str) -> bool:
    before = re.search(r"\b(?:category|categorie|categories|صنف|فئة|الفئة|in|dans|في)\s+" + pattern + r"(?!\w)", normalized)
    if before:
        return True
    return bool(re.search(r"(?<!\w)" + pattern + r"\s+(?:products|produits|منتجات|المنتجات)\b", normalized))


def customer_category_constraint(
    categories: Iterable[str], query: str, hint: Optional[str] = None
) -> Optional[list[str]]:
    """None means a hint; [] means an evidenced category absent from this seller."""
    category_list = list(categories)
    normalized = normalize_catalog_text(query)
    longest = _longest_matched_labels(normalized, _candidate_category_labels(category_list, hint))
    patterns, category_only = _strip_labels_and_budget(query, longest)
    resolved: set[str] = set()
    evidenced = False
    for label in longest:
        if category_only or _is_qualified_category_mention(normalized, patterns[label]):
            evidenced = True
            resolved.update(resolve_catalog_categories(category_list, "", label))
    if not evidenced:
        return None
    return sorted(resolved, key=lambda value: (normalize_catalog_text(value), value))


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


_REQUEST_PHRASES = ("montre moi", "montrez moi")

_SEARCH_STOPWORDS = frozenset("""
    عندكم عندك شنو اش واش عطيني وريني بغيت شي ليا ديال ديالو ف في من مع
    chno shno ach ash wach wash 3ndkom 3andkom andkom bghit baghi lia dyal f fi
    montrez moi les le la des du de un une vous avez avezvous est ce que
    show me your the a an do you have please
""".split())

_GENERIC_PRICE_WORDS = frozenset(
    "حاجة شي شيء فهاد هاد الفئة categorie category cette this thing item produit produits product products".split()
)


def _strip_phrases(text: str, phrases: tuple[str, ...]) -> str:
    for phrase in phrases:
        text = re.sub(r"(?<!\w)" + re.escape(phrase) + r"(?!\w)", " ", text)
    return text


def catalog_keyword_query(query: str, strip_price_intent: bool = False) -> str:
    normalized = _strip_phrases(normalize_catalog_text(query), _REQUEST_PHRASES)
    generic_words = _GENERIC_PRICE_WORDS if strip_price_intent else frozenset()
    if strip_price_intent:
        normalized = _strip_phrases(normalized, _LOWEST_PRICE_PHRASES)
    excluded = _SEARCH_STOPWORDS | generic_words
    return " ".join(token for token in normalized.split() if token not in excluded)


_DEFINITE_ARABIC_PREFIXES = ("وال", "بال", "فال", "لل", "ال")
_ARABIC_SCRIPT_RE = re.compile(r"[\u0600-\u06ff]")
_LATIN_SCRIPT_RE = re.compile(r"[a-zA-Z]")

_DARIJA_COMMERCE_ALIASES: Tuple[Tuple[Tuple[str, ...], Tuple[str, ...]], ...] = (
    (("كورة", "كوره", "كرة", "كرات", "kora", "koura", "korate", "kourate"), ("ballon", "football", "كرة")),
    (
        ("سبرديلة", "سبرديله", "سبرديلات", "صباط", "حذاء", "احذية", "sbardila", "sberdila", "sebbat", "sbbat"),
        ("chaussure", "chaussures", "basket", "sneakers"),
    ),
    (("تريكو", "تريكويات", "تيشيرت", "قميص", "triko"), ("t-shirt", "tshirt", "maillot", "chemise", "pull")),
    (("سروال", "سراول", "بنطلون", "serwal", "srwal"), ("pantalon", "jean", "jogging")),
    (("صاك", "صيكان", "شكارة", "شكاره", "حقيبة", "حقائب", "sak", "chkara"), ("sac", "sacoche")),
    (("ساعة", "ساعه", "سوايع", "ساعات", "مكانة", "مكانه", "magana", "sa3a"), ("montre", "montres", "smartwatch")),
    (("كاسك", "سماعة", "سماعه", "سماعات", "ليزيات", "كيتمان", "kask", "kitman"), ("casque", "ecouteurs", "écouteurs")),
    (("نضاضر", "نظارات", "نظارة", "ndader"), ("lunettes", "lunette")),
    (("شارجور", "شاحن", "كابلي", "charjour"), ("chargeur", "cable", "câble")),
    (("ريحة", "ريحه", "عطر", "عطور", "ri7a", "riha"), ("parfum",)),
)


@dataclass(frozen=True)
class LexicalQueryPlan:
    primary_query: str
    or_query: str
    patterns: List[str]
    alias_terms: Tuple[str, ...]
    match_terms: Tuple[str, ...]
    fallback_queries: Tuple[str, ...]


def _escape_ilike_literal(value: str) -> str:
    return value.replace("%", "\\%").replace("_", "\\_")


def _arabic_stem_candidates(token: str) -> set[str]:
    stems = {token}
    for prefix in _DEFINITE_ARABIC_PREFIXES:
        if token.startswith(prefix) and len(token) - len(prefix) >= 3:
            stems.add(token[len(prefix):])
    return stems


def expand_commerce_aliases(query: str) -> List[str]:
    """Expand Moroccan Darija and Arabic commerce terms into catalog equivalents."""
    tokens = normalize_catalog_text(query).split()
    stems = {stem for token in tokens for stem in _arabic_stem_candidates(token)}
    expanded: List[str] = []
    for triggers, targets in _DARIJA_COMMERCE_ALIASES:
        if stems.intersection(triggers):
            expanded.extend(t for t in targets if t not in expanded)
    return expanded


def _unique_nonempty(items: List[str]) -> List[str]:
    return list(dict.fromkeys(item for item in items if item))


def _fallback_lexical_queries(base_tokens: List[str], alias_terms: List[str]) -> Tuple[str, ...]:
    latin_tokens = [tok for tok in base_tokens if _LATIN_SCRIPT_RE.search(tok)]
    has_arabic = any(_ARABIC_SCRIPT_RE.search(tok) for tok in base_tokens)
    fallbacks = ([" ".join(latin_tokens)] if latin_tokens and has_arabic else []) + alias_terms[:2]
    return tuple(_unique_nonempty(fallbacks))


def _patterns_for_terms(match_terms: List[str], fallback_text: str) -> List[str]:
    if match_terms:
        return [f"%{_escape_ilike_literal(term)}%" for term in match_terms]
    return [f"%{_escape_ilike_literal(fallback_text)}%"] if fallback_text else []


def build_lexical_query_plan(raw_keywords: str) -> LexicalQueryPlan:
    cleaned = raw_keywords.strip()
    base_tokens = [tok for tok in normalize_catalog_text(cleaned).split() if len(tok) >= 2]
    alias_terms = expand_commerce_aliases(cleaned)
    match_terms = _unique_nonempty(base_tokens + alias_terms)
    or_terms = _unique_nonempty((cleaned.split()[:6]) + alias_terms)
    fallbacks = tuple(q for q in _fallback_lexical_queries(base_tokens, alias_terms) if q != cleaned)
    return LexicalQueryPlan(
        primary_query=cleaned,
        or_query=" OR ".join(or_terms) if or_terms else cleaned,
        patterns=_patterns_for_terms(match_terms, cleaned),
        alias_terms=tuple(alias_terms),
        match_terms=tuple(match_terms),
        fallback_queries=fallbacks,
    )


def _single_word_matches(word: str, norm_term: str) -> bool:
    if word.startswith(norm_term):
        return True
    return len(norm_term) >= 4 and norm_term in word


def _word_matches_term(words: List[str], norm_name: str, raw_lower: str, term: str) -> bool:
    if "-" in term and term in raw_lower:
        return True
    norm_term = normalize_catalog_text(term)
    if not norm_term:
        return False
    if " " in norm_term:
        return f" {norm_term} " in f" {norm_name} "
    return any(_single_word_matches(w, norm_term) for w in words)


def _count_name_term_matches(name: str, terms: Tuple[str, ...]) -> int:
    raw_lower = (name or "").lower()
    norm_name = normalize_catalog_text(name or "")
    words = norm_name.split()
    return sum(1 for term in terms if _word_matches_term(words, norm_name, raw_lower, term))


def _deduplicate_candidates(candidates: List[Dict[str, Any]], limit: int) -> List[Dict[str, Any]]:
    seen: set[str] = set()
    unique: List[Dict[str, Any]] = []
    for row in candidates:
        row_id = str(row["id"])
        if row_id not in seen:
            seen.add(row_id)
            unique.append(row)
    return unique[:limit]


def _partition_keyword_rows(
    rows: list, terms: Tuple[str, ...]
) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]], List[Dict[str, Any]]]:
    buckets: Tuple[List[Dict[str, Any]], List[Dict[str, Any]], List[Dict[str, Any]]] = ([], [], [])
    for raw in rows:
        item = dict(raw, matched_by="keyword")
        hits = min(2, _count_name_term_matches(item.get("name", ""), terms))
        buckets[2 - hits].append(item)
    return buckets


def _partition_semantic_rows(
    semantic_results: List[Dict[str, Any]], terms: Tuple[str, ...]
) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]]]:
    buckets: Tuple[List[Dict[str, Any]], List[Dict[str, Any]]] = ([], [])
    for item in semantic_results:
        idx = 0 if _count_name_term_matches(item.get("name", ""), terms) >= 1 else 1
        buckets[idx].append(item)
    return buckets


def merge_keyword_and_semantic(
    rows: list,
    semantic_results: List[Dict[str, Any]],
    plan: LexicalQueryPlan,
    limit: int,
) -> List[Dict[str, Any]]:
    strong_kw, name_kw, other_kw = _partition_keyword_rows(rows, plan.match_terms)
    lexical_sem, pure_sem = _partition_semantic_rows(semantic_results, plan.match_terms)
    return _deduplicate_candidates(strong_kw + lexical_sem + name_kw + pure_sem + other_kw, limit)

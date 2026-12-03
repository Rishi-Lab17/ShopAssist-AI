"""Direct Tier-1/Tier-2 retailer adapters and strict variant/freshness normalization for ShopAssist AI."""

from __future__ import annotations

import html
import json
import re
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any
from urllib.parse import urljoin, urlparse

import requests

MAX_ADAPTER_TIMEOUT = (5, 8)
DEFAULT_BROWSER_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "en-IN,en;q=0.9",
    "Upgrade-Insecure-Requests": "1",
}

FRESH_MAX_SECONDS = 15 * 60        # 15 minutes
AGING_MAX_SECONDS = 24 * 60 * 60   # 24 hours

KNOWN_COLOURS = tuple(sorted({
    "natural titanium", "black titanium", "white titanium", "desert titanium",
    "titanium gray", "titanium grey", "titanium black", "titanium violet",
    "titanium yellow", "titanium blue", "titanium silver", "titanium jadegreen",
    "space black", "space gray", "space grey", "midnight black", "midnight blue",
    "mist blue", "sky blue", "deep blue", "icy blue", "harbor blue",
    "cobalt violet", "cosmic orange", "lunar silver", "silver shadow",
    "burgundy", "maroon", "wine", "crimson", "glacier", "midnight", "starlight",
    "graphite", "obsidian", "porcelain", "hazel", "emerald", "lavender", "cream",
    "rose gold", "champagne", "copper", "ultramarine", "cobalt", "amber",
    "beige", "bronze", "brown", "teal", "sage", "mint", "indigo", "coral",
    "black", "blue", "green", "pink", "yellow", "white", "silver", "gold",
    "purple", "violet", "red", "gray", "grey", "orange",
}, key=lambda s: -len(s)))

ACCESSORY_KEYWORDS = {
    "case", "cases", "cover", "covers", "pouch", "pouches", "bag", "bags",
    "skin", "skins", "wrap", "wraps", "decal", "decals", "sticker", "stickers",
    "strap", "straps", "cable", "cables", "adapter", "adapters", "charger", "chargers",
    "earpad", "earpads", "cushion", "cushions", "pad", "pads", "stand", "stands",
    "holder", "holders", "box only", "screen protector", "protector", "protectors",
    "tempered glass", "replacement", "attachment", "sleeve", "sleeves", "backcover",
    "back panel", "panel", "guard", "lens guard", "lens protector", "bumper",
    "compatible with", "apple care", "applecare", "warranty plan", "protection plan",
    "eartips", "ear tips", "tips", "dock", "charging case", "keyring",
}

ACCESSORY_PHRASES = (
    "compatible with", "back panel", "lens protector", "lens guard",
    "screen protector", "screen guard", "tempered glass", "apple care",
    "applecare", "camera ring", "camera lens", "bumper case", "magsafe case",
    "back cover", "flip cover", "silicone case", "silicon case", "ear tips",
    "replacement earpad", "protective cover", "protective case", "box only",
    "card holder", "ring holder", "stand cover",
)

CONDITION_REJECT_KEYWORDS = {
    "refurbished", "renewed", "pre-owned", "preowned", "second hand",
    "2nd hand", "used", "open box", "open-box", "unboxed", "demo unit",
    "seller refurbished",
}

VARIANT_QUALIFIERS = {
    "pro", "max", "plus", "ultra", "mini", "fe", "lite", "air", "se",
    "fold", "flip", "edge", "studio", "neo", "gt", "prime", "note",
}

KNOWN_BRANDS = {
    "apple": "Apple",
    "samsung": "Samsung",
    "sony": "Sony",
    "boat": "boAt",
    "bose": "Bose",
    "google": "Google",
    "oneplus": "OnePlus",
    "xiaomi": "Xiaomi",
    "redmi": "Redmi",
    "realme": "Realme",
    "motorola": "Motorola",
    "oppo": "OPPO",
    "vivo": "vivo",
    "jbl": "JBL",
    "dell": "Dell",
    "hp": "HP",
    "lenovo": "Lenovo",
    "asus": "ASUS",
    "acer": "Acer",
    "msi": "MSI",
    "nothing": "Nothing",
    "sennheiser": "Sennheiser",
    "soundcore": "Soundcore",
    "anker": "Anker",
    "noise": "Noise",
    "boult": "Boult",
    "marshall": "Marshall",
    "iqoo": "iQOO",
    "poco": "POCO",
}

PRODUCT_LINE_BRAND_MAP = {
    "iphone": "Apple",
    "ipad": "Apple",
    "macbook": "Apple",
    "airpods": "Apple",
    "galaxy": "Samsung",
    "pixel": "Google",
    "rockerz": "boAt",
    "airdopes": "boAt",
    "nirvana": "boAt",
}

STORAGE_CAPACITY_RE = re.compile(r"\b(64|128|256|512)\s*GB\b|\b(1|2|4)\s*TB\b", re.IGNORECASE)
RAM_EXPLICIT_RE = re.compile(
    r"\b(4|6|8|12|16|18|24|32|36|48|64)\s*GB\s*(?:RAM|Unified\s*Memory|Memory|LPDDR\d*X?|DDR\d*)\b"
    r"|\b(\d{1,2})\s*GB\s*/\s*(?:64|128|256|512)\s*GB\b",
    re.IGNORECASE,
)
RAM_SMALL_CAP_RE = re.compile(r"\b(4|6|8|12|16|18|24|32|36|48|64)\s*GB\b", re.IGNORECASE)
MODEL_SKU_RE = re.compile(
    r"\b(?:SM-[A-Z0-9]{4,}|A\d{4}|M[A-Z0-9]{3,5}HN/A|WH-\d{4}XM\d|WF-\d{4}XM\d)\b",
    re.IGNORECASE,
)


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat()


def parse_iso_datetime(ts: str | None) -> datetime | None:
    if not ts or not isinstance(ts, str):
        return None
    cleaned = ts.strip()
    if not cleaned:
        return None
    if cleaned.endswith("Z"):
        cleaned = cleaned[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(cleaned)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except Exception:
        return None


def classify_freshness(retrieved_at_iso: str | None, now: datetime | None = None) -> str:
    """Classify price observation freshness: fresh (<=15m), aging (<=24h), stale (>24h), or unavailable."""
    dt = parse_iso_datetime(retrieved_at_iso)
    if dt is None:
        return "unavailable"
    ref_now = now or datetime.now(timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=timezone.utc)
    age_seconds = max(0.0, (ref_now - dt).total_seconds())
    if age_seconds <= FRESH_MAX_SECONDS:
        return "fresh"
    if age_seconds <= AGING_MAX_SECONDS:
        return "aging"
    return "stale"


def format_price(value: float, currency: str = "INR") -> str:
    if currency == "USD":
        return f"${value:,.0f}" if value.is_integer() else f"${value:,.2f}"
    if value.is_integer():
        return f"₹{int(value):,}"
    return f"₹{value:,.2f}"


def sanitize_text(text: str | None, max_len: int = 400) -> str:
    if not text or not isinstance(text, str):
        return ""
    unescaped = html.unescape(text)
    cleaned = re.sub(r"<[^>]+>", " ", unescaped)
    cleaned = re.sub(r"[\x00-\x08\x0b-\x1f\x7f\u200b-\u200f\ufeff]", " ", cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned[:max_len]


def is_safe_http_url(url: str | None) -> bool:
    if not url or not isinstance(url, str):
        return False
    u = url.strip()
    if len(u) > 2048 or any(ch.isspace() for ch in u):
        return False
    try:
        p = urlparse(u)
    except Exception:
        return False
    if p.scheme.lower() not in ("http", "https"):
        return False
    host = (p.hostname or "").lower()
    return "." in host and host not in ("localhost", "127.0.0.1", "0.0.0.0")


def extract_variant_attributes(text: str | None) -> dict[str, Any]:
    """Deterministically extract storage, RAM, colour, condition, and model SKU from title/query."""
    raw = html.unescape(text or "")
    lower = raw.lower()

    # 1. Explicit RAM patterns first ("8 GB RAM", "16GB Unified Memory", "16GB/256GB")
    ram = None
    m_ram = RAM_EXPLICIT_RE.search(raw)
    if m_ram:
        ram_num = m_ram.group(1) or m_ram.group(2)
        if ram_num:
            ram = f"{ram_num} GB"

    # 2. Storage capacity (ignore matches immediately followed by RAM/Memory)
    storage = None
    for m_st in STORAGE_CAPACITY_RE.finditer(raw):
        after = raw[m_st.end():m_st.end() + 18].strip().lower()
        if after.startswith(("ram", "unified", "memory", "lpddr", "ddr")):
            continue
        if m_st.group(1):
            storage = f"{m_st.group(1)} GB"
        elif m_st.group(2):
            storage = f"{m_st.group(2)} TB"
        break

    # 3. Laptop / paired spec fallback: "16GB 256GB" or "16GB, 512GB" when storage was found & RAM wasn't explicit
    if ram is None and storage is not None:
        m_small = RAM_SMALL_CAP_RE.search(raw)
        if m_small:
            ram = f"{m_small.group(1)} GB"

    # 4. Colour (longest match first so "cobalt violet" beats "cobalt", "sky blue" beats "blue")
    colour = None
    for c in KNOWN_COLOURS:
        if re.search(rf"(?<![a-z0-9]){re.escape(c)}(?![a-z0-9])", lower):
            colour = " ".join(w.capitalize() for w in c.split())
            break

    # 5. Condition
    condition = "new"
    if any(kw in lower for kw in ("refurbished", "renewed")):
        condition = "refurbished"
    elif any(kw in lower for kw in ("open box", "open-box", "unboxed")):
        condition = "open_box"
    elif any(kw in lower for kw in ("second hand", "2nd hand", "pre-owned", "preowned", " used ")):
        condition = "used"

    m_sku = MODEL_SKU_RE.search(raw)
    model_number = m_sku.group(0).upper() if m_sku else None

    parts = [p for p in (storage, f"{ram} RAM" if ram else None, colour) if p]
    variant_label = " • ".join(parts) if parts else "Standard"
    variant_key = "|".join([
        (storage or "").lower(),
        (ram or "").lower(),
        (colour or "").lower(),
        condition,
    ])
    return {
        "storage": storage,
        "ram": ram,
        "colour": colour,
        "condition": condition,
        "model_number": model_number,
        "variant_label": variant_label,
        "variant_key": variant_key,
        "variant_specified": bool(storage or ram or colour or model_number),
    }


def _tokenize_with_plus(text: str) -> list[str]:
    norm = (text or "").lower().replace("+", " plus ")
    return re.findall(r"[a-z0-9]+", norm)


def is_accessory_or_non_product(query: str, title: str, snippet: str = "") -> bool:
    q_lower = (query or "").lower()
    t_lower = (title or "").lower()
    combined = f"{t_lower} {(snippet or '')[:220].lower()}"
    q_tokens = set(_tokenize_with_plus(q_lower))
    t_tokens = set(_tokenize_with_plus(t_lower))

    if q_tokens & ACCESSORY_KEYWORDS or any(p in q_lower for p in ACCESSORY_PHRASES):
        return False
    if t_tokens & ACCESSORY_KEYWORDS:
        return True
    if any(p in combined for p in ACCESSORY_PHRASES):
        return True
    return False


def evaluate_variant_match(
    target_query: str,
    candidate_title: str,
    detail_text: str = "",
    require_explicit_variant_match: bool = True,
) -> tuple[str, str | None]:
    """Evaluate strict exact product and variant match.

    Returns (variant_match_status, rejection_reason) where variant_match_status is:
      - 'exact': model + condition + all requested variant attributes explicitly match
      - 'mismatch': conflicting model/generation/qualifier/storage/RAM/colour/condition/accessory
      - 'unclear': model matches but listing omits a variant attribute explicitly requested by user
    """
    q_lower = (target_query or "").lower()
    t_lower = (candidate_title or "").lower()
    combined = f"{candidate_title} {detail_text}"
    c_lower = combined.lower()

    if not t_lower.strip():
        return "unclear", "missing_title"

    if is_accessory_or_non_product(target_query, candidate_title, detail_text):
        return "mismatch", "accessory_or_protection_plan_excluded"

    # Condition check (never mix refurbished/used into new search)
    q_attr = extract_variant_attributes(target_query)
    c_attr = extract_variant_attributes(combined)
    if c_attr["condition"] != q_attr["condition"]:
        return "mismatch", f"condition_mismatch:{c_attr['condition']}"

    q_tokens = set(_tokenize_with_plus(q_lower))
    t_tokens = set(_tokenize_with_plus(t_lower))

    # Brand check
    for b_key in KNOWN_BRANDS:
        if b_key in q_tokens:
            has_line = any(
                line in c_lower
                for line, mapped_brand in PRODUCT_LINE_BRAND_MAP.items()
                if mapped_brand.lower() == b_key
            )
            if b_key not in c_lower and not has_line:
                return "mismatch", f"brand_mismatch:{b_key}"

    # Variant qualifiers (Pro / Max / Ultra / Plus / Mini / FE / Air / SE) must match bi-directionally
    q_qualifiers = q_tokens & VARIANT_QUALIFIERS
    first_clause = re.split(r"[|:\-–—(]", t_lower)[0]
    first_tokens = set(_tokenize_with_plus(first_clause))
    t_qualifiers = t_tokens & VARIANT_QUALIFIERS

    extra_qualifiers = first_tokens & (VARIANT_QUALIFIERS - q_qualifiers)
    if extra_qualifiers:
        return "mismatch", f"variant_qualifier_mismatch:{','.join(sorted(extra_qualifiers))}"

    missing_qualifiers = q_qualifiers - t_qualifiers
    if missing_qualifiers:
        return "mismatch", f"variant_qualifier_missing:{','.join(sorted(missing_qualifiers))}"

    # Model tokens & generation numbers
    clean_q = re.sub(r"[-_]", "", q_lower)
    clean_c = re.sub(r"[-_\s]", "", c_lower)
    clean_t_only = re.sub(r"[-_\s]", "", t_lower)

    if "wh1000xm5" in clean_q and "wf1000xm5" in clean_t_only:
        return "mismatch", "model_mismatch:wf1000xm5"
    if "wf1000xm5" in clean_q and "wh1000xm5" in clean_t_only:
        return "mismatch", "model_mismatch:wh1000xm5"

    model_nums = [tok for tok in re.findall(r"[a-z]*[0-9]+[a-z0-9]*", clean_q) if len(tok) >= 2]
    # Skip pure storage/RAM capacity numbers here (checked separately below)
    cap_tokens = set()
    for cap in (q_attr["storage"], q_attr["ram"]):
        if cap:
            cap_tokens.add(re.sub(r"\s+", "", cap.lower()))
    for mt in model_nums:
        if mt in cap_tokens:
            continue
        if mt not in clean_c:
            return "mismatch", f"model_token_missing:{mt}"

    if "iphone" in q_tokens:
        q_gen = re.findall(r"iphone\s*(\d{2})", q_lower)
        t_gen = re.findall(r"iphone\s*(\d{2})", t_lower)
        if q_gen and t_gen and q_gen[0] not in t_gen:
            return "mismatch", f"generation_mismatch:iphone_{t_gen[0]}"
    if "galaxy" in q_tokens:
        q_gen = re.findall(r"s(\d{2})", q_lower)
        t_gen = re.findall(r"s(\d{2})", t_lower)
        if q_gen and t_gen and q_gen[0] not in t_gen:
            return "mismatch", f"generation_mismatch:galaxy_s{t_gen[0]}"

    # Strict storage check
    if q_attr["storage"]:
        q_st = q_attr["storage"].lower()
        c_st = (c_attr["storage"] or "").lower()
        compact_q_st = q_st.replace(" ", "")
        compact_c = re.sub(r"\s+", "", c_lower)
        if c_st and c_st != q_st and compact_q_st not in compact_c:
            return "mismatch", f"storage_mismatch:{c_attr['storage']}"
        if compact_q_st not in compact_c:
            return ("unclear" if require_explicit_variant_match else "exact"), f"storage_unclear:{q_attr['storage']}"

    # Strict RAM check
    if q_attr["ram"]:
        q_ram = q_attr["ram"].lower()
        c_ram = (c_attr["ram"] or "").lower()
        compact_q_ram = q_ram.replace(" ", "")
        compact_c = re.sub(r"\s+", "", c_lower)
        if c_ram and c_ram != q_ram and compact_q_ram not in compact_c:
            return "mismatch", f"ram_mismatch:{c_attr['ram']}"
        if compact_q_ram not in compact_c:
            return ("unclear" if require_explicit_variant_match else "exact"), f"ram_unclear:{q_attr['ram']}"

    # Strict colour check
    if q_attr["colour"]:
        q_col = q_attr["colour"].lower()
        c_col = (c_attr["colour"] or "").lower()
        if c_col and c_col != q_col and not re.search(rf"(?<![a-z0-9]){re.escape(q_col)}(?![a-z0-9])", c_lower):
            return "mismatch", f"colour_mismatch:{c_attr['colour']}"
        if not re.search(rf"(?<![a-z0-9]){re.escape(q_col)}(?![a-z0-9])", c_lower):
            return ("unclear" if require_explicit_variant_match else "exact"), f"colour_unclear:{q_attr['colour']}"

    # SKU check
    if q_attr["model_number"]:
        if q_attr["model_number"].lower() not in c_lower:
            return "mismatch", f"sku_mismatch:{q_attr['model_number']}"

    return "exact", None


def build_normalized_offer(
    *,
    product_name: str,
    brand: str | None,
    exact_model: str,
    retailer_id: str,
    retailer_name: str,
    price: float | None,
    currency: str = "INR",
    availability: str,
    in_stock: bool,
    product_url: str | None,
    source_type: str,
    source_title: str,
    retrieved_at: str,
    extraction_method: str,
    variant_match_status: str,
    verification_status: str,
    seller_name: str | None = None,
    storage: str | None = None,
    ram: str | None = None,
    colour: str | None = None,
    condition: str = "new",
    model_number: str | None = None,
    original_price: float | None = None,
    discount: str | None = None,
    conditional_discounts: list[str] | None = None,
    unavailable_reason: str | None = None,
    source_url: str | None = None,
    rating: float | None = None,
    reviews: int | None = None,
    image_url: str | None = None,
    direct_retailer: bool | None = None,
    mentioned_retailer: str | None = None,
) -> dict[str, Any]:
    """Construct a complete canonical offer object matching Section 3 requirements."""
    attrs = extract_variant_attributes(
        " ".join(x for x in (product_name, storage or "", f"{ram} RAM" if ram else "", colour or "", condition) if x)
    )
    eff_storage = storage or attrs["storage"]
    eff_ram = ram or attrs["ram"]
    eff_colour = colour or attrs["colour"]
    eff_condition = condition or attrs["condition"] or "new"
    eff_sku = model_number or attrs["model_number"]

    v_parts = [p for p in (eff_storage, f"{eff_ram} RAM" if eff_ram else None, eff_colour) if p]
    variant_label = " • ".join(v_parts) if v_parts else "Standard"
    variant_key = "|".join([
        (eff_storage or "").lower(),
        (eff_ram or "").lower(),
        (eff_colour or "").lower(),
        eff_condition.lower(),
    ])

    freshness = classify_freshness(retrieved_at)
    is_direct = (source_type in ("tier1_direct", "tier2_api")) if direct_retailer is None else bool(direct_retailer)
    effective_ver = verification_status
    effective_reason = unavailable_reason

    # Enforce freshness & stock & variant invariants strictly
    if effective_ver == "VERIFIED":
        if freshness == "stale":
            effective_ver = "UNAVAILABLE"
            effective_reason = effective_reason or "Price observation is stale (>24 hours old)."
        elif not in_stock:
            effective_ver = "UNAVAILABLE"
            effective_reason = effective_reason or f"Out of stock on {retailer_name}."
        elif price is None or price <= 0:
            effective_ver = "UNAVAILABLE"
            effective_reason = effective_reason or f"Price missing on {retailer_name}."
        elif variant_match_status == "mismatch":
            effective_ver = "UNVERIFIED"
            effective_reason = effective_reason or "Listing variant does not match requested product variant."
        elif variant_match_status == "unclear":
            effective_ver = "PARTIALLY_VERIFIED"
            effective_reason = effective_reason or "Exact variant attributes not fully confirmed on listing."
        elif not is_direct or not is_safe_http_url(product_url):
            effective_ver = "UNVERIFIED"
            effective_reason = effective_reason or "Missing direct validated retailer listing URL."

    price_display = format_price(price, currency) if (price is not None and price > 0) else "Live price unavailable"
    orig_display = (
        format_price(original_price, currency)
        if (original_price is not None and price is not None and original_price > price)
        else None
    )
    eff_source_url = source_url if is_safe_http_url(source_url) else (product_url if is_safe_http_url(product_url) else None)

    return {
        "product_name": product_name[:180],
        "product_title": product_name[:180],
        "brand": brand,
        "exact_model": exact_model[:160],
        "model": product_name[:160],
        "storage": eff_storage,
        "ram": eff_ram,
        "colour": eff_colour,
        "condition": eff_condition,
        "model_number": eff_sku,
        "variant": variant_label,
        "variant_key": variant_key,
        "variant_specified": bool(v_parts or eff_sku),
        "retailer_id": retailer_id,
        "retailer": retailer_name,
        "retailer_name": retailer_name,
        "seller_name": seller_name,
        "price": float(price) if (price is not None and price > 0) else None,
        "original_price": float(original_price) if (original_price is not None and original_price > 0) else None,
        "original_price_display": orig_display,
        "price_display": price_display,
        "currency": currency,
        "discount": discount,
        "conditional_discounts": list(conditional_discounts or []),
        "availability": availability,
        "in_stock": bool(in_stock),
        "product_url": product_url if (is_direct and is_safe_http_url(product_url)) else None,
        "source_type": source_type,
        "source_name": retailer_name,
        "source_title": sanitize_text(source_title, 200),
        "source_url": eff_source_url,
        "retrieved_at": retrieved_at,
        "extraction_method": extraction_method,
        "freshness_status": freshness,
        "variant_match_status": variant_match_status,
        "verification_status": effective_ver,
        "unavailable_reason": effective_reason,
        "direct_retailer": is_direct,
        "mentioned_retailer": mentioned_retailer,
        "rating": rating,
        "reviews": reviews,
        "image_url": image_url if is_safe_http_url(image_url) else None,
    }


@dataclass
class AdapterResult:
    retailer_id: str
    retailer_name: str
    tier: str
    status: str  # available | unavailable | blocked | error | timeout
    offers: list[dict[str, Any]] = field(default_factory=list)
    rejected_offers: list[dict[str, Any]] = field(default_factory=list)
    error_reason: str | None = None
    retrieved_at: str = field(default_factory=utc_now_iso)
    checked_url: str | None = None
    http_status: int | None = None
    images: list[str] = field(default_factory=list)

    def to_status_summary(self) -> dict[str, Any]:
        return {
            "retailer_id": self.retailer_id,
            "retailer_name": self.retailer_name,
            "tier": self.tier,
            "status": self.status,
            "verified_count": sum(1 for o in self.offers if o.get("verification_status") == "VERIFIED"),
            "offer_count": len(self.offers),
            "unavailable_reason": self.error_reason,
            "retrieved_at": self.retrieved_at,
            "checked_url": self.checked_url,
            "http_status": self.http_status,
        }


class RetailerProvider:
    """Base interface for Tier-1/Tier-2/Tier-3 retail price providers."""

    retailer_id: str = "base"
    retailer_name: str = "Base Retailer"
    tier: str = "tier1_direct"

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        raise NotImplementedError


def _infer_brand(query: str, title: str) -> str | None:
    combined = f"{query} {title}".lower()
    tokens = set(_tokenize_with_plus(combined))
    for bk, bv in KNOWN_BRANDS.items():
        if bk in tokens:
            return bv
    for line, bv in PRODUCT_LINE_BRAND_MAP.items():
        if line in tokens:
            return bv
    return None


class AmazonIndiaAdapter(RetailerProvider):
    """Tier-1 direct Amazon India adapter: searches non-sponsored ASINs and verifies live PDP DOM."""

    retailer_id = "amazon_india"
    retailer_name = "Amazon India"
    tier = "tier1_direct"

    _CAPTCHA_MARKERS = (
        "validatecaptcha",
        "type the characters you see in this image",
        "enter the characters you see below",
        "sorry, we just need to make sure you're not a robot",
        "api-services-support@amazon.com",
    )

    @classmethod
    def _is_blocked_html(cls, status_code: int, body: str) -> bool:
        if status_code in (403, 429, 503):
            return True
        low = (body or "").lower()
        return any(marker in low for marker in cls._CAPTCHA_MARKERS)

    @staticmethod
    def _extract_conditional_discounts(pdp_html: str) -> list[str]:
        offers: list[str] = []
        seen: set[str] = set()
        patterns = [
            r"(Upto\s*(?:₹|INR)\s*[\d,]+(?:\.\d+)?\s*(?:discount|cashback|instant\s*discount)\s*on[^<\"\n]{5,90})",
            r"(Get\s*(?:₹|INR)\s*[\d,]+\s*(?:instant\s*discount|off|cashback)\s*on[^<\"\n]{5,90})",
            r"(Flat\s*(?:₹|INR)\s*[\d,]+\s*(?:instant\s*discount|discount|cashback)\s*on[^<\"\n]{5,90})",
            r"(Save\s*(?:₹|INR)\s*[\d,]+\s*with\s*coupon)",
            r"(Up\s*to\s*(?:₹|INR)\s*[\d,]+\s*off\s*on\s*exchange)",
        ]
        for pat in patterns:
            for m in re.finditer(pat, pdp_html, re.IGNORECASE):
                txt = sanitize_text(m.group(1), 120)
                if txt and txt.lower() not in seen:
                    seen.add(txt.lower())
                    offers.append(txt)
                    if len(offers) >= 4:
                        return offers
        return offers

    @classmethod
    def parse_pdp_html(
        cls,
        pdp_html: str,
        pdp_url: str,
        query: str,
        retrieved_at: str | None = None,
    ) -> tuple[dict[str, Any] | None, str | None]:
        """Parse an Amazon India /dp/<ASIN> HTML page deterministically without guessing."""
        ts = retrieved_at or utc_now_iso()
        if cls._is_blocked_html(200, pdp_html):
            return None, "Amazon India requested CAPTCHA verification on product page"

        # Title
        m_title = re.search(r'id="productTitle"[^>]*>(.*?)</span>', pdp_html, re.S)
        title = sanitize_text(m_title.group(1), 240) if m_title else ""
        if not title:
            return None, "Amazon India product title missing on page"

        # Selected variation swatches (colour / size)
        var_parts: list[str] = []
        for var_id in ("variation_color_name", "variation_size_name", "variation_style_name"):
            m_var = re.search(rf'id="{var_id}"[^>]*>.*?class="selection"[^>]*>(.*?)</span>', pdp_html, re.S)
            if m_var:
                vt = sanitize_text(m_var.group(1), 80)
                if vt:
                    var_parts.append(vt)
        detail_context = " ".join(var_parts)

        # Availability check
        m_avail = re.search(r'id="availability"[^>]*>(.*?)</div>', pdp_html, re.S)
        avail_raw = sanitize_text(m_avail.group(1), 160) if m_avail else ""
        avail_low = avail_raw.lower()
        out_of_stock = any(
            k in avail_low
            for k in ("currently unavailable", "out of stock", "we don't know when or if this item will be back")
        )
        in_stock = not out_of_stock
        availability_label = "Out of stock" if out_of_stock else (avail_raw or "In stock")

        # Base selling price (exclusively from priceToPay / corePriceDisplay, NEVER from bank offer text)
        price_val: float | None = None
        core_block_m = re.search(r'id="corePriceDisplay_desktop_feature_div"(.*?)id="apex_desktop_qualifiedBuybox"|id="corePrice_feature_div"(.*?)</div>\s*</div>', pdp_html, re.S)
        price_search_html = (core_block_m.group(0) if core_block_m else pdp_html)
        m_p2p = re.search(r'priceToPay.*?a-price-whole[^>]*>([\d,]+)(?:\s*<span[^>]*a-price-decimal[^>]*>\.</span>\s*<span[^>]*a-price-fraction[^>]*>(\d+)</span>)?', price_search_html, re.S)
        if not m_p2p:
            m_p2p = re.search(r'priceToPay.*?a-offscreen[^>]*>₹\s*([\d,]+(?:\.\d{1,2})?)', price_search_html, re.S)
        if not m_p2p:
            m_p2p = re.search(r'id="priceblock_ourprice"[^>]*>₹\s*([\d,]+(?:\.\d{1,2})?)', pdp_html, re.S)
        if m_p2p:
            num_txt = m_p2p.group(1).replace(",", "")
            if m_p2p.lastindex and m_p2p.lastindex >= 2 and m_p2p.group(2):
                num_txt = f"{num_txt}.{m_p2p.group(2)}"
            try:
                price_val = float(num_txt)
            except ValueError:
                price_val = None

        # Original MRP
        mrp_val: float | None = None
        m_mrp = re.search(r'basisPrice.*?a-offscreen[^>]*>₹\s*([\d,]+(?:\.\d{1,2})?)', price_search_html, re.S)
        if m_mrp:
            try:
                mrp_val = float(m_mrp.group(1).replace(",", ""))
            except ValueError:
                mrp_val = None

        discount_str = None
        if mrp_val and price_val and mrp_val > price_val:
            pct = round(((mrp_val - price_val) / mrp_val) * 100)
            if 1 <= pct <= 90:
                discount_str = f"{pct}% off"

        # Seller name
        seller_name = None
        m_seller = re.search(r'id="sellerProfileTriggerId"[^>]*>([^<]+)<', pdp_html)
        if m_seller:
            seller_name = sanitize_text(m_seller.group(1), 100)
        if not seller_name:
            m_merch = re.search(r'id="merchantInfoFeature_feature_div"[^>]*>(.*?)</div>\s*</div>', pdp_html, re.S)
            if m_merch:
                mt = sanitize_text(m_merch.group(1), 140)
                m_sb = re.search(r"Sold by\s+([^\.]+?)(?:\s+and\s+Fulfilled|\s*$)", mt, re.I)
                if m_sb:
                    seller_name = m_sb.group(1).strip()

        # Rating & reviews
        rating_val = None
        reviews_val = None
        m_rat = re.search(r'id="acrPopover"[^>]*title="([0-9.]+)\s+out of 5 stars"', pdp_html)
        if m_rat:
            try:
                rating_val = float(m_rat.group(1))
            except ValueError:
                pass
        m_rev = re.search(r'id="acrCustomerReviewText"[^>]*>([\d,]+)\s+ratings?', pdp_html)
        if m_rev:
            try:
                reviews_val = int(m_rev.group(1).replace(",", ""))
            except ValueError:
                pass

        # Image
        img_url = None
        m_img = re.search(r'id="landingImage"[^>]*src="([^"]+)"', pdp_html)
        if not m_img:
            m_img = re.search(r'"hiRes"\s*:\s*"(https://m\.media-amazon\.com/images/[^"]+)"', pdp_html)
        if m_img and is_safe_http_url(m_img.group(1)):
            img_url = m_img.group(1)

        # Conditional discounts (kept strictly separate from base selling price!)
        cond_discounts = cls._extract_conditional_discounts(pdp_html)

        # Strict variant validation
        match_status, rej_reason = evaluate_variant_match(
            target_query=query,
            candidate_title=title,
            detail_text=detail_context,
            require_explicit_variant_match=True,
        )

        # Infer variant fields from title + swatch details
        v_attrs = extract_variant_attributes(f"{title} {detail_context}")

        if not in_stock:
            ver_status = "UNAVAILABLE"
            unav_reason = f"Out of stock on Amazon India ({availability_label})"
        elif price_val is None or price_val <= 0:
            ver_status = "UNAVAILABLE"
            unav_reason = "No selling price displayed on Amazon India product page"
        elif match_status == "mismatch":
            ver_status = "UNVERIFIED"
            unav_reason = rej_reason
        elif match_status == "unclear":
            ver_status = "PARTIALLY_VERIFIED"
            unav_reason = rej_reason
        else:
            ver_status = "VERIFIED"
            unav_reason = None

        offer = build_normalized_offer(
            product_name=title,
            brand=_infer_brand(query, title),
            exact_model=query,
            retailer_id="amazon_india",
            retailer_name="Amazon India",
            seller_name=seller_name,
            price=price_val if in_stock else None,
            currency="INR",
            availability=availability_label,
            in_stock=in_stock,
            product_url=pdp_url,
            source_type="tier1_direct",
            source_title=title,
            retrieved_at=ts,
            extraction_method="amazon_pdp_dom",
            variant_match_status=match_status,
            verification_status=ver_status,
            storage=v_attrs["storage"],
            ram=v_attrs["ram"],
            colour=v_attrs["colour"],
            condition=v_attrs["condition"],
            model_number=v_attrs["model_number"],
            original_price=mrp_val,
            discount=discount_str,
            conditional_discounts=cond_discounts,
            unavailable_reason=unav_reason,
            source_url=pdp_url,
            rating=rating_val,
            reviews=reviews_val,
            image_url=img_url,
            direct_retailer=True,
        )
        return offer, rej_reason

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        search_url = "https://www.amazon.in/s"
        ts = utc_now_iso()
        try:
            resp = requests.get(
                search_url,
                params={"k": query},
                headers=DEFAULT_BROWSER_HEADERS,
                timeout=MAX_ADAPTER_TIMEOUT,
            )
        except requests.Timeout:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="timeout",
                error_reason="Amazon India request timed out.",
                retrieved_at=ts,
                checked_url=search_url,
            )
        except requests.RequestException as exc:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="error",
                error_reason=f"Amazon India network error: {exc}",
                retrieved_at=ts,
                checked_url=search_url,
            )

        if self._is_blocked_html(resp.status_code, resp.text):
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="blocked",
                error_reason=f"Amazon India blocked automated access or requested CAPTCHA (HTTP {resp.status_code}).",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        cards = re.findall(
            r'<div\b([^>]*data-component-type="s-search-result"[^>]*)>(.*?)'
            r'(?=<div\b[^>]*data-component-type="s-search-result"|id="s-result-info-bar"|\Z)',
            resp.text,
            re.S,
        )
        candidate_asins: list[str] = []
        rejected: list[dict[str, Any]] = []
        for div_attrs, body in cards:
            m_asin = re.search(r'data-asin="(B0[A-Z0-9]{8})"', div_attrs)
            if not m_asin:
                continue
            asin = m_asin.group(1)
            if "Sponsored" in body[:1200]:
                continue
            h2s = [sanitize_text(h, 240) for h in re.findall(r"<h2[^>]*>(.*?)</h2>", body, re.S)]
            full_title = max(h2s, key=len) if h2s else ""
            if not full_title:
                continue
            # Pre-filter obvious accessories / mismatched models before fetching PDP
            m_status, reason = evaluate_variant_match(
                target_query=query,
                candidate_title=full_title,
                detail_text="",
                require_explicit_variant_match=False,
            )
            if m_status == "mismatch":
                rejected.append({"asin": asin, "title": full_title, "reason": reason})
                continue
            if asin not in candidate_asins:
                candidate_asins.append(asin)
            if len(candidate_asins) >= max(2, max_offers + 1):
                break

        if not candidate_asins:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="unavailable",
                rejected_offers=rejected,
                error_reason="No exact matching product listing found on Amazon India.",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        offers: list[dict[str, Any]] = []
        images: list[str] = []
        seen_urls: set[str] = set()
        for asin in candidate_asins[:3]:
            pdp_url = f"https://www.amazon.in/dp/{asin}"
            if pdp_url in seen_urls:
                continue
            try:
                pdp_resp = requests.get(pdp_url, headers=DEFAULT_BROWSER_HEADERS, timeout=MAX_ADAPTER_TIMEOUT)
            except requests.RequestException:
                continue
            if self._is_blocked_html(pdp_resp.status_code, pdp_resp.text):
                return AdapterResult(
                    retailer_id=self.retailer_id,
                    retailer_name=self.retailer_name,
                    tier=self.tier,
                    status="blocked",
                    error_reason=f"Amazon India product page blocked automated access (HTTP {pdp_resp.status_code}).",
                    retrieved_at=ts,
                    checked_url=pdp_url,
                    http_status=pdp_resp.status_code,
                )
            offer, rej_reason = self.parse_pdp_html(pdp_resp.text, pdp_url, query, retrieved_at=utc_now_iso())
            if offer is None:
                continue
            if offer["variant_match_status"] == "mismatch":
                rejected.append({"url": pdp_url, "title": offer["product_name"], "reason": rej_reason})
                continue
            seen_urls.add(pdp_url)
            if offer.get("image_url") and offer["image_url"] not in images:
                images.append(offer["image_url"])
            offers.append(offer)
            if len([o for o in offers if o["verification_status"] == "VERIFIED"]) >= max_offers:
                break

        if not offers:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="unavailable",
                rejected_offers=rejected,
                error_reason="No exact matching in-stock variant available on Amazon India.",
                retrieved_at=utc_now_iso(),
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        return AdapterResult(
            retailer_id=self.retailer_id,
            retailer_name=self.retailer_name,
            tier=self.tier,
            status="available",
            offers=offers,
            rejected_offers=rejected,
            retrieved_at=offers[0]["retrieved_at"],
            checked_url=offers[0].get("product_url") or resp.url,
            http_status=200,
            images=images,
        )


class FlipkartAdapter(RetailerProvider):
    """Tier-1 direct Flipkart adapter parsing SSR window.__INITIAL_STATE__ on search & PDP."""

    retailer_id = "flipkart"
    retailer_name = "Flipkart"
    tier = "tier1_direct"

    _QUERY_NOISE_RE = re.compile(
        r"\b(?:price\s+in\s+india|price\s+india|specifications|official\s+release\s+specs\s+price|flipkart)\b",
        re.IGNORECASE,
    )

    @staticmethod
    def _is_blocked_response(status_code: int, body: str) -> bool:
        if status_code in (403, 429, 503):
            return True
        if "window.__INITIAL_STATE__" in (body or ""):
            return False
        low = (body or "").lower()
        return any(m in low for m in ("g-recaptcha", "are you a human", "access denied", "cloudflare"))

    @staticmethod
    def _extract_pdp_details(pdp_html: str) -> dict[str, Any]:
        """Extract authoritative sellerName, FSP finalPrice, availability, and conditional bank offers from Flipkart PDP."""
        out: dict[str, Any] = {}
        m_state = re.search(r"window\.__INITIAL_STATE__\s*=\s*(\{.*?\});\s*</script>", pdp_html, re.S)
        if not m_state:
            return out
        raw_state = m_state.group(1)
        m_seller = re.search(r'"sellerName"\s*:\s*"([^"]+)"', raw_state)
        if m_seller:
            out["seller_name"] = sanitize_text(m_seller.group(1), 100)
        try:
            state_json = json.loads(raw_state)
        except Exception:
            return out

        bank_offers: list[str] = []
        seen_offers: set[str] = set()

        def walk_pdp(node: Any) -> None:
            if isinstance(node, dict):
                if "finalPrice" in node and isinstance(node.get("finalPrice"), dict):
                    val = node["finalPrice"].get("value")
                    if isinstance(val, (int, float)) and val > 0 and "price" not in out:
                        out["price"] = float(val)
                if "mrp" in node and isinstance(node.get("mrp"), dict):
                    mv = node["mrp"].get("value")
                    if isinstance(mv, (int, float)) and mv > 0 and "mrp" not in out:
                        out["mrp"] = float(mv)
                if "availabilityStatus" in node and "availability_status" not in out:
                    st = str(node.get("availabilityStatus") or "").upper()
                    if st:
                        out["availability_status"] = st
                if node.get("type") == "OfferSummaryValue" or "offerText" in node:
                    txt = sanitize_text(str(node.get("offerText") or node.get("title") or ""), 120)
                    if txt and txt.lower() not in seen_offers and any(
                        w in txt.lower() for w in ("bank", "card", "cashback", "emi", "exchange", "upi")
                    ):
                        seen_offers.add(txt.lower())
                        if len(bank_offers) < 4:
                            bank_offers.append(txt)
                for v in node.values():
                    walk_pdp(v)
            elif isinstance(node, list):
                for v in node:
                    walk_pdp(v)

        walk_pdp(state_json)
        out["conditional_discounts"] = bank_offers
        return out

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        clean_q = self._QUERY_NOISE_RE.sub(" ", query or "")
        clean_q = re.sub(r"\s+", " ", clean_q).strip()
        ts = utc_now_iso()
        search_url = "https://www.flipkart.com/search"
        if not clean_q:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="unavailable",
                error_reason="Empty product query for Flipkart.",
                retrieved_at=ts,
                checked_url=search_url,
            )

        try:
            resp = requests.get(
                search_url,
                params={"q": clean_q},
                headers=DEFAULT_BROWSER_HEADERS,
                timeout=MAX_ADAPTER_TIMEOUT,
            )
        except requests.Timeout:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="timeout",
                error_reason="Flipkart search request timed out.",
                retrieved_at=ts,
                checked_url=search_url,
            )
        except requests.RequestException as exc:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="error",
                error_reason=f"Flipkart network error: {exc}",
                retrieved_at=ts,
                checked_url=search_url,
            )

        if self._is_blocked_response(resp.status_code, resp.text):
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="blocked",
                error_reason=f"Flipkart blocked automated access (HTTP {resp.status_code}).",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        m = re.search(r"window\.__INITIAL_STATE__\s*=\s*(\{.*?\});\s*</script>", resp.text, re.S)
        if not m:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="unavailable",
                error_reason="Flipkart search state unavailable in HTML response.",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        try:
            state_data = json.loads(m.group(1))
        except Exception:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="error",
                error_reason="Failed to parse Flipkart catalog state JSON.",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        raw_cards: list[dict[str, Any]] = []
        seen_urls: set[str] = set()

        def walk(node: Any) -> None:
            if isinstance(node, dict):
                if "titles" in node and "pricing" in node and "baseUrl" in node:
                    titles = node.get("titles") or {}
                    raw_title = sanitize_text(str(titles.get("title") or ""), 220)
                    subtitle = sanitize_text(str(titles.get("subtitle") or ""), 120)
                    if raw_title and subtitle and subtitle.split(",")[0].strip().lower() not in raw_title.lower():
                        title = f"{raw_title} ({subtitle})"
                    else:
                        title = raw_title
                    base_url = str(node.get("baseUrl") or "").strip()
                    full_url = ("https://www.flipkart.com" + base_url) if base_url.startswith("/") else base_url
                    full_url = full_url.split("&")[0]
                    if not title or not is_safe_http_url(full_url) or full_url in seen_urls:
                        return

                    pricing = node.get("pricing") or {}
                    price_val = (pricing.get("finalPrice") or {}).get("value")
                    if not price_val:
                        for p_entry in (pricing.get("prices") or []):
                            if isinstance(p_entry, dict) and not p_entry.get("strikeOff") and p_entry.get("value"):
                                price_val = p_entry.get("value")
                                break
                    mrp_val = None
                    for p_entry in (pricing.get("prices") or []):
                        if isinstance(p_entry, dict) and p_entry.get("strikeOff") and p_entry.get("value"):
                            mrp_val = p_entry.get("value")
                            break
                    try:
                        numeric_price = float(price_val) if price_val is not None else None
                    except (TypeError, ValueError):
                        numeric_price = None
                    try:
                        numeric_mrp = float(mrp_val) if mrp_val is not None else None
                    except (TypeError, ValueError):
                        numeric_mrp = None

                    avail_state = str((node.get("availability") or {}).get("displayState") or "IN_STOCK").upper()
                    in_stock = avail_state != "OUT_OF_STOCK"

                    rating_obj = node.get("rating") or {}
                    try:
                        rating_val = float(rating_obj.get("average")) if rating_obj.get("average") else None
                    except (TypeError, ValueError):
                        rating_val = None
                    if rating_val is not None and rating_val <= 0:
                        rating_val = None
                    try:
                        reviews_val = int(rating_obj.get("count")) if rating_obj.get("count") else None
                    except (TypeError, ValueError):
                        reviews_val = None

                    img_url = None
                    media_imgs = (node.get("media") or {}).get("images") or []
                    if media_imgs and isinstance(media_imgs[0], dict):
                        raw_img = str(media_imgs[0].get("url") or "").strip()
                        if raw_img:
                            raw_img = (
                                raw_img.replace("http://", "https://")
                                .replace("{@width}", "416")
                                .replace("{@height}", "416")
                                .replace("{@quality}", "70")
                            )
                            if is_safe_http_url(raw_img):
                                img_url = raw_img

                    specs_txt = " ".join(str(s) for s in (node.get("keySpecs") or []) if s)
                    seen_urls.add(full_url)
                    raw_cards.append({
                        "title": title,
                        "url": full_url,
                        "price": numeric_price,
                        "mrp": numeric_mrp,
                        "in_stock": in_stock,
                        "avail_state": avail_state,
                        "rating": rating_val,
                        "reviews": reviews_val,
                        "image_url": img_url,
                        "specs_txt": specs_txt,
                    })
                    return
                for v in node.values():
                    walk(v)
            elif isinstance(node, list):
                for v in node:
                    walk(v)

        walk(state_data)

        offers: list[dict[str, Any]] = []
        rejected: list[dict[str, Any]] = []
        images: list[str] = []
        pdp_fetches = 0

        for card in raw_cards:
            match_status, rej_reason = evaluate_variant_match(
                target_query=query,
                candidate_title=card["title"],
                detail_text=card["specs_txt"],
                require_explicit_variant_match=True,
            )
            if match_status == "mismatch":
                rejected.append({"url": card["url"], "title": card["title"], "reason": rej_reason})
                continue

            seller_name = None
            cond_discounts: list[str] = []
            price_val = card["price"]
            mrp_val = card["mrp"]
            in_stock = card["in_stock"]
            extraction_method = "flipkart_initial_state"

            # Verify top matching PDPs directly when accessible for seller_name & live PDP finalPrice
            if pdp_fetches < 2:
                pdp_fetches += 1
                try:
                    pdp_resp = requests.get(card["url"], headers=DEFAULT_BROWSER_HEADERS, timeout=MAX_ADAPTER_TIMEOUT)
                    if pdp_resp.status_code == 200 and "window.__INITIAL_STATE__" in pdp_resp.text:
                        pdp_info = self._extract_pdp_details(pdp_resp.text)
                        if pdp_info.get("seller_name"):
                            seller_name = pdp_info["seller_name"]
                        if pdp_info.get("price"):
                            price_val = pdp_info["price"]
                            extraction_method = "flipkart_pdp_initial_state"
                        if pdp_info.get("mrp"):
                            mrp_val = pdp_info["mrp"]
                        if pdp_info.get("availability_status") == "OUT_OF_STOCK":
                            in_stock = False
                        cond_discounts = pdp_info.get("conditional_discounts") or []
                except requests.RequestException:
                    pass

            discount_str = None
            if mrp_val and price_val and mrp_val > price_val:
                pct = round(((mrp_val - price_val) / mrp_val) * 100)
                if 1 <= pct <= 90:
                    discount_str = f"{pct}% off"

            v_attrs = extract_variant_attributes(f"{card['title']} {card['specs_txt']}")
            avail_label = "In stock" if in_stock else "Out of stock"

            if not in_stock:
                ver_status = "UNAVAILABLE"
                unav_reason = "Out of stock on Flipkart"
            elif price_val is None or price_val <= 0:
                ver_status = "UNAVAILABLE"
                unav_reason = "Selling price unavailable on Flipkart"
            elif match_status == "unclear":
                ver_status = "PARTIALLY_VERIFIED"
                unav_reason = rej_reason
            else:
                ver_status = "VERIFIED"
                unav_reason = None

            offer = build_normalized_offer(
                product_name=card["title"],
                brand=_infer_brand(query, card["title"]),
                exact_model=query,
                retailer_id="flipkart",
                retailer_name="Flipkart",
                seller_name=seller_name,
                price=price_val if in_stock else None,
                currency="INR",
                availability=avail_label,
                in_stock=in_stock,
                product_url=card["url"],
                source_type="tier1_direct",
                source_title=card["title"],
                retrieved_at=utc_now_iso(),
                extraction_method=extraction_method,
                variant_match_status=match_status,
                verification_status=ver_status,
                storage=v_attrs["storage"],
                ram=v_attrs["ram"],
                colour=v_attrs["colour"],
                condition=v_attrs["condition"],
                model_number=v_attrs["model_number"],
                original_price=mrp_val,
                discount=discount_str,
                conditional_discounts=cond_discounts,
                unavailable_reason=unav_reason,
                source_url=card["url"],
                rating=card["rating"],
                reviews=card["reviews"],
                image_url=card["image_url"],
                direct_retailer=True,
            )
            offers.append(offer)
            if card["image_url"] and card["image_url"] not in images:
                images.append(card["image_url"])
            if len([o for o in offers if o["verification_status"] == "VERIFIED"]) >= max_offers:
                break

        if not offers:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="unavailable",
                rejected_offers=rejected,
                error_reason="No exact matching product listing found on Flipkart.",
                retrieved_at=utc_now_iso(),
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        return AdapterResult(
            retailer_id=self.retailer_id,
            retailer_name=self.retailer_name,
            tier=self.tier,
            status="available",
            offers=offers,
            rejected_offers=rejected,
            retrieved_at=offers[0]["retrieved_at"],
            checked_url=offers[0].get("product_url") or resp.url,
            http_status=200,
            images=images,
        )


class CromaAdapter(RetailerProvider):
    """Tier-1 direct Croma adapter (honestly reports HTTP 403/anti-bot blocks without bypassing)."""

    retailer_id = "croma"
    retailer_name = "Croma"
    tier = "tier1_direct"

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        ts = utc_now_iso()
        url = "https://www.croma.com/searchB"
        try:
            resp = requests.get(
                url,
                params={"q": f"{query}:relevance", "text": query},
                headers=DEFAULT_BROWSER_HEADERS,
                timeout=(4, 6),
            )
        except requests.Timeout:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="timeout",
                error_reason="Croma request timed out.",
                retrieved_at=ts,
                checked_url=url,
            )
        except requests.RequestException as exc:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="error",
                error_reason=f"Croma network error: {exc}",
                retrieved_at=ts,
                checked_url=url,
            )

        if resp.status_code in (403, 429, 503) or "access denied" in resp.text[:1000].lower():
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="blocked",
                error_reason=f"Croma blocked automated access (HTTP {resp.status_code}).",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        return AdapterResult(
            retailer_id=self.retailer_id,
            retailer_name=self.retailer_name,
            tier=self.tier,
            status="unavailable",
            error_reason="Croma public search page returned no structured product pricing.",
            retrieved_at=ts,
            checked_url=resp.url,
            http_status=resp.status_code,
        )


class RelianceDigitalAdapter(RetailerProvider):
    """Tier-1 direct Reliance Digital adapter (honestly reports HTTP 403/anti-bot blocks)."""

    retailer_id = "reliance_digital"
    retailer_name = "Reliance Digital"
    tier = "tier1_direct"

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        ts = utc_now_iso()
        url = "https://www.reliancedigital.in/search"
        try:
            resp = requests.get(
                url,
                params={"q": f"{query}:relevance"},
                headers=DEFAULT_BROWSER_HEADERS,
                timeout=(4, 6),
            )
        except requests.Timeout:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="timeout",
                error_reason="Reliance Digital request timed out.",
                retrieved_at=ts,
                checked_url=url,
            )
        except requests.RequestException as exc:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="error",
                error_reason=f"Reliance Digital network error: {exc}",
                retrieved_at=ts,
                checked_url=url,
            )

        if resp.status_code in (403, 429, 503) or "access denied" in resp.text[:1000].lower():
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="blocked",
                error_reason=f"Reliance Digital blocked automated access (HTTP {resp.status_code}).",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        return AdapterResult(
            retailer_id=self.retailer_id,
            retailer_name=self.retailer_name,
            tier=self.tier,
            status="unavailable",
            error_reason="Reliance Digital returned no accessible product pricing.",
            retrieved_at=ts,
            checked_url=resp.url,
            http_status=resp.status_code,
        )


class VijaySalesAdapter(RetailerProvider):
    """Tier-1 direct Vijay Sales adapter (honestly reports SPA/unavailable without bypassing)."""

    retailer_id = "vijay_sales"
    retailer_name = "Vijay Sales"
    tier = "tier1_direct"

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        ts = utc_now_iso()
        url = "https://www.vijaysales.com/search-listing"
        try:
            resp = requests.get(
                url,
                params={"q": query},
                headers=DEFAULT_BROWSER_HEADERS,
                timeout=(4, 6),
            )
        except requests.Timeout:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="timeout",
                error_reason="Vijay Sales request timed out.",
                retrieved_at=ts,
                checked_url=url,
            )
        except requests.RequestException as exc:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="error",
                error_reason=f"Vijay Sales network error: {exc}",
                retrieved_at=ts,
                checked_url=url,
            )

        if resp.status_code in (403, 429, 503):
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="blocked",
                error_reason=f"Vijay Sales blocked automated access (HTTP {resp.status_code}).",
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        # Check for real product JSON-LD items (ignore generic WebSite/FAQPage schema)
        offers: list[dict[str, Any]] = []
        for m in re.finditer(r'<script[^>]*type="application/ld\+json"[^>]*>(.*?)</script>', resp.text, re.S):
            try:
                data = json.loads(m.group(1))
            except Exception:
                continue
            nodes = data if isinstance(data, list) else [data]
            for node in nodes:
                if not isinstance(node, dict):
                    continue
                if node.get("@type") != "Product":
                    continue
                name = sanitize_text(str(node.get("name") or ""), 220)
                offers_obj = node.get("offers")
                if isinstance(offers_obj, list):
                    offers_obj = offers_obj[0] if offers_obj else None
                if not isinstance(offers_obj, dict) or not name:
                    continue
                try:
                    price_val = float(offers_obj.get("price") or 0)
                except (TypeError, ValueError):
                    price_val = 0.0
                p_url = str(offers_obj.get("url") or node.get("url") or "").strip()
                if p_url and p_url.startswith("/"):
                    p_url = urljoin("https://www.vijaysales.com", p_url)
                avail_str = str(offers_obj.get("availability") or "")
                in_stock = "outofstock" not in avail_str.lower() and "discontinued" not in avail_str.lower()
                match_status, rej_reason = evaluate_variant_match(query, name, "", True)
                if match_status == "mismatch" or price_val <= 0 or not is_safe_http_url(p_url):
                    continue
                v_attrs = extract_variant_attributes(name)
                offers.append(
                    build_normalized_offer(
                        product_name=name,
                        brand=_infer_brand(query, name),
                        exact_model=query,
                        retailer_id="vijay_sales",
                        retailer_name="Vijay Sales",
                        price=price_val if in_stock else None,
                        currency="INR",
                        availability="In stock" if in_stock else "Out of stock",
                        in_stock=in_stock,
                        product_url=p_url,
                        source_type="tier1_direct",
                        source_title=name,
                        retrieved_at=ts,
                        extraction_method="vijay_sales_jsonld",
                        variant_match_status=match_status,
                        verification_status="VERIFIED" if (in_stock and match_status == "exact") else (
                            "UNAVAILABLE" if not in_stock else "PARTIALLY_VERIFIED"
                        ),
                        storage=v_attrs["storage"],
                        ram=v_attrs["ram"],
                        colour=v_attrs["colour"],
                        condition=v_attrs["condition"],
                        unavailable_reason=rej_reason if match_status != "exact" else None,
                        direct_retailer=True,
                    )
                )

        if offers:
            return AdapterResult(
                retailer_id=self.retailer_id,
                retailer_name=self.retailer_name,
                tier=self.tier,
                status="available",
                offers=offers[:max_offers],
                retrieved_at=ts,
                checked_url=resp.url,
                http_status=resp.status_code,
            )

        return AdapterResult(
            retailer_id=self.retailer_id,
            retailer_name=self.retailer_name,
            tier=self.tier,
            status="unavailable",
            error_reason="Vijay Sales search requires client-side browser rendering or has no accessible public price feed.",
            retrieved_at=ts,
            checked_url=resp.url,
            http_status=resp.status_code,
        )


class ThirdPartyComparisonAdapter(RetailerProvider):
    """Tier-3 comparison website extractor (91mobiles, Smartprix, Gadgets360).

    Outputs strictly UNVERIFIED third-party reference prices that are NEVER attributed to
    direct retailers and NEVER merged into verified retailer price ranges.
    """

    retailer_id = "third_party_comparison"
    retailer_name = "Third-Party Comparison"
    tier = "tier3_comparison"

    _MENTIONED_PATTERNS = (
        ("Amazon India", r"Amazon(?:\s*India)?[^₹\n]{0,25}₹\s*([\d,]{4,8})"),
        ("Flipkart", r"Flipkart[^₹\n]{0,25}₹\s*([\d,]{4,8})"),
        ("Croma", r"Croma[^₹\n]{0,25}₹\s*([\d,]{4,8})"),
        ("Samsung India", r"Samsung(?:\s*India)?[^₹\n]{0,25}₹\s*([\d,]{4,8})"),
        ("Reliance Digital", r"Reliance\s*Digital[^₹\n]{0,25}₹\s*([\d,]{4,8})"),
    )

    @classmethod
    def extract_from_sources(cls, query: str, sources: list[Any]) -> list[dict[str, Any]]:
        refs: list[dict[str, Any]] = []
        seen: set[tuple[str, float, str]] = set()
        for src in sources:
            if getattr(src, "source_tier", "") != "reputable_tech":
                continue
            url = getattr(src, "url", "")
            if not is_safe_http_url(url):
                continue
            source_name = getattr(src, "source_name", "Comparison Site")
            title = getattr(src, "title", "") or query
            snippet = getattr(src, "snippet", "") or ""
            retrieved_at = getattr(src, "retrieved_at", "") or utc_now_iso()

            for mentioned_name, pat in cls._MENTIONED_PATTERNS:
                for m in re.finditer(pat, snippet, re.IGNORECASE):
                    try:
                        val = float(m.group(1).replace(",", ""))
                    except ValueError:
                        continue
                    if val < 400:
                        continue
                    window = snippet[max(0, m.start() - 50):m.start() + 50]
                    v_attrs = extract_variant_attributes(f"{title} {window}")
                    key = (source_name.lower(), round(val, 2), v_attrs["variant_key"])
                    if key in seen:
                        continue
                    seen.add(key)
                    match_status, _ = evaluate_variant_match(query, title, window, require_explicit_variant_match=False)
                    if match_status == "mismatch":
                        continue
                    refs.append(
                        build_normalized_offer(
                            product_name=title[:180],
                            brand=_infer_brand(query, title),
                            exact_model=query,
                            retailer_id=f"tier3_{re.sub(r'[^a-z0-9]+', '_', source_name.lower()).strip('_')}",
                            retailer_name=source_name,
                            price=val,
                            currency="INR",
                            availability=f"Third-party reference on {source_name} (mentions {mentioned_name})",
                            in_stock=True,
                            product_url=None,  # Never claim a Tier-3 link as a direct retailer URL
                            source_type="tier3_comparison",
                            source_title=title,
                            source_url=url,
                            retrieved_at=retrieved_at,
                            extraction_method=f"{source_name.lower().replace(' ', '_')}_snippet_table",
                            variant_match_status=match_status,
                            verification_status="UNVERIFIED",
                            storage=v_attrs["storage"],
                            ram=v_attrs["ram"],
                            colour=v_attrs["colour"],
                            condition=v_attrs["condition"],
                            direct_retailer=False,
                            mentioned_retailer=mentioned_name,
                            unavailable_reason=f"Third-party comparison site ({source_name}); not verified directly from retailer.",
                        )
                    )
        return refs

    def fetch_offers(self, query: str, max_offers: int = 3) -> AdapterResult:
        return AdapterResult(
            retailer_id=self.retailer_id,
            retailer_name=self.retailer_name,
            tier=self.tier,
            status="unavailable",
            error_reason="Use extract_from_sources() for Tier-3 comparison sources.",
            retrieved_at=utc_now_iso(),
        )


def get_tier1_adapters() -> list[RetailerProvider]:
    return [
        AmazonIndiaAdapter(),
        FlipkartAdapter(),
        CromaAdapter(),
        RelianceDigitalAdapter(),
        VijaySalesAdapter(),
    ]


def fetch_all_retailer_offers(
    query: str,
    adapters: list[RetailerProvider] | None = None,
    max_offers_per_retailer: int = 2,
) -> tuple[list[dict[str, Any]], dict[str, dict[str, Any]], list[str]]:
    """Run all Tier-1 retailer adapters concurrently and return (offers, retailer_statuses, images)."""
    active_adapters = adapters if adapters is not None else get_tier1_adapters()
    all_offers: list[dict[str, Any]] = []
    retailer_statuses: dict[str, dict[str, Any]] = {}
    images: list[str] = []

    with ThreadPoolExecutor(max_workers=max(1, len(active_adapters))) as executor:
        future_map = {
            executor.submit(ad.fetch_offers, query, max_offers_per_retailer): ad
            for ad in active_adapters
        }
        for future in as_completed(future_map):
            ad = future_map[future]
            try:
                res = future.result()
            except Exception as exc:
                res = AdapterResult(
                    retailer_id=ad.retailer_id,
                    retailer_name=ad.retailer_name,
                    tier=ad.tier,
                    status="error",
                    error_reason=f"{ad.retailer_name} adapter error: {exc}",
                    retrieved_at=utc_now_iso(),
                )
            retailer_statuses[ad.retailer_id] = res.to_status_summary()
            all_offers.extend(res.offers)
            for im in res.images:
                if im not in images:
                    images.append(im)

    return all_offers, retailer_statuses, images

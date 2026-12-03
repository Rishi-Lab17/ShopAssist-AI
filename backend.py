"""Flask backend for the ShopAssist AI customer support & product research assistant."""

import json
import os
import re
import sqlite3
import threading
import time
from pathlib import Path
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from urllib.parse import urlparse

import requests
from dotenv import load_dotenv
from flask import Flask, jsonify, render_template, request
from google import genai
from google.genai import errors, types
from werkzeug.middleware.proxy_fix import ProxyFix

from verification_engine import (
    ProviderAuthError,
    ProviderNetworkError,
    ProviderQuotaError,
    ProviderTimeoutError,
    clear_verification_caches,
    extract_variant_attributes,
    run_verified_product_research,
    select_search_provider,
    verify_price_for_alert,
)


BASE_DIR = Path(__file__).resolve().parent
load_dotenv(BASE_DIR / ".env")

MODEL = (os.getenv("GEMINI_MODEL", "gemini-3.5-flash-lite") or "gemini-3.5-flash-lite").strip()
FALLBACK_MODEL = (os.getenv("GEMINI_FALLBACK_MODEL", "gemini-3.5-flash") or "gemini-3.5-flash").strip()
API_KEY = (os.getenv("GEMINI_API_KEY") or "").strip() or None
# Google Search grounding requires a Gemini API plan with grounding quota enabled (disabled by default on free tier)
GEMINI_GROUNDING_ENABLED = os.getenv("GEMINI_GROUNDING_ENABLED", "false").strip().lower() in ("true", "1", "yes")
GROUNDING_SUPPORTED_ON_FREE_TIER = False


def resolve_database_path() -> Path:
    """Determine SQLite database path, supporting Railway persistent volume mounts."""
    env_db_path = os.getenv("DATABASE_PATH")
    if env_db_path:
        p = Path(env_db_path).resolve()
        p.parent.mkdir(parents=True, exist_ok=True)
        return p

    volume_dir = os.getenv("RAILWAY_VOLUME_MOUNT_PATH") or os.getenv("DATABASE_DIR")
    if volume_dir:
        v_path = Path(volume_dir).resolve()
        v_path.mkdir(parents=True, exist_ok=True)
        return v_path / "shopassist.sqlite3"

    data_dir = Path("/data")
    if data_dir.is_dir():
        return data_dir / "shopassist.sqlite3"

    return BASE_DIR / "shopassist.sqlite3"


DATABASE_PATH = resolve_database_path()


def migrate_seed_database(target_path: Path):
    """Seed the persistent volume database with existing data if newly mounted."""
    local_default = BASE_DIR / "shopassist.sqlite3"
    if target_path != local_default and not target_path.exists() and local_default.exists():
        import shutil
        try:
            target_path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(local_default, target_path)
            print(f"[ShopAssist] Seeded persistent database from {local_default} to {target_path}")
        except Exception as exc:
            print(f"[ShopAssist] Warning: Failed to seed volume database: {exc}")


migrate_seed_database(DATABASE_PATH)

MAX_PRICE_ALERTS = 7

# In-memory research cache to conserve Gemini free-tier quota (1 hour TTL)
SEARCH_CACHE = {}
SEARCH_CACHE_TTL_SECONDS = int(os.getenv("RESEARCH_CACHE_TTL_SECONDS", os.getenv("SEARCH_CACHE_TTL_SECONDS", "3600")))
_cache_lock = threading.Lock()


def get_cached_search(query: str, store: str, use_grounding: bool = False):
    q_norm = query.strip().lower()
    s_norm = (store or "Any store").strip().lower()
    g_key = bool(use_grounding)
    with _cache_lock:
        entry = SEARCH_CACHE.get((q_norm, s_norm, g_key))
        if entry:
            ts, data = entry
            if time.time() - ts < SEARCH_CACHE_TTL_SECONDS:
                cached_copy = dict(data)
                cached_copy["cached"] = True
                return cached_copy
            SEARCH_CACHE.pop((q_norm, s_norm, g_key), None)
    return None


def set_cached_search(query: str, store: str, data: dict, use_grounding: bool = False):
    q_norm = query.strip().lower()
    s_norm = (store or "Any store").strip().lower()
    g_key = bool(use_grounding)
    with _cache_lock:
        if len(SEARCH_CACHE) > 200:
            oldest_key = min(SEARCH_CACHE.keys(), key=lambda k: SEARCH_CACHE[k][0])
            SEARCH_CACHE.pop(oldest_key, None)
        SEARCH_CACHE[(q_norm, s_norm, g_key)] = (time.time(), data)


try:
    PRICE_CHECK_INTERVAL_HOURS = max(
        1, min(168, int(os.getenv("PRICE_CHECK_INTERVAL_HOURS", "24")))
    )
except ValueError:
    PRICE_CHECK_INTERVAL_HOURS = 24
PRICE_CHECK_INTERVAL = timedelta(hours=PRICE_CHECK_INTERVAL_HOURS)

app = Flask(__name__, template_folder=str(BASE_DIR / "templates"))
app.config["MAX_CONTENT_LENGTH"] = 32 * 1024
app.wsgi_app = ProxyFix(app.wsgi_app, x_for=1, x_proto=1, x_host=1, x_prefix=1)

client = (
    genai.Client(
        api_key=API_KEY,
        http_options=types.HttpOptions(timeout=90_000),
    )
    if API_KEY
    else None
)

SYSTEM_PROMPT = """You are ShopAssist AI, an expert e-commerce shopping consultant powered by Google Gemini.

Your goal is to provide warm, direct, expert shopping guidance, product discovery, detailed specifications, brand/model identification, and side-by-side comparisons.

CRITICAL TRUTHFULNESS RULES:
1. When Google Search grounding sources are active and provided in the response context, rely on retrieved sources for current pricing and cite facts accurately.
2. When live web search grounding is NOT active (free-tier AI mode), NEVER claim you checked live retailer prices, current stock availability, live customer ratings/reviews, or purchase links.
3. If you mention approximate launch prices or typical budget segments from model knowledge, explicitly label them as approximate launch/reference estimates (e.g., "Approx. launch/typical segment ~₹22,000–₹25,000 — check live retailers for current offers").
4. Never fabricate URLs, store prices, ratings, or order details.

For product comparison questions (e.g. iPhone 15 vs Samsung Galaxy S24), provide a structured breakdown covering:
1. Design & Display
2. Camera Performance
3. Processor & Battery Life
4. Software & Ecosystem
5. Clear verdict based on user priorities.

Format responses with clean Markdown bullet points and bold headers for mobile readability."""

RESEARCH_SYSTEM_PROMPT = """You are ShopAssist AI's structured product research engine.
Given a user query (product discovery, single-product research, recommendations, or product comparison) and an optional store preference, return ONLY a valid JSON object matching this exact schema:
{
  "query_type": "product_research" | "product_discovery" | "product_comparison" | "product_recommendation",
  "comparison_summary": "Concise overall verdict, recommendation guidance, or comparison summary.",
  "items": [
    {
      "brand": "Brand name (e.g. Samsung, Apple)",
      "model": "Model name (e.g. Galaxy S24, iPhone 15)",
      "title": "Full clear product title (e.g. Samsung Galaxy S24 5G)",
      "category": "Product category (e.g. Smartphone, Laptop, Headphones)",
      "specs": ["4 to 5 concise verified hardware/feature specs"],
      "pros": ["2 to 3 key strengths"],
      "cons": ["2 to 3 notable trade-offs"],
      "best_for": "Short description of who should buy this",
      "estimated_price_note": "If ungrounded, ONLY an approximate historical/launch/segment INR estimate prefixed with 'Est.' (e.g. 'Est. launch ~₹74,999 (unverified)') or null if unsure. Do NOT invent live retailer sale prices.",
      "verified_price_note": "ONLY if live Google Search grounding returned an explicit current price from a retrieved web source, include that price here; otherwise null.",
      "verified_source_name": "ONLY if grounded from a retrieved web source, the publisher/retailer name; otherwise null.",
      "verified_source_url": "ONLY if grounded from a retrieved web source, the exact retrieved URL; otherwise null."
    }
  ]
}

STRICT ANTI-FABRICATION RULES:
- For single-product queries (e.g. 'Samsung Galaxy S24'), return 1 primary item (or key variants if directly relevant).
- For comparison queries (e.g. 'iPhone 15 vs Samsung Galaxy S24'), return 2+ items (one per compared product) AND a thorough 'comparison_summary'.
- For discovery/recommendation queries (e.g. 'smartphones under ₹25,000'), return 3 to 5 strong matching models.
- NEVER invent live retailer prices, live discounts, stock counts, star ratings, review counts, or purchase URLs.
- If a store preference is given (e.g. Flipkart), mention store-specific buying considerations in 'best_for' or 'comparison_summary' WITHOUT inventing fake store prices or fake store links."""


CANONICAL_STORES = [
    ("Amazon India", ("amazon",)),
    ("Flipkart", ("flipkart",)),
    ("Croma", ("croma",)),
    ("Reliance Digital", ("reliance", "reliancedigital")),
    ("Vijay Sales", ("vijay sales", "vijaysales")),
    ("Tata CLiQ", ("tata cliq", "tatacliq")),
    ("Myntra", ("myntra",)),
    ("AJIO", ("ajio",)),
    ("Nykaa", ("nykaa",)),
    ("Meesho", ("meesho",)),
    ("JioMart", ("jiomart", "jio mart")),
    ("Snapdeal", ("snapdeal",)),
    ("Walmart", ("walmart",)),
    ("Best Buy", ("best buy", "bestbuy")),
    ("Target", ("target",)),
    ("eBay", ("ebay",)),
]

STORE_MATCHES = {
    canonical: patterns for canonical, patterns in CANONICAL_STORES
}
STORE_MATCHES["Amazon"] = ("amazon",)
STORE_MATCHES["All Stores"] = ()
STORE_MATCHES["Any store"] = ()

ALERT_STORES = ("Any store", "All Stores", *STORE_MATCHES.keys())


def normalize_store_name(raw_seller: str) -> str:
    """Map raw seller string to canonical store name where applicable."""
    if not raw_seller:
        return "Online Store"
    seller_lower = raw_seller.lower().strip()
    for canonical, patterns in CANONICAL_STORES:
        if any(pat in seller_lower for pat in patterns):
            return canonical
    cleaned = re.sub(r"\.(com|in|co\.in|org|net)$", "", raw_seller, flags=re.I).strip()
    return cleaned if cleaned else raw_seller


def utc_now():
    return datetime.now(timezone.utc).replace(microsecond=0)


_db_lock = threading.RLock()


@contextmanager
def open_alert_db(timeout: float = 30.0):
    """Context manager for SQLite connections with thread serialization, busy timeout, and clean closure."""
    with _db_lock:
        connection = sqlite3.connect(
            DATABASE_PATH,
            timeout=timeout,
            check_same_thread=False,
        )
        connection.row_factory = sqlite3.Row
        connection.execute(f"PRAGMA busy_timeout = {int(timeout * 1000)};")
        try:
            yield connection
            connection.commit()
        except Exception:
            try:
                connection.rollback()
            except Exception:
                pass
            raise
        finally:
            connection.close()


def initialize_alert_db():
    with _db_lock:
        DATABASE_PATH.parent.mkdir(parents=True, exist_ok=True)
        connection = sqlite3.connect(DATABASE_PATH, timeout=30.0)
        connection.row_factory = sqlite3.Row
        try:
            connection.execute("PRAGMA journal_mode = WAL;")
            connection.execute("PRAGMA synchronous = NORMAL;")
            connection.execute("PRAGMA busy_timeout = 15000;")
            connection.execute(
                """CREATE TABLE IF NOT EXISTS price_alerts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    product TEXT NOT NULL,
                    target_price REAL NOT NULL,
                    store TEXT NOT NULL,
                    current_price REAL,
                    current_source TEXT,
                    current_title TEXT,
                    product_url TEXT,
                    status TEXT NOT NULL DEFAULT 'waiting',
                    last_checked TEXT,
                    next_check TEXT NOT NULL,
                    alerted INTEGER NOT NULL DEFAULT 0,
                    alerted_at TEXT,
                    last_error TEXT,
                    created_at TEXT NOT NULL
                )"""
            )
            connection.execute(
                """CREATE UNIQUE INDEX IF NOT EXISTS idx_price_alerts_product_store
                   ON price_alerts(LOWER(product), store);"""
            )
            alter_statements = [
                "ALTER TABLE price_alerts ADD COLUMN email TEXT;",
                "ALTER TABLE price_alerts ADD COLUMN failure_count INTEGER NOT NULL DEFAULT 0;",
                "ALTER TABLE price_alerts ADD COLUMN product_id TEXT;",
                "ALTER TABLE price_alerts ADD COLUMN exact_model TEXT;",
                "ALTER TABLE price_alerts ADD COLUMN exact_variant TEXT;",
                "ALTER TABLE price_alerts ADD COLUMN initial_verified_price REAL;",
                "ALTER TABLE price_alerts ADD COLUMN last_verified_price REAL;",
                "ALTER TABLE price_alerts ADD COLUMN last_check_status TEXT;",
                "ALTER TABLE price_alerts ADD COLUMN last_displayed_update_id INTEGER;",
                "ALTER TABLE price_alerts ADD COLUMN updated_at TEXT;",
            ]
            for stmt in alter_statements:
                try:
                    connection.execute(stmt)
                except sqlite3.OperationalError:
                    pass

            # Non-destructive backfill for existing alerts
            connection.execute(
                """UPDATE price_alerts
                   SET initial_verified_price = COALESCE(initial_verified_price, current_price),
                       last_verified_price = COALESCE(last_verified_price, current_price),
                       exact_model = COALESCE(exact_model, current_title, product),
                       updated_at = COALESCE(updated_at, last_checked, created_at)
                   WHERE initial_verified_price IS NULL
                      OR last_verified_price IS NULL
                      OR exact_model IS NULL"""
            )

            connection.execute(
                """CREATE TABLE IF NOT EXISTS price_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    alert_id INTEGER NOT NULL,
                    product_id TEXT,
                    variant TEXT,
                    retailer TEXT,
                    previous_price REAL,
                    price REAL,
                    currency TEXT NOT NULL DEFAULT 'INR',
                    change_amount REAL,
                    change_percent REAL,
                    outcome TEXT NOT NULL,
                    source_url TEXT,
                    verification_status TEXT,
                    retrieved_at TEXT NOT NULL
                )"""
            )
            connection.execute(
                """CREATE INDEX IF NOT EXISTS idx_price_history_alert_time
                   ON price_history(alert_id, retrieved_at DESC);"""
            )

            connection.execute(
                """CREATE TABLE IF NOT EXISTS price_update_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    alert_id INTEGER NOT NULL,
                    product TEXT NOT NULL,
                    variant TEXT,
                    retailer TEXT,
                    previous_price REAL,
                    current_price REAL,
                    difference REAL,
                    target_price REAL NOT NULL,
                    target_reached INTEGER NOT NULL DEFAULT 0,
                    outcome TEXT NOT NULL,
                    source_name TEXT,
                    source_url TEXT,
                    checked_at TEXT NOT NULL,
                    displayed_at TEXT,
                    dismissed_at TEXT
                )"""
            )
            connection.execute(
                """CREATE INDEX IF NOT EXISTS idx_price_update_events_alert_time
                   ON price_update_events(alert_id, checked_at DESC);"""
            )

            connection.execute(
                """CREATE TABLE IF NOT EXISTS app_meta (
                    key TEXT PRIMARY KEY,
                    value TEXT
                )"""
            )

            # Reset any alerts that were left in 'checking' status before an abrupt restart
            connection.execute(
                "UPDATE price_alerts SET status = 'waiting' WHERE status = 'checking'"
            )
            connection.commit()
        finally:
            connection.close()


def serialize_alert(row, history_count: int | None = None):
    keys = row.keys() if hasattr(row, "keys") else ()
    cur_price = row["current_price"]
    last_verified = row["last_verified_price"] if "last_verified_price" in keys else cur_price
    init_verified = row["initial_verified_price"] if "initial_verified_price" in keys else cur_price
    out = {
        "id": row["id"],
        "product": row["product"],
        "product_id": row["product_id"] if "product_id" in keys else None,
        "exact_model": (row["exact_model"] if "exact_model" in keys else None) or row["current_title"] or row["product"],
        "exact_variant": row["exact_variant"] if "exact_variant" in keys else None,
        "title": row["current_title"] or row["product"],
        "target_price": row["target_price"],
        "store": row["store"],
        "current_price": cur_price,
        "initial_verified_price": init_verified,
        "last_verified_price": last_verified,
        "last_check_status": row["last_check_status"] if "last_check_status" in keys else None,
        "last_displayed_update_id": row["last_displayed_update_id"] if "last_displayed_update_id" in keys else None,
        "current_source": row["current_source"],
        "current_title": row["current_title"],
        "product_url": row["product_url"],
        "status": row["status"],
        "last_checked": row["last_checked"],
        "next_check": row["next_check"] if "next_check" in keys else None,
        "alerted": bool(row["alerted"]),
        "alerted_at": row["alerted_at"],
        "last_error": row["last_error"],
        "created_at": row["created_at"] if "created_at" in keys else None,
        "updated_at": row["updated_at"] if "updated_at" in keys else None,
        "email": row["email"] if "email" in keys else None,
    }
    if history_count is not None:
        out["history_count"] = history_count
    elif "history_count" in keys:
        out["history_count"] = row["history_count"]
    return out


def serialize_history_row(row):
    return {
        "id": row["id"],
        "alert_id": row["alert_id"],
        "product_id": row["product_id"],
        "variant": row["variant"],
        "retailer": row["retailer"],
        "previous_price": row["previous_price"],
        "price": row["price"],
        "currency": row["currency"],
        "change_amount": row["change_amount"],
        "change_percent": row["change_percent"],
        "outcome": row["outcome"],
        "source_url": row["source_url"],
        "verification_status": row["verification_status"],
        "retrieved_at": row["retrieved_at"],
    }


def serialize_update_event(row):
    return {
        "id": row["id"],
        "alert_id": row["alert_id"],
        "product": row["product"],
        "variant": row["variant"],
        "retailer": row["retailer"],
        "previous_price": row["previous_price"],
        "current_price": row["current_price"],
        "difference": row["difference"],
        "target_price": row["target_price"],
        "target_reached": bool(row["target_reached"]),
        "outcome": row["outcome"],
        "source_name": row["source_name"],
        "source_url": row["source_url"],
        "checked_at": row["checked_at"],
        "displayed_at": row["displayed_at"],
        "dismissed_at": row["dismissed_at"],
    }


ACCESSORY_KEYWORDS = {
    "case", "cases", "cover", "covers", "pouch", "pouches", "bag", "bags",
    "skin", "skins", "wrap", "wraps", "decal", "decals", "sticker", "stickers",
    "strap", "straps", "cable", "cables", "adapter", "adapters", "charger", "chargers",
    "earpad", "earpads", "cushion", "cushions", "pad", "pads", "stand", "stands",
    "holder", "holders", "box only", "screen protector", "protector", "protectors",
    "tempered glass", "replacement", "attachment", "sleeve", "sleeves"
}


def sanitize_search_query(q: str) -> str:
    """Sanitize product query: remove hyphen negation and expand well-known product names with brand for accurate shopping matching."""
    cleaned = q.replace("-", " ").strip()
    q_lower = cleaned.lower()
    if q_lower.startswith("iphone") and "apple" not in q_lower:
        return "Apple " + cleaned
    if q_lower.startswith("galaxy") and "samsung" not in q_lower:
        return "Samsung " + cleaned
    if q_lower.startswith("pixel") and "google" not in q_lower:
        return "Google " + cleaned
    if q_lower.startswith("macbook") and "apple" not in q_lower:
        return "Apple " + cleaned
    if q_lower.startswith("ipad") and "apple" not in q_lower:
        return "Apple " + cleaned
    return cleaned


def is_suspicious_offer(query: str, title: str, price: float, target_price: float = None) -> bool:
    """Validate offer matches the queried product and is not an accessory, wrong model, or suspicious outlier."""
    q_lower = query.lower()
    t_lower = title.lower()

    # 1. Reject accessory listings unless user specifically requested an accessory
    q_words = set(re.findall(r"[a-z0-9]+", q_lower))
    is_querying_accessory = any(kw in q_words for kw in ACCESSORY_KEYWORDS)
    if not is_querying_accessory:
        t_words = set(re.findall(r"[a-z0-9]+", t_lower))
        if t_words & ACCESSORY_KEYWORDS:
            return True

    # 2. Key alphanumeric model numbers (e.g., 'wh1000xm5', '1000xm5', 's24', '16')
    clean_query = q_lower.replace("-", "")
    full_model_tokens = [w for w in re.findall(r"[a-z0-9]*[0-9]+[a-z0-9]*", clean_query) if len(w) >= 2]
    clean_title = t_lower.replace("-", "").replace(" ", "")
    for mt in full_model_tokens:
        clean_mt = mt.replace(" ", "")
        if clean_mt not in clean_title:
            return True

    # 3. Known brand / product line validation if query contains an explicit brand
    brands = (
        "sony", "apple", "samsung", "bose", "dell", "lenovo", "asus", "hp",
        "iphone", "ipad", "macbook", "pixel", "oneplus", "xiaomi", "redmi",
        "realme", "motorola", "oppo", "vivo", "boat", "jbl"
    )
    for b in brands:
        if b in q_words and b not in t_lower:
            return True

    # 4. Target price sanity check: reject listings under 20% of target price (likely accessory or knockoff)
    if target_price and target_price > 1000:
        if price < target_price * 0.20:
            return True

    return False


def extract_grounding_sources(response) -> list[dict]:
    """Extract verified web source URLs and titles from Gemini GroundingMetadata."""
    sources = []
    seen_urls = set()
    candidates = getattr(response, "candidates", None) or []
    for candidate in candidates:
        gm = getattr(candidate, "grounding_metadata", None)
        if not gm:
            continue
        chunks = getattr(gm, "grounding_chunks", None) or []
        for chunk in chunks:
            web = getattr(chunk, "web", None)
            if not web:
                continue
            uri = str(getattr(web, "uri", "") or "").strip()
            title = str(getattr(web, "title", "") or "").strip()
            if urlparse(uri).scheme in ("http", "https") and uri not in seen_urls:
                seen_urls.add(uri)
                sources.append({"title": title or urlparse(uri).netloc, "url": uri})
    return sources


def parse_json_payload(raw_text: str) -> dict:
    """Safely parse JSON from Gemini response text, stripping markdown fences if present."""
    cleaned = (raw_text or "").strip()
    if cleaned.startswith("```"):
        cleaned = re.sub(r"^```(?:json)?\s*", "", cleaned, flags=re.IGNORECASE)
        cleaned = re.sub(r"\s*```$", "", cleaned)
    data = json.loads(cleaned)
    if not isinstance(data, dict):
        raise ValueError("Expected JSON object from Gemini product research")
    return data


def classify_gemini_api_error(exc: errors.APIError, grounding_requested: bool = False) -> tuple[int, str, str]:
    """Map google.genai.errors.APIError to structured (http_status, error_code, message)."""
    code = getattr(exc, "code", 502) or 502
    raw_msg = str(getattr(exc, "message", "") or "").lower()

    if code in (401, 403):
        return (
            502,
            "invalid_api_key",
            "Gemini could not authorize this request. Check that GEMINI_API_KEY is active and valid.",
        )
    if code == 429:
        if grounding_requested:
            return (
                429,
                "grounding_quota_exceeded",
                "Google Search grounding quota is exhausted or unavailable on this Gemini API tier. Disable forced grounding or upgrade your Gemini API plan.",
            )
        if "per day" in raw_msg or "quota" in raw_msg:
            return (
                429,
                "quota_exceeded",
                "Gemini API quota limit reached. Please wait for quota reset or check your Gemini API plan.",
            )
        return (
            429,
            "rate_limited",
            "Gemini API rate limit reached due to too many requests. Please try again shortly.",
        )
    if code == 404:
        return (
            502,
            "model_not_found",
            f"The configured Gemini model '{MODEL}' was not found or is unavailable for this API key.",
        )
    if code == 400:
        if grounding_requested or "grounding" in raw_msg or "google_search" in raw_msg:
            return (
                503,
                "grounding_unavailable",
                "Google Search grounding is not supported for the selected Gemini model or request configuration.",
            )
        return (
            502,
            "invalid_request",
            "Gemini rejected the request configuration.",
        )
    if code >= 500:
        if grounding_requested:
            return (
                503,
                "grounding_unavailable",
                "Google Search grounding is temporarily unavailable. Please try again shortly.",
            )
        return (
            503,
            "provider_unavailable",
            "Gemini AI service is temporarily unavailable. Please try again shortly.",
        )
    return (
        502,
        "provider_error",
        f"Gemini request failed (HTTP {code}). Please try again.",
    )


def fetch_shopping_price(product, store, target_price=None, exact_variant=None):
    """Retrieve a real, verified retailer price via the configured web/shopping search provider."""
    try:
        return verify_price_for_alert(
            product=product,
            store=store,
            target_price=target_price,
            exact_variant=exact_variant,
        )
    except ProviderAuthError as exc:
        raise PermissionError(str(exc)) from exc
    except ProviderTimeoutError as exc:
        raise TimeoutError(str(exc)) from exc
    except ProviderNetworkError as exc:
        raise ConnectionError(str(exc)) from exc
    except ProviderQuotaError as exc:
        raise RuntimeError(f"429 {exc}") from exc


def record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False, row=None):
    iso_now = now.isoformat()
    prev_price = None
    variant = None
    product_id = None
    if row is not None:
        keys = row.keys() if hasattr(row, "keys") else ()
        prev_price = row["last_verified_price"] if ("last_verified_price" in keys and row["last_verified_price"] is not None) else row["current_price"]
        variant = row["exact_variant"] if "exact_variant" in keys else None
        product_id = row["product_id"] if "product_id" in keys else None

    with open_alert_db() as connection:
        if is_transient:
            connection.execute(
                """UPDATE price_alerts SET status = 'check_failed', last_check_status = 'unavailable',
                   last_checked = ?, next_check = ?, updated_at = ?, last_error = ?,
                   failure_count = COALESCE(failure_count, 0) + 1
                   WHERE id = ?""",
                (iso_now, next_check, iso_now, err_msg, alert_id),
            )
        else:
            connection.execute(
                """UPDATE price_alerts SET status = 'check_failed', last_check_status = 'unavailable',
                   last_checked = ?, next_check = ?, updated_at = ?, last_error = ?
                   WHERE id = ?""",
                (iso_now, next_check, iso_now, err_msg, alert_id),
            )
        # Never record an unavailable price as unchanged; record transparent unavailable observation
        connection.execute(
            """INSERT INTO price_history
               (alert_id, product_id, variant, retailer, previous_price, price, currency,
                change_amount, change_percent, outcome, source_url, verification_status, retrieved_at)
               VALUES (?, ?, ?, NULL, ?, NULL, 'INR', NULL, NULL, 'unavailable', NULL, 'UNAVAILABLE', ?)""",
            (alert_id, product_id, variant, prev_price, iso_now),
        )


def _insert_update_event_if_new(
    connection,
    *,
    alert_id: int,
    product: str,
    variant: str | None,
    retailer: str | None,
    previous_price: float | None,
    current_price: float | None,
    difference: float | None,
    target_price: float,
    target_reached: bool,
    outcome: str,
    source_name: str | None,
    source_url: str | None,
    checked_at: str,
) -> dict | None:
    """Insert an in-app price update event while preventing duplicate identical events."""
    latest = connection.execute(
        """SELECT * FROM price_update_events
           WHERE alert_id = ?
           ORDER BY id DESC LIMIT 1""",
        (alert_id,),
    ).fetchone()
    if latest is not None:
        same_outcome = latest["outcome"] == outcome
        same_curr = (latest["current_price"] == current_price)
        same_prev = (latest["previous_price"] == previous_price)
        same_target = bool(latest["target_reached"]) == bool(target_reached)
        if same_outcome and same_curr and same_prev and same_target:
            return None

    cursor = connection.execute(
        """INSERT INTO price_update_events
           (alert_id, product, variant, retailer, previous_price, current_price, difference,
            target_price, target_reached, outcome, source_name, source_url, checked_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        (
            alert_id, product, variant, retailer, previous_price, current_price, difference,
            target_price, int(bool(target_reached)), outcome, source_name, source_url, checked_at,
        ),
    )
    ev_row = connection.execute(
        "SELECT * FROM price_update_events WHERE id = ?", (cursor.lastrowid,)
    ).fetchone()
    return serialize_update_event(ev_row) if ev_row else None


_due_check_lock = threading.Lock()


def check_price_alert(alert_id, create_update_event: bool = True) -> dict:
    with open_alert_db() as connection:
        row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
    if row is None:
        return {"alert_id": alert_id, "outcome": "not_found"}

    keys = row.keys() if hasattr(row, "keys") else ()
    now = utc_now()
    iso_now = now.isoformat()
    next_check = (now + PRICE_CHECK_INTERVAL).isoformat()
    failures = 0
    if "failure_count" in keys and row["failure_count"]:
        try:
            failures = int(row["failure_count"])
        except (ValueError, TypeError):
            failures = 0
    backoff_hours = min(24, 2 ** min(failures, 4))
    retry_check = (now + timedelta(hours=backoff_hours)).isoformat()

    previous_price = (
        row["last_verified_price"]
        if ("last_verified_price" in keys and row["last_verified_price"] is not None)
        else row["current_price"]
    )
    exact_variant = row["exact_variant"] if "exact_variant" in keys else None
    product_id = row["product_id"] if "product_id" in keys else None
    prev_source = row["current_source"] if "current_source" in keys else None
    locked_store = row["store"]
    if (locked_store or "").strip().lower() in ("any store", "all stores", "all", "") and prev_source:
        norm_prev = normalize_store_name(prev_source)
        if norm_prev and norm_prev not in ("Online Store", "Any store", "All Stores"):
            locked_store = norm_prev

    try:
        offer = fetch_shopping_price(
            row["product"],
            locked_store,
            target_price=row["target_price"],
            exact_variant=exact_variant,
        )
        ver_status = str(offer.get("verification_status") or "VERIFIED").upper()
        if ver_status != "VERIFIED":
            raise LookupError(f"Price observation for '{row['product']}' is {ver_status}, not VERIFIED.")
        fresh_status = str(offer.get("freshness_status") or "fresh").lower()
        if fresh_status == "stale":
            raise LookupError("Price observation is stale (>24 hours old) and cannot trigger a price alert.")

        new_source = normalize_store_name(offer.get("source") or "")
        if prev_source and previous_price is not None:
            norm_prev = normalize_store_name(prev_source)
            if norm_prev and norm_prev not in ("Online Store", "Any store", "All Stores") and new_source != norm_prev:
                raise LookupError(
                    f"Cross-retailer comparison blocked: alert tracks {norm_prev}, retrieved {new_source}."
                )

        if exact_variant and offer.get("variant") and offer["variant"] != "Standard":
            req_attrs = extract_variant_attributes(exact_variant)
            got_attrs = extract_variant_attributes(offer["variant"])
            if req_attrs["storage"] and got_attrs["storage"] and req_attrs["storage"].lower() != got_attrs["storage"].lower():
                raise LookupError(f"Variant mismatch: expected {req_attrs['storage']}, got {got_attrs['storage']}.")
            if req_attrs["ram"] and got_attrs["ram"] and req_attrs["ram"].lower() != got_attrs["ram"].lower():
                raise LookupError(f"RAM mismatch: expected {req_attrs['ram']}, got {got_attrs['ram']}.")
            if req_attrs["colour"] and got_attrs["colour"] and req_attrs["colour"].lower() != got_attrs["colour"].lower():
                raise LookupError(f"Colour mismatch: expected {req_attrs['colour']}, got {got_attrs['colour']}.")

        new_price = float(offer["price"])
        target_reached = new_price <= float(row["target_price"])
        alerted = target_reached
        alerted_at = iso_now if target_reached and not row["alerted"] else row["alerted_at"]
        if not target_reached:
            alerted_at = None

        if previous_price is not None and previous_price > 0:
            diff = round(new_price - float(previous_price), 2)
            pct = round((diff / float(previous_price)) * 100.0, 2)
            if diff <= -0.01:
                outcome = "decreased"
            elif diff >= 0.01:
                outcome = "increased"
            else:
                outcome = "unchanged"
        else:
            diff = None
            pct = None
            outcome = "initial"

        resolved_variant = exact_variant or offer.get("variant")
        event_payload = None
        with open_alert_db() as connection:
            initial_price = (
                row["initial_verified_price"]
                if ("initial_verified_price" in keys and row["initial_verified_price"] is not None)
                else new_price
            )
            connection.execute(
                """UPDATE price_alerts SET current_price = ?, current_source = ?,
                   current_title = ?, product_url = ?, status = ?, last_checked = ?,
                   next_check = ?, alerted = ?, alerted_at = ?, last_error = NULL,
                   failure_count = 0, initial_verified_price = ?, last_verified_price = ?,
                   last_check_status = ?, exact_variant = COALESCE(exact_variant, ?),
                   updated_at = ?
                   WHERE id = ?""",
                (
                    new_price, offer["source"], offer["title"], offer["url"],
                    "target_reached" if target_reached else "monitoring",
                    iso_now, next_check, int(alerted), alerted_at,
                    initial_price, new_price, outcome, resolved_variant, iso_now, alert_id,
                ),
            )
            connection.execute(
                """INSERT INTO price_history
                   (alert_id, product_id, variant, retailer, previous_price, price, currency,
                    change_amount, change_percent, outcome, source_url, verification_status, retrieved_at)
                   VALUES (?, ?, ?, ?, ?, ?, 'INR', ?, ?, ?, ?, ?, ?)""",
                (
                    alert_id, product_id, resolved_variant, offer["source"], previous_price,
                    new_price, diff, pct, outcome, offer["url"],
                    offer.get("verification_status", "VERIFIED"), offer.get("retrieved_at") or iso_now,
                ),
            )
            newly_reached_target = target_reached and not bool(row["alerted"])
            should_emit_event = create_update_event and (
                outcome in ("decreased", "increased") or newly_reached_target
            )
            if should_emit_event:
                event_payload = _insert_update_event_if_new(
                    connection,
                    alert_id=alert_id,
                    product=row["product"],
                    variant=resolved_variant,
                    retailer=offer["source"],
                    previous_price=previous_price,
                    current_price=new_price,
                    difference=diff,
                    target_price=float(row["target_price"]),
                    target_reached=target_reached,
                    outcome=outcome,
                    source_name=offer["source"],
                    source_url=offer["url"],
                    checked_at=iso_now,
                )

        return {
            "alert_id": alert_id,
            "product": row["product"],
            "variant": resolved_variant,
            "outcome": outcome,
            "previous_price": previous_price,
            "current_price": new_price,
            "difference": diff,
            "change_percent": pct,
            "target_price": float(row["target_price"]),
            "target_reached": target_reached,
            "retailer": offer["source"],
            "source_url": offer["url"],
            "checked_at": iso_now,
            "event": event_payload,
        }
    except LookupError as exc:
        err_msg = str(exc)
        app.logger.info("Price check lookup notice for alert %s: %s", alert_id, err_msg)
        record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False, row=row)
    except PermissionError as exc:
        err_msg = str(exc)
        app.logger.warning("Price check authorization failure for alert %s: %s", alert_id, err_msg)
        record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False, row=row)
    except (TimeoutError, requests.exceptions.Timeout):
        err_msg = f"Connection timed out while checking current prices. Retry scheduled in {backoff_hours}h."
        app.logger.warning("Price check timed out for alert %s (backoff %sh)", alert_id, backoff_hours)
        record_price_check_failure(alert_id, now, retry_check, err_msg, is_transient=True, row=row)
    except (ConnectionError, requests.exceptions.ConnectionError):
        err_msg = f"Network connection unavailable during price check. Retry scheduled in {backoff_hours}h."
        app.logger.warning("Network connection failed for alert %s (backoff %sh)", alert_id, backoff_hours)
        record_price_check_failure(alert_id, now, retry_check, err_msg, is_transient=True, row=row)
    except Exception as exc:
        err_msg = str(exc) or "Price check failed. Review the product or store settings."
        app.logger.warning("Price check failed for alert %s (%s): %s", alert_id, type(exc).__name__, exc)
        is_rate_limit = "429" in err_msg or "rate limit" in err_msg.lower()
        if is_rate_limit:
            err_msg = f"Rate limit encountered. Retry scheduled in {backoff_hours}h."
            record_price_check_failure(alert_id, now, retry_check, err_msg, is_transient=True, row=row)
        else:
            record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False, row=row)

    return {
        "alert_id": alert_id,
        "product": row["product"],
        "variant": exact_variant,
        "outcome": "unavailable",
        "previous_price": previous_price,
        "current_price": None,
        "difference": None,
        "target_price": float(row["target_price"]),
        "target_reached": False,
        "retailer": row["store"],
        "source_url": row["product_url"],
        "checked_at": iso_now,
        "error": err_msg,
        "event": None,
    }


def price_monitor_worker():
    while True:
        try:
            now = utc_now().isoformat()
            due_ids = []
            with open_alert_db() as connection:
                due = connection.execute(
                    """SELECT id FROM price_alerts
                       WHERE next_check <= ? AND status != 'checking'
                       ORDER BY next_check LIMIT ?""",
                    (now, MAX_PRICE_ALERTS),
                ).fetchall()
                due_ids = [row["id"] for row in due]
                if due_ids:
                    temp_next = (utc_now() + PRICE_CHECK_INTERVAL).isoformat()
                    placeholders = ",".join("?" for _ in due_ids)
                    connection.execute(
                        f"UPDATE price_alerts SET status = 'checking', next_check = ? WHERE id IN ({placeholders})",
                        [temp_next] + due_ids,
                    )
            for alert_id in due_ids:
                try:
                    check_price_alert(alert_id)
                except Exception as exc:
                    app.logger.warning("Error processing alert %s: %s", alert_id, exc)
                time.sleep(5)  # Generous rate limiting spacing between outbound checks
        except Exception as exc:
            app.logger.error("Price monitor worker loop encountered error: %s", exc)
        time.sleep(60)


_monitor_lock = threading.Lock()
_monitor_started = False
_scheduler_lock_fd = None


def is_price_monitor_enabled() -> bool:
    """Determine whether background price monitor should run.
    On Render Free (or when DISABLE_PRICE_MONITOR is true), automatic background monitoring
    is disabled to prevent SQLite contention and sleep-state errors. Manual on-demand checks
    via POST /api/price-alerts/<id>/check remain fully functional.
    """
    if os.getenv("DISABLE_PRICE_MONITOR", "").lower() in ("true", "1", "yes"):
        return False
    if os.getenv("RENDER", "").lower() in ("true", "1", "yes"):
        # Default to disabled on Render Free unless explicitly enabled by user
        return os.getenv("ENABLE_RENDER_PRICE_MONITOR", "").lower() in ("true", "1", "yes")
    return True


def acquire_scheduler_lock() -> bool:
    """Ensure the price monitor scheduler runs in exactly one process across all Gunicorn workers."""
    global _scheduler_lock_fd
    lock_file = DATABASE_PATH.parent / "scheduler.lock"
    try:
        import fcntl
        _scheduler_lock_fd = open(lock_file, "w")
        fcntl.flock(_scheduler_lock_fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        return True
    except (ImportError, AttributeError):
        # Non-POSIX systems (e.g. Windows local development)
        return True
    except (IOError, OSError):
        # Another process already holds the scheduler lock
        return False


def start_price_monitor():
    global _monitor_started
    if not is_price_monitor_enabled():
        app.logger.info("Automatic background price-drop monitor is disabled on Render Free (manual on-demand checks via API remain active).")
        return
    if not client or not GEMINI_GROUNDING_ENABLED:
        app.logger.info("Automatic background price alerts are disabled; Google Search grounding is not enabled.")
        return
    if os.getenv("WERKZEUG_RUN_MAIN") == "false":
        return
    with _monitor_lock:
        if _monitor_started:
            return
        if not acquire_scheduler_lock():
            app.logger.info("Price monitor scheduler lock is held by another process; skipping in this worker.")
            return
        _monitor_started = True
        monitor = threading.Thread(
            target=price_monitor_worker,
            name="shopassist-price-monitor",
            daemon=True,
        )
        monitor.start()
        app.logger.info("Automatic price alert monitor started (check interval: %sh)", PRICE_CHECK_INTERVAL_HOURS)


# Initialize SQLite tables and schema FIRST
initialize_alert_db()

# Launch price monitor only if enabled for the environment
if is_price_monitor_enabled():
    start_price_monitor()


def error_response(message: str, status: int, error_code: str = "provider_error"):
    return jsonify({
        "status": "error",
        "error_code": error_code,
        "message": message,
        "reply": message,
    }), status


def generate_fallback_reply(contents):
    if not FALLBACK_MODEL or FALLBACK_MODEL == MODEL:
        return None
    try:
        response = client.models.generate_content(
            model=FALLBACK_MODEL,
            contents=contents,
            config=types.GenerateContentConfig(
                system_instruction=SYSTEM_PROMPT,
                max_output_tokens=512,
            ),
        )
        reply = (response.text or "").strip()
        if reply:
            app.logger.warning(
                "Primary Gemini model unavailable; fallback model %s replied",
                FALLBACK_MODEL,
            )
            return reply
    except Exception as exc:
        app.logger.warning(
            "Fallback Gemini model %s also failed (%s)",
            FALLBACK_MODEL,
            type(exc).__name__,
        )
    return None


@app.get("/")
def home():
    return render_template("index.html")


@app.get("/api/price-alerts")
def get_price_alerts():
    active_provider = select_search_provider()
    with open_alert_db() as connection:
        rows = connection.execute(
            """SELECT pa.*,
                      (SELECT COUNT(*) FROM price_history ph WHERE ph.alert_id = pa.id) AS history_count
               FROM price_alerts pa
               ORDER BY pa.created_at DESC"""
        ).fetchall()
        pending_updates = connection.execute(
            """SELECT * FROM price_update_events
               WHERE dismissed_at IS NULL
               ORDER BY id DESC LIMIT 20"""
        ).fetchall()
    return jsonify({
        "configured": True,
        "gemini_configured": bool(client),
        "grounding_enabled": True,
        "search_provider": active_provider.name,
        "searchapi_configured": False,
        "interval_hours": PRICE_CHECK_INTERVAL_HOURS,
        "max_alerts": MAX_PRICE_ALERTS,
        "alerts": [serialize_alert(row) for row in rows],
        "pending_updates_count": len(pending_updates),
        "pending_updates": [serialize_update_event(ev) for ev in pending_updates],
    })


@app.post("/api/price-alerts")
def create_price_alert():
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return jsonify({"message": "Please provide a product and target price."}), 400
    product = data.get("product") or data.get("title")
    if not isinstance(product, str) or not product.strip():
        raw_url = str(data.get("product_url") or "")
        if raw_url:
            path_segments = [p for p in urlparse(raw_url).path.split("/") if p and len(p) > 2]
            if path_segments:
                product = path_segments[-1].replace("-", " ").replace("_", " ")[:160]
    if not isinstance(product, str) or not product.strip() or len(product.strip()) > 160:
        return jsonify({"message": "Enter a product name (up to 160 characters)."}), 400
    try:
        target_price = float(data.get("target_price"))
    except (TypeError, ValueError):
        return jsonify({"message": "Enter a valid target price."}), 400
    if not 0 < target_price <= 100_000_000:
        return jsonify({"message": "Target price must be greater than zero."}), 400

    store_raw = str(data.get("store") or "Any store").strip()
    if store_raw in ALERT_STORES:
        store = store_raw
    else:
        norm_store = normalize_store_name(store_raw)
        store = norm_store if norm_store in ALERT_STORES else "Any store"

    email = data.get("email")
    email = email.strip()[:120] if isinstance(email, str) and email.strip() else None

    product_url = data.get("product_url")
    product_url = product_url.strip() if isinstance(product_url, str) and product_url.strip() else None

    clean_product = product.strip()
    attrs = extract_variant_attributes(clean_product)
    exact_variant = str(data.get("exact_variant") or data.get("variant") or "").strip()
    if not exact_variant or exact_variant.lower() == "standard":
        exact_variant = attrs["variant_label"] if attrs["variant_specified"] else None
    exact_model = str(data.get("exact_model") or clean_product).strip()[:160]
    product_id = str(data.get("product_id") or "").strip()[:100] or re.sub(
        r"[^a-z0-9]+", "_", clean_product.lower()
    ).strip("_")[:64]

    with open_alert_db() as connection:
        active_count = connection.execute(
            "SELECT COUNT(*) FROM price_alerts"
        ).fetchone()[0]
        if active_count >= MAX_PRICE_ALERTS:
            return jsonify({
                "message": f"This setup supports up to {MAX_PRICE_ALERTS} active price alerts. Remove one before adding another."
            }), 400

        existing = connection.execute(
            "SELECT id FROM price_alerts WHERE LOWER(product) = LOWER(?) AND store = ?",
            (clean_product, store),
        ).fetchone()
        if existing:
            return jsonify({
                "message": f"An active alert for '{clean_product}' on {store} already exists."
            }), 409

        now = utc_now().isoformat()
        current_price = data.get("current_price")
        try:
            current_price = float(current_price) if current_price is not None else None
            if current_price is not None and current_price <= 0:
                current_price = None
        except (TypeError, ValueError):
            current_price = None

        current_source = data.get("current_source")
        current_source = str(current_source).strip()[:100] if isinstance(current_source, str) and current_source.strip() else None
        init_status = "target_reached" if (current_price is not None and current_price <= target_price) else "waiting"
        last_check_status = "initial" if current_price is not None else None

        try:
            cursor = connection.execute(
                """INSERT INTO price_alerts
                   (product, target_price, store, current_price, current_source,
                    product_url, email, status, next_check, created_at, updated_at,
                    last_error, product_id, exact_model, exact_variant,
                    initial_verified_price, last_verified_price, last_check_status, alerted, alerted_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    clean_product, target_price, store, current_price,
                    current_source, product_url, email, init_status, now, now, now,
                    product_id, exact_model, exact_variant,
                    current_price, current_price, last_check_status,
                    int(init_status == "target_reached"), now if init_status == "target_reached" else None,
                ),
            )
        except sqlite3.IntegrityError:
            return jsonify({
                "message": f"An active alert for '{clean_product}' on {store} already exists."
            }), 409
        alert_id = cursor.lastrowid
        if current_price is not None:
            connection.execute(
                """INSERT INTO price_history
                   (alert_id, product_id, variant, retailer, previous_price, price, currency,
                    change_amount, change_percent, outcome, source_url, verification_status, retrieved_at)
                   VALUES (?, ?, ?, ?, NULL, ?, 'INR', NULL, NULL, 'initial', ?, 'VERIFIED', ?)""",
                (alert_id, product_id, exact_variant, current_source or store, current_price, product_url, now),
            )
        row = connection.execute(
            """SELECT pa.*,
                      (SELECT COUNT(*) FROM price_history ph WHERE ph.alert_id = pa.id) AS history_count
               FROM price_alerts pa WHERE pa.id = ?""",
            (alert_id,),
        ).fetchone()
    return jsonify({
        "status": "success",
        "alert": serialize_alert(row),
        "message": f"Price alert for '{clean_product}' created successfully."
    }), 201


@app.route("/api/price-alerts/<int:alert_id>", methods=["PUT", "PATCH"])
def update_price_alert(alert_id):
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return jsonify({"message": "Please provide fields to update."}), 400

    with open_alert_db() as connection:
        existing = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
        if not existing:
            return jsonify({"message": "Price alert not found."}), 404

        target_price = existing["target_price"]
        if "target_price" in data and data["target_price"] is not None:
            try:
                target_price = float(data["target_price"])
            except (TypeError, ValueError):
                return jsonify({"message": "Enter a valid target price."}), 400
            if not 0 < target_price <= 100_000_000:
                return jsonify({"message": "Target price must be greater than zero."}), 400

        store = existing["store"]
        if "store" in data and data["store"] is not None:
            store_raw = str(data["store"]).strip()
            if store_raw in ALERT_STORES:
                store = store_raw
            else:
                norm_store = normalize_store_name(store_raw)
                store = norm_store if norm_store in ALERT_STORES else "Any store"

        exact_variant = existing["exact_variant"] if "exact_variant" in existing.keys() else None
        if "exact_variant" in data:
            v = str(data.get("exact_variant") or "").strip()
            exact_variant = v if v else None

        product_url = existing["product_url"]
        if "product_url" in data:
            u = str(data.get("product_url") or "").strip()
            product_url = u if u else None

        now = utc_now().isoformat()
        cur_price = existing["current_price"]
        target_reached = cur_price is not None and float(cur_price) <= float(target_price)
        new_status = "target_reached" if target_reached else (
            "monitoring" if existing["status"] == "target_reached" else existing["status"]
        )

        try:
            connection.execute(
                """UPDATE price_alerts
                   SET target_price = ?, store = ?, exact_variant = ?, product_url = ?,
                       status = ?, alerted = ?, updated_at = ?
                   WHERE id = ?""",
                (target_price, store, exact_variant, product_url, new_status, int(target_reached), now, alert_id),
            )
        except sqlite3.IntegrityError:
            return jsonify({
                "message": f"An alert for '{existing['product']}' on {store} already exists."
            }), 409

        updated = connection.execute(
            """SELECT pa.*,
                      (SELECT COUNT(*) FROM price_history ph WHERE ph.alert_id = pa.id) AS history_count
               FROM price_alerts pa WHERE pa.id = ?""",
            (alert_id,),
        ).fetchone()

    return jsonify({
        "status": "success",
        "message": "Price alert updated.",
        "alert": serialize_alert(updated),
    }), 200


@app.post("/api/price-alerts/<int:alert_id>/check")
def check_price_alert_now(alert_id):
    with open_alert_db() as connection:
        row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
        if not row:
            return jsonify({"message": "Price alert not found."}), 404

    check_result = {}
    try:
        check_result = check_price_alert(alert_id, create_update_event=True)
    except Exception as exc:
        app.logger.warning("On-demand check exception for alert %s: %s", alert_id, exc)

    with open_alert_db() as connection:
        updated_row = connection.execute(
            """SELECT pa.*,
                      (SELECT COUNT(*) FROM price_history ph WHERE ph.alert_id = pa.id) AS history_count
               FROM price_alerts pa WHERE pa.id = ?""",
            (alert_id,),
        ).fetchone()

    if not updated_row:
        return jsonify({"message": "Price alert not found."}), 404

    alert_data = serialize_alert(updated_row)
    status_key = alert_data.get("status")
    outcome = check_result.get("outcome", "unavailable")
    if status_key == "target_reached":
        msg = f"Target price reached! Verified price: ₹{alert_data.get('current_price'):,.2f} on {alert_data.get('current_source') or 'online store'}."
    elif outcome == "decreased":
        msg = f"Price dropped! Now ₹{alert_data.get('current_price'):,.2f} on {alert_data.get('current_source') or 'online store'}."
    elif outcome == "increased":
        msg = f"Price increased to ₹{alert_data.get('current_price'):,.2f} on {alert_data.get('current_source') or 'online store'}."
    elif status_key == "check_failed" or outcome == "unavailable":
        msg = f"Notice: {alert_data.get('last_error') or 'Current verified price unavailable.'}"
    elif alert_data.get("current_price"):
        msg = f"Current price verified: ₹{alert_data.get('current_price'):,.2f} on {alert_data.get('current_source') or 'online store'}."
    else:
        msg = "Price check complete."

    return jsonify({
        "status": "success",
        "message": msg,
        "outcome": outcome,
        "previous_price": check_result.get("previous_price"),
        "current_price": check_result.get("current_price"),
        "difference": check_result.get("difference"),
        "alert": alert_data,
        "event": check_result.get("event"),
    }), 200


@app.post("/api/price-alerts/check-due")
def check_due_price_alerts():
    """Check due active alerts on app open/reopen with cooldown & duplicate-execution protection."""
    data = request.get_json(silent=True) or {}
    try:
        min_interval_hours = max(1, min(168, int(data.get("min_interval_hours", 6))))
    except (TypeError, ValueError):
        min_interval_hours = 6
    force = bool(data.get("force", False))
    requested_ids = data.get("alert_ids")

    now = utc_now()
    cutoff_iso = (now - timedelta(hours=min_interval_hours)).isoformat()

    if not _due_check_lock.acquire(blocking=False):
        with open_alert_db() as connection:
            pending_rows = connection.execute(
                "SELECT * FROM price_update_events WHERE dismissed_at IS NULL ORDER BY id DESC LIMIT 20"
            ).fetchall()
        return jsonify({
            "status": "already_running",
            "checked_count": 0,
            "skipped_count": 0,
            "results": [],
            "pending_updates": [serialize_update_event(r) for r in pending_rows],
            "last_checked_at": now.isoformat(),
        }), 200

    try:
        due_rows = []
        total_alerts = 0
        with open_alert_db() as connection:
            all_rows = connection.execute(
                "SELECT * FROM price_alerts ORDER BY created_at DESC"
            ).fetchall()
            total_alerts = len(all_rows)
            for r in all_rows:
                if isinstance(requested_ids, list) and requested_ids and r["id"] not in requested_ids:
                    continue
                if force or not r["last_checked"] or r["last_checked"] <= cutoff_iso:
                    due_rows.append(r["id"])

        results = []
        for idx, a_id in enumerate(due_rows[:MAX_PRICE_ALERTS]):
            res = check_price_alert(a_id, create_update_event=True)
            results.append(res)
            if idx + 1 < len(due_rows):
                time.sleep(0.25)

        today_prefix = now.date().isoformat()
        with open_alert_db() as connection:
            updated_alerts = connection.execute(
                """SELECT pa.*,
                          (SELECT COUNT(*) FROM price_history ph WHERE ph.alert_id = pa.id) AS history_count
                   FROM price_alerts pa ORDER BY pa.created_at DESC"""
            ).fetchall()
            pending_rows = connection.execute(
                """SELECT * FROM price_update_events
                   WHERE dismissed_at IS NULL
                   ORDER BY id DESC LIMIT 25"""
            ).fetchall()
            today_events = connection.execute(
                """SELECT * FROM price_update_events
                   WHERE checked_at LIKE ?
                   ORDER BY id DESC""",
                (f"{today_prefix}%",),
            ).fetchall()
            connection.execute(
                "INSERT OR REPLACE INTO app_meta (key, value) VALUES ('last_due_check_at', ?)",
                (now.isoformat(),),
            )

        drops = [r for r in results if r.get("outcome") == "decreased"]
        increases = [r for r in results if r.get("outcome") == "increased"]
        unchanged = [r for r in results if r.get("outcome") in ("unchanged", "initial")]
        unavailable = [r for r in results if r.get("outcome") == "unavailable"]
        target_hits = [r for r in updated_alerts if bool(r["alerted"])]
        best_drop = None
        if drops:
            best_drop = min(drops, key=lambda d: d.get("difference") or 0.0)

        daily_summary = {
            "date": today_prefix,
            "total_monitored": len(updated_alerts),
            "checked_now_count": len(results),
            "drops_count": len(drops) or sum(1 for e in today_events if e["outcome"] == "decreased"),
            "increases_count": len(increases) or sum(1 for e in today_events if e["outcome"] == "increased"),
            "unchanged_count": len(unchanged),
            "unavailable_count": len(unavailable),
            "target_reached_count": len(target_hits),
            "best_drop": best_drop,
            "last_checked_at": now.isoformat(),
        }

        return jsonify({
            "status": "success",
            "checked_count": len(results),
            "skipped_count": max(0, total_alerts - len(results)),
            "min_interval_hours": min_interval_hours,
            "last_checked_at": now.isoformat(),
            "results": results,
            "alerts": [serialize_alert(r) for r in updated_alerts],
            "pending_updates": [serialize_update_event(ev) for ev in pending_rows],
            "daily_summary": daily_summary,
        }), 200
    finally:
        _due_check_lock.release()


@app.get("/api/price-alerts/<int:alert_id>/history")
def get_price_alert_history(alert_id):
    with open_alert_db() as connection:
        row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
        if not row:
            return jsonify({"message": "Price alert not found."}), 404
        hist_rows = connection.execute(
            """SELECT * FROM price_history
               WHERE alert_id = ?
               ORDER BY retrieved_at DESC, id DESC""",
            (alert_id,),
        ).fetchall()

    history = [serialize_history_row(h) for h in hist_rows]
    verified_prices = [h["price"] for h in history if h["price"] is not None]
    stats = {
        "total_observations": len(history),
        "verified_observations": len(verified_prices),
        "initial_price": row["initial_verified_price"] if "initial_verified_price" in row.keys() else None,
        "latest_price": verified_prices[0] if verified_prices else row["current_price"],
        "min_price": min(verified_prices) if verified_prices else None,
        "max_price": max(verified_prices) if verified_prices else None,
    }
    return jsonify({
        "status": "success",
        "alert": serialize_alert(row, history_count=len(history)),
        "history": history,
        "stats": stats,
    }), 200


@app.get("/api/price-updates")
def get_price_updates():
    with open_alert_db() as connection:
        rows = connection.execute(
            """SELECT * FROM price_update_events
               WHERE dismissed_at IS NULL
               ORDER BY id DESC LIMIT 25"""
        ).fetchall()
    return jsonify({
        "status": "success",
        "updates": [serialize_update_event(r) for r in rows],
    }), 200


@app.post("/api/price-updates/acknowledge")
def acknowledge_price_updates():
    data = request.get_json(silent=True) or {}
    event_ids = data.get("event_ids") or []
    action = str(data.get("action") or "dismissed").strip().lower()
    if not isinstance(event_ids, list) or not event_ids:
        return jsonify({"status": "success", "updated": 0}), 200

    clean_ids = []
    for eid in event_ids:
        try:
            clean_ids.append(int(eid))
        except (TypeError, ValueError):
            continue
    if not clean_ids:
        return jsonify({"status": "success", "updated": 0}), 200

    now = utc_now().isoformat()
    placeholders = ",".join("?" for _ in clean_ids)
    with open_alert_db() as connection:
        if action == "displayed":
            res = connection.execute(
                f"UPDATE price_update_events SET displayed_at = COALESCE(displayed_at, ?) WHERE id IN ({placeholders})",
                [now] + clean_ids,
            )
        else:
            res = connection.execute(
                f"""UPDATE price_update_events
                    SET displayed_at = COALESCE(displayed_at, ?),
                        dismissed_at = COALESCE(dismissed_at, ?)
                    WHERE id IN ({placeholders})""",
                [now, now] + clean_ids,
            )
        connection.execute(
            f"""UPDATE price_alerts
                SET last_displayed_update_id = COALESCE(
                    (SELECT MAX(e.id) FROM price_update_events e WHERE e.alert_id = price_alerts.id AND e.id IN ({placeholders})),
                    last_displayed_update_id
                )""",
            clean_ids,
        )
    return jsonify({"status": "success", "updated": res.rowcount}), 200


@app.post("/api/cache/clear")
def clear_backend_caches():
    with _cache_lock:
        SEARCH_CACHE.clear()
    clear_verification_caches()
    return jsonify({"status": "success", "message": "Search & verification caches cleared."}), 200


def build_research_prompt(query: str, store_filter: str, use_grounding: bool) -> str:
    store_line = (
        f"Preferred retailer/store focus: {store_filter}. Note buying/variant considerations for {store_filter} if relevant, without inventing fake prices or URLs."
        if store_filter and store_filter not in ("Any store", "All Stores")
        else "Store focus: General Indian & global market."
    )
    grounding_line = (
        "Live Google Search grounding IS enabled: use retrieved web sources for current pricing and include verified_price_note, verified_source_name, and verified_source_url ONLY when directly supported by retrieved sources."
        if use_grounding
        else "Live Google Search grounding is NOT active: set verified_price_note, verified_source_name, and verified_source_url to null. You may set estimated_price_note ONLY to a brief launch/typical INR segment estimate prefixed with 'Est.' (e.g. 'Est. launch ~₹74,999 (unverified)') or null."
    )
    return (
        f"User Query: {query}\n"
        f"{store_line}\n"
        f"{grounding_line}\n"
        "Respond strictly with valid JSON matching the requested schema."
    )


def run_gemini_product_research(
    query: str,
    store_filter: str = "Any store",
    require_grounding: bool | None = None,
    refresh: bool = False,
) -> tuple[dict, int]:
    """Run evidence-based product verification and Gemini synthesis."""
    return run_verified_product_research(
        query=query,
        store_filter=store_filter,
        gemini_client=client,
        gemini_model=MODEL,
        fallback_model=FALLBACK_MODEL,
        refresh=refresh,
    )


@app.get("/api/search-products")
def search_products():
    """Evidence-verified product search and comparison endpoint (preserves Android Compare contract)."""
    query = request.args.get("q", "").strip()
    store_filter = request.args.get("store", "All Stores")
    if store_filter in ("All Stores", "Any store", "all", ""):
        store_filter = "Any store"

    refresh = request.args.get("refresh", "").strip().lower() in ("true", "1", "yes")
    payload, status_code = run_gemini_product_research(
        query=query,
        store_filter=store_filter,
        refresh=refresh,
    )
    return jsonify(payload), status_code


@app.route("/api/product-research", methods=["GET", "POST"])
def product_research():
    """Dedicated structured product verification endpoint supporting GET query params or POST JSON."""
    if request.method == "POST":
        data = request.get_json(silent=True)
        if not isinstance(data, dict):
            return jsonify({"status": "error", "error_code": "invalid_request", "message": "Provide a JSON body with 'query'."}), 400
        query = str(data.get("query") or data.get("q") or "").strip()
        store_filter = str(data.get("store") or "Any store").strip()
        refresh = bool(data.get("refresh", False))
    else:
        query = request.args.get("q", request.args.get("query", "")).strip()
        store_filter = request.args.get("store", "Any store").strip()
        refresh = request.args.get("refresh", "").strip().lower() in ("true", "1", "yes")

    if store_filter in ("All Stores", "all", ""):
        store_filter = "Any store"

    payload, status_code = run_gemini_product_research(
        query=query,
        store_filter=store_filter,
        refresh=refresh,
    )
    return jsonify(payload), status_code


@app.get("/health")
@app.get("/api/health")
def api_health():
    """Health check endpoint providing status of backend, database, search verification engine, and Gemini AI."""
    db_connected = False
    active_alerts = 0
    try:
        with open_alert_db() as connection:
            row = connection.execute("SELECT COUNT(*) FROM price_alerts").fetchone()
            if row:
                active_alerts = row[0]
                db_connected = True
    except Exception as exc:
        app.logger.warning("Database health check error: %s", exc)

    is_volume = (
        DATABASE_PATH.parent != BASE_DIR
        or os.getenv("RAILWAY_VOLUME_MOUNT_PATH") is not None
        or os.getenv("RENDER_DISK_PATH") is not None
        or os.getenv("DATABASE_DIR") is not None
        or str(DATABASE_PATH).startswith("/data")
    )

    hosting_platform = "render" if os.getenv("RENDER") == "true" else ("railway" if os.getenv("RAILWAY_ENVIRONMENT") else "standalone")
    active_provider = select_search_provider()

    return jsonify({
        "status": "healthy",
        "service": "ShopAssist AI",
        "platform": hosting_platform,
        "gemini_configured": client is not None,
        "gemini_model": MODEL,
        "research_configured": True,
        "verification_engine_enabled": True,
        "retailer_adapters_enabled": True,
        "accuracy_pipeline_version": "tier1_tier2_strict_v1",
        "grounding_enabled": True,
        "grounding_supported_on_free_tier": True,
        "search_provider": active_provider.name,
        "provider": active_provider.name,
        "serper_configured": bool((os.getenv("SERPER_API_KEY") or "").strip()),
        "tavily_configured": bool((os.getenv("TAVILY_API_KEY") or "").strip()),
        "brave_configured": bool((os.getenv("BRAVE_SEARCH_API_KEY") or "").strip()),
        "searchapi_configured": False,
        "serpapi_configured": False,
        "database_connected": db_connected,
        "database_path": str(DATABASE_PATH.name),
        "database_persistent_volume": is_volume,
        "price_monitor_enabled": is_price_monitor_enabled(),
        "price_monitor_running": _monitor_started,
        "active_alerts_count": active_alerts,
        "check_interval_hours": PRICE_CHECK_INTERVAL_HOURS,
        "max_price_alerts": MAX_PRICE_ALERTS,
        "server_time": utc_now().isoformat()
    })


@app.delete("/api/price-alerts/<int:alert_id>")
def delete_price_alert(alert_id):
    with open_alert_db() as connection:
        result = connection.execute(
            "DELETE FROM price_alerts WHERE id = ?", (alert_id,)
        )
        if result.rowcount > 0:
            connection.execute("DELETE FROM price_history WHERE alert_id = ?", (alert_id,))
            connection.execute("DELETE FROM price_update_events WHERE alert_id = ?", (alert_id,))
    if result.rowcount == 0:
        return jsonify({"message": "Price alert not found."}), 404
    return jsonify({"deleted": True})


@app.post("/chat")
def chat():
    if client is None:
        return error_response(
            "Gemini is not configured yet. Add GEMINI_API_KEY to your .env file and restart the app.",
            503,
            error_code="missing_api_key",
        )

    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return error_response("Please send a valid chat message.", 400, error_code="invalid_request")

    message = data.get("message")
    if not isinstance(message, str):
        return error_response("Please enter a text message.", 400, error_code="invalid_request")

    message = message.strip()
    if not message:
        return error_response("Please enter a message.", 400, error_code="invalid_request")
    if len(message) > 2000:
        return error_response("Your message is too long. Please keep it under 2,000 characters.", 400, error_code="query_too_long")

    contents = []
    history = data.get("history", [])
    if isinstance(history, list):
        for item in history[-10:]:
            if not isinstance(item, dict):
                continue
            role = item.get("role")
            text = item.get("content")
            if role not in ("user", "assistant") or not isinstance(text, str):
                continue
            text = text.strip()[:2000]
            if text:
                contents.append(
                    types.Content(
                        role="user" if role == "user" else "model",
                        parts=[types.Part.from_text(text=text)],
                    )
                )

    contents.append(
        types.Content(role="user", parts=[types.Part.from_text(text=message)])
    )

    chat_tools = [types.Tool(google_search=types.GoogleSearch())] if GEMINI_GROUNDING_ENABLED else None
    retrieved_at = utc_now().isoformat()

    try:
        gen_config = types.GenerateContentConfig(
            system_instruction=SYSTEM_PROMPT,
            max_output_tokens=768,
            thinking_config=types.ThinkingConfig(thinking_level="low"),
        )
        if chat_tools:
            gen_config.tools = chat_tools

        response = client.models.generate_content(
            model=MODEL,
            contents=contents,
            config=gen_config,
        )
        reply = (response.text or "").strip()
        if not reply:
            return error_response(
                "I couldn't create a reply just now. Please try again.",
                502,
                error_code="empty_response",
            )
        sources = extract_grounding_sources(response) if chat_tools else []
        return jsonify({
            "status": "success",
            "reply": reply,
            "model": MODEL,
            "grounding_used": bool(sources),
            "source_urls": sources,
            "retrieved_at": retrieved_at,
        })

    except errors.APIError as exc:
        app.logger.error(
            "Gemini API returned HTTP %s: %s",
            exc.code,
            getattr(exc, "message", "No error details returned"),
        )
        http_status, err_code, err_msg = classify_gemini_api_error(exc, grounding_requested=False)
        if exc.code in (429, 503, 504) and not GEMINI_GROUNDING_ENABLED:
            fallback_reply = generate_fallback_reply(contents)
            if fallback_reply:
                return jsonify({
                    "status": "success",
                    "reply": fallback_reply,
                    "model": FALLBACK_MODEL,
                    "grounding_used": False,
                    "source_urls": [],
                    "retrieved_at": retrieved_at,
                })
        return error_response(err_msg, http_status, error_code=err_code)
    except Exception as exc:
        exception_names = {item.__name__ for item in type(exc).__mro__}
        if isinstance(exc, TimeoutError) or any(
            name.endswith("Timeout") or name in {"TimeoutException", "APITimeoutError"}
            for name in exception_names
        ):
            app.logger.warning("Gemini request timed out")
            fallback_reply = generate_fallback_reply(contents)
            if fallback_reply:
                return jsonify({
                    "status": "success",
                    "reply": fallback_reply,
                    "model": FALLBACK_MODEL,
                    "grounding_used": False,
                    "source_urls": [],
                    "retrieved_at": retrieved_at,
                })
            return error_response(
                "Gemini is taking longer than expected. Please try again in a moment.",
                504,
                error_code="provider_timeout",
            )
        if any(
            name in {"ConnectionError", "ConnectError", "MaxRetryError", "NameResolutionError", "GAIError", "SSLError"}
            or "Connection" in name or "Network" in name
            for name in exception_names
        ):
            app.logger.warning("Network connection failed during Gemini request: %s", exc)
            return error_response(
                "Unable to connect to Gemini AI. Please check your internet connection and try again.",
                503,
                error_code="network_error",
            )
        app.logger.exception("Unexpected chatbot error")
        return error_response(
            "Something went wrong while preparing the reply. Please try again.",
            500,
            error_code="provider_error",
        )


if __name__ == "__main__":
    if is_price_monitor_enabled():
        start_price_monitor()
    host = os.getenv("SHOPASSIST_HOST", "0.0.0.0")
    port = int(os.getenv("PORT", "5000"))
    print(f" * ShopAssist AI backend listening on http://{host}:{port}")
    print(f" * Reachable on local network at port {port}")
    app.run(
        host=host,
        port=port,
        debug=False,
    )

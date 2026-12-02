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

from dotenv import load_dotenv
from flask import Flask, jsonify, render_template, request
from google import genai
from google.genai import errors, types
from werkzeug.middleware.proxy_fix import ProxyFix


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
            try:
                connection.execute("ALTER TABLE price_alerts ADD COLUMN email TEXT;")
            except sqlite3.OperationalError:
                pass
            try:
                connection.execute("ALTER TABLE price_alerts ADD COLUMN failure_count INTEGER NOT NULL DEFAULT 0;")
            except sqlite3.OperationalError:
                pass
            # Reset any alerts that were left in 'checking' status before an abrupt restart
            connection.execute(
                "UPDATE price_alerts SET status = 'waiting' WHERE status = 'checking'"
            )
            connection.commit()
        finally:
            connection.close()


def serialize_alert(row):
    keys = row.keys() if hasattr(row, "keys") else ()
    return {
        "id": row["id"],
        "product": row["product"],
        "title": row["current_title"] or row["product"],
        "target_price": row["target_price"],
        "store": row["store"],
        "current_price": row["current_price"],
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
        "email": row["email"] if "email" in keys else None,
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


def fetch_shopping_price(product, store, target_price=None):
    """Attempt grounded live price check ONLY if Google Search grounding is enabled; never invent prices."""
    if not client:
        raise RuntimeError("Gemini API key is not configured.")
    if not GEMINI_GROUNDING_ENABLED:
        raise PermissionError(
            "Live store price checking requires Google Search grounding (unavailable on Gemini free tier)."
        )

    prompt = (
        f"Search for the current INR price of '{sanitize_search_query(product)}' "
        f"(preferred retailer: {store}). Return ONLY JSON: "
        '{"price": number_or_null, "source": string_or_null, "title": string_or_null, "url": string_or_null}. '
        "Only return a price and URL if directly verified in retrieved web search results; otherwise set them to null."
    )
    try:
        response = client.models.generate_content(
            model=MODEL,
            contents=prompt,
            config=types.GenerateContentConfig(
                tools=[types.Tool(google_search=types.GoogleSearch())],
                max_output_tokens=512,
            ),
        )
    except errors.APIError as exc:
        _, err_code, err_msg = classify_gemini_api_error(exc, grounding_requested=True)
        if err_code in ("invalid_api_key", "grounding_unavailable"):
            raise PermissionError(err_msg)
        if err_code in ("grounding_quota_exceeded", "quota_exceeded", "rate_limited"):
            raise RuntimeError(f"429 {err_msg}")
        raise RuntimeError(err_msg)

    sources = extract_grounding_sources(response)
    if not sources:
        raise LookupError(f"No verified grounded sources found for '{product}' on {store}.")

    allowed_urls = {s["url"] for s in sources}
    try:
        data = parse_json_payload(response.text or "")
    except Exception:
        raise LookupError(f"Could not parse verified price data for '{product}'.")

    price = data.get("price")
    try:
        price = float(price) if price is not None else None
    except (TypeError, ValueError):
        price = None
    url = str(data.get("url") or "").strip()
    if url not in allowed_urls:
        url = sources[0]["url"]

    title = str(data.get("title") or product)[:300]
    source_name = normalize_store_name(str(data.get("source") or sources[0]["title"]))
    if not price or price <= 0 or is_suspicious_offer(product, title, price, target_price):
        raise LookupError(f"No verified matching price found for '{product}' on {store}.")

    return {
        "price": price,
        "source": source_name,
        "title": title,
        "url": url,
    }


def record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False):
    with open_alert_db() as connection:
        if is_transient:
            connection.execute(
                """UPDATE price_alerts SET status = 'check_failed', last_checked = ?,
                   next_check = ?, last_error = ?, failure_count = COALESCE(failure_count, 0) + 1
                   WHERE id = ?""",
                (now.isoformat(), next_check, err_msg, alert_id),
            )
        else:
            connection.execute(
                """UPDATE price_alerts SET status = 'check_failed', last_checked = ?,
                   next_check = ?, last_error = ? WHERE id = ?""",
                (now.isoformat(), next_check, err_msg, alert_id),
            )


def check_price_alert(alert_id):
    with open_alert_db() as connection:
        row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
    if row is None:
        return

    now = utc_now()
    next_check = (now + PRICE_CHECK_INTERVAL).isoformat()
    # Calculate exponential retry backoff in hours for transient errors
    failures = 0
    if hasattr(row, "keys") and "failure_count" in row.keys() and row["failure_count"]:
        try:
            failures = int(row["failure_count"])
        except (ValueError, TypeError):
            failures = 0
    # Exponential backoff: 1h -> 2h -> 4h -> 8h -> 16h, capped at 24h
    backoff_hours = min(24, 2 ** min(failures, 4))
    retry_check = (now + timedelta(hours=backoff_hours)).isoformat()

    try:
        offer = fetch_shopping_price(row["product"], row["store"], target_price=row["target_price"])
        target_reached = offer["price"] <= row["target_price"]
        alerted = target_reached
        alerted_at = now.isoformat() if target_reached and not row["alerted"] else row["alerted_at"]
        if not target_reached:
            alerted_at = None
        with open_alert_db() as connection:
            connection.execute(
                """UPDATE price_alerts SET current_price = ?, current_source = ?,
                   current_title = ?, product_url = ?, status = ?, last_checked = ?,
                   next_check = ?, alerted = ?, alerted_at = ?, last_error = NULL,
                   failure_count = 0
                   WHERE id = ?""",
                (
                    offer["price"], offer["source"], offer["title"], offer["url"],
                    "target_reached" if target_reached else "monitoring",
                    now.isoformat(), next_check, int(alerted), alerted_at, alert_id,
                ),
            )
    except LookupError as exc:
        err_msg = str(exc)
        app.logger.info("Price check lookup notice for alert %s: %s", alert_id, err_msg)
        record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False)
    except PermissionError as exc:
        err_msg = str(exc)
        app.logger.warning("Price check authorization failure for alert %s: %s", alert_id, err_msg)
        record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False)
    except (TimeoutError, requests.exceptions.Timeout):
        err_msg = f"Connection timed out while checking current prices. Exponential retry in {backoff_hours}h."
        app.logger.warning("Price check timed out for alert %s (backoff %sh)", alert_id, backoff_hours)
        record_price_check_failure(alert_id, now, retry_check, err_msg, is_transient=True)
    except (ConnectionError, requests.exceptions.ConnectionError):
        err_msg = f"Network connection unavailable during price check. Exponential retry in {backoff_hours}h."
        app.logger.warning("Network connection failed for alert %s (backoff %sh)", alert_id, backoff_hours)
        record_price_check_failure(alert_id, now, retry_check, err_msg, is_transient=True)
    except Exception as exc:
        err_msg = str(exc) or "Price check failed. Review the product or store settings."
        app.logger.warning("Price check failed for alert %s (%s): %s", alert_id, type(exc).__name__, exc)
        is_rate_limit = "429" in err_msg or "rate limit" in err_msg.lower()
        if is_rate_limit:
            err_msg = f"Rate limit encountered. Exponential retry in {backoff_hours}h."
            record_price_check_failure(alert_id, now, retry_check, err_msg, is_transient=True)
        else:
            record_price_check_failure(alert_id, now, next_check, err_msg, is_transient=False)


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
    with open_alert_db() as connection:
        rows = connection.execute(
            "SELECT * FROM price_alerts ORDER BY created_at DESC"
        ).fetchall()
    return jsonify({
        "configured": bool(client and GEMINI_GROUNDING_ENABLED),
        "gemini_configured": bool(client),
        "grounding_enabled": GEMINI_GROUNDING_ENABLED,
        "searchapi_configured": False,
        "interval_hours": PRICE_CHECK_INTERVAL_HOURS,
        "max_alerts": MAX_PRICE_ALERTS,
        "alerts": [serialize_alert(row) for row in rows],
    })


@app.post("/api/price-alerts")
def create_price_alert():
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return jsonify({"message": "Please provide a product and target price."}), 400
    product = data.get("product") or data.get("title")
    if not isinstance(product, str) or not product.strip():
        # Fall back to deriving query from product_url if title is absent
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
    if isinstance(email, str):
        email = email.strip()[:120]
    else:
        email = None

    product_url = data.get("product_url")
    if isinstance(product_url, str):
        product_url = product_url.strip()
    else:
        product_url = None

    with open_alert_db() as connection:
        active_count = connection.execute(
            "SELECT COUNT(*) FROM price_alerts"
        ).fetchone()[0]
        if active_count >= MAX_PRICE_ALERTS:
            return jsonify({
                "message": f"This local setup supports up to {MAX_PRICE_ALERTS} daily price alerts. Remove one before adding another."
            }), 400

        existing = connection.execute(
            "SELECT id FROM price_alerts WHERE LOWER(product) = LOWER(?) AND store = ?",
            (product.strip(), store),
        ).fetchone()
        if existing:
            return jsonify({
                "message": f"An active alert for '{product.strip()}' on {store} already exists."
            }), 409

        now = utc_now().isoformat()
        current_price = data.get("current_price")
        try:
            current_price = float(current_price) if current_price is not None else None
            if current_price is not None and current_price <= 0:
                current_price = None
        except (TypeError, ValueError):
            current_price = None

        initial_error = None if (client and GEMINI_GROUNDING_ENABLED) else "Live price checks require Google Search grounding (unavailable on Gemini free tier)."
        try:
            cursor = connection.execute(
                """INSERT INTO price_alerts
                   (product, target_price, store, current_price, current_source,
                    product_url, email, status, next_check, created_at, last_error)
                   VALUES (?, ?, ?, ?, ?, ?, ?, 'waiting', ?, ?, ?)""",
                (
                    product.strip(), target_price, store, current_price,
                    data.get("current_source"), product_url, email, now, now,
                    initial_error,
                ),
            )
        except sqlite3.IntegrityError:
            return jsonify({
                "message": f"An active alert for '{product.strip()}' on {store} already exists."
            }), 409
        alert_id = cursor.lastrowid
        row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
    notice = "" if (client and GEMINI_GROUNDING_ENABLED) else " (Saved locally; live retailer price checking requires Google Search grounding.)"
    return jsonify({
        "status": "success",
        "alert": serialize_alert(row),
        "message": f"Alert for '{product.strip()}' created successfully.{notice}"
    }), 201


@app.post("/api/price-alerts/<int:alert_id>/check")
def check_price_alert_now(alert_id):
    with open_alert_db() as connection:
        row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()
        if not row:
            return jsonify({"message": "Price alert not found."}), 404

    # Execute check synchronously so the caller immediately receives verified results
    try:
        check_price_alert(alert_id)
    except Exception as exc:
        app.logger.warning("On-demand check exception for alert %s: %s", alert_id, exc)

    with open_alert_db() as connection:
        updated_row = connection.execute(
            "SELECT * FROM price_alerts WHERE id = ?", (alert_id,)
        ).fetchone()

    if not updated_row:
        return jsonify({"message": "Price alert not found."}), 404

    alert_data = serialize_alert(updated_row)
    status_key = alert_data.get("status")
    if status_key == "target_reached":
        msg = f"Target price reached! Verified price: ₹{alert_data.get('current_price'):,.2f} on {alert_data.get('current_source') or 'online store'}."
    elif status_key == "check_failed":
        msg = f"Notice: {alert_data.get('last_error') or 'Could not verify current price.'}"
    elif alert_data.get("current_price"):
        msg = f"Current price verified: ₹{alert_data.get('current_price'):,.2f} on {alert_data.get('current_source') or 'online store'}."
    else:
        msg = "Price check complete."

    return jsonify({
        "status": "success",
        "message": msg,
        "alert": alert_data
    }), 200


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
) -> tuple[dict, int]:
    """Run AI-powered product research via Gemini API with caching, anti-fabrication, and structured errors."""
    clean_query = (query or "").strip()
    if not clean_query:
        return {
            "status": "error",
            "error_code": "invalid_request",
            "message": "Please enter a product search or research query.",
        }, 400
    if len(clean_query) > 200:
        return {
            "status": "error",
            "error_code": "query_too_long",
            "message": "Search query too long (max 200 characters).",
        }, 400

    if client is None:
        return {
            "configured": False,
            "status": "error",
            "error_code": "missing_api_key",
            "message": "Gemini is not configured on backend. Add GEMINI_API_KEY to your environment.",
        }, 503

    use_grounding = GEMINI_GROUNDING_ENABLED if require_grounding is None else bool(require_grounding)

    cached = get_cached_search(clean_query, store_filter, use_grounding=use_grounding)
    if cached is not None:
        app.logger.info("Serving Gemini product research for '%s' (%s, grounded=%s) from cache", clean_query, store_filter, use_grounding)
        return cached, 200

    prompt = build_research_prompt(clean_query, store_filter, use_grounding)
    models_to_try = [MODEL]
    if not use_grounding and FALLBACK_MODEL and FALLBACK_MODEL != MODEL:
        models_to_try.append(FALLBACK_MODEL)

    response = None
    last_error_tuple = None
    for idx, model_name in enumerate(models_to_try):
        try:
            if use_grounding:
                config = types.GenerateContentConfig(
                    system_instruction=RESEARCH_SYSTEM_PROMPT,
                    tools=[types.Tool(google_search=types.GoogleSearch())],
                    temperature=0.2,
                    max_output_tokens=1536,
                )
            else:
                config = types.GenerateContentConfig(
                    system_instruction=RESEARCH_SYSTEM_PROMPT,
                    response_mime_type="application/json",
                    temperature=0.2,
                    max_output_tokens=1536,
                    thinking_config=types.ThinkingConfig(thinking_level="low"),
                )
            response = client.models.generate_content(
                model=model_name,
                contents=prompt,
                config=config,
            )
            break
        except errors.APIError as exc:
            http_status, err_code, err_msg = classify_gemini_api_error(exc, grounding_requested=use_grounding)
            app.logger.warning(
                "Gemini product research failed on %s (HTTP %s, code=%s): %s",
                model_name,
                getattr(exc, "code", None),
                err_code,
                getattr(exc, "message", ""),
            )
            last_error_tuple = (
                {
                    "configured": True,
                    "status": "error",
                    "error_code": err_code,
                    "grounding_used": False,
                    "grounding_available": False,
                    "message": err_msg,
                },
                http_status,
            )
            # Never fall back when grounding is required or key is invalid
            if use_grounding or err_code in ("invalid_api_key", "invalid_request"):
                return last_error_tuple
            if idx + 1 >= len(models_to_try):
                return last_error_tuple
        except Exception as exc:
            exc_names = {cls.__name__ for cls in type(exc).__mro__}
            if isinstance(exc, TimeoutError) or any("Timeout" in n for n in exc_names):
                return {
                    "configured": True,
                    "status": "error",
                    "error_code": "provider_timeout",
                    "grounding_used": False,
                    "message": "Product research request timed out. Please retry.",
                }, 504
            if any(
                n in {"ConnectionError", "ConnectError", "MaxRetryError", "NameResolutionError", "GAIError", "SSLError"}
                or "Connection" in n or "Network" in n
                for n in exc_names
            ):
                return {
                    "configured": True,
                    "status": "error",
                    "error_code": "network_error",
                    "grounding_used": False,
                    "message": "Unable to reach Gemini AI service. Check network connectivity.",
                }, 503
            app.logger.exception("Unexpected product research error")
            return {
                "configured": True,
                "status": "error",
                "error_code": "provider_error",
                "grounding_used": False,
                "message": "Unexpected error during product research.",
            }, 500

    if response is None:
        return last_error_tuple or ({"status": "error", "error_code": "provider_error", "message": "Product research failed."}, 502)

    retrieved_at = utc_now().isoformat()
    grounding_sources = extract_grounding_sources(response) if use_grounding else []

    # Requirement 12: Never silently fall back to ungrounded listings when search grounding fails
    if use_grounding and not grounding_sources:
        return {
            "configured": True,
            "status": "error",
            "error_code": "grounding_unavailable",
            "grounding_used": False,
            "grounding_available": False,
            "retrieved_at": retrieved_at,
            "message": "Google Search grounding did not return verified web sources for this query. No unverified listings were fabricated.",
        }, 503

    try:
        parsed = parse_json_payload(response.text or "")
    except Exception as exc:
        app.logger.warning("Failed to parse Gemini product research JSON: %s", exc)
        return {
            "configured": True,
            "status": "error",
            "error_code": "invalid_provider_response",
            "grounding_used": bool(grounding_sources),
            "message": "Gemini returned an unreadable product research format. Please retry.",
        }, 502

    raw_items = parsed.get("items") or []
    if not isinstance(raw_items, list):
        raw_items = []

    allowed_urls = {s["url"] for s in grounding_sources}
    store_badge = (
        f"AI Research ({store_filter} filter — unverified)"
        if store_filter and store_filter not in ("Any store", "All Stores")
        else "AI Research • Unverified Estimate"
    )

    results = []
    for raw in raw_items[:8]:
        if not isinstance(raw, dict):
            continue
        brand = str(raw.get("brand") or "").strip()
        model_label = str(raw.get("model") or "").strip()
        title = str(raw.get("title") or f"{brand} {model_label}".strip() or clean_query).strip()[:300]
        category = str(raw.get("category") or "Product").strip()[:80]
        specs = [str(s).strip() for s in (raw.get("specs") or []) if str(s).strip()][:6]
        pros = [str(p).strip() for p in (raw.get("pros") or []) if str(p).strip()][:4]
        cons = [str(c).strip() for c in (raw.get("cons") or []) if str(c).strip()][:4]
        best_for = str(raw.get("best_for") or "").strip()[:240]

        est_note = raw.get("estimated_price_note")
        est_note = str(est_note).strip() if est_note is not None and str(est_note).strip() else ""
        if est_note.lower() in ("null", "none", "n/a", "unavailable"):
            est_note = ""

        if use_grounding and grounding_sources:
            ver_price = raw.get("verified_price_note")
            ver_price = str(ver_price).strip() if ver_price is not None and str(ver_price).strip() else ""
            ver_src_name = str(raw.get("verified_source_name") or "").strip()
            ver_src_url = str(raw.get("verified_source_url") or "").strip()
            if ver_src_url not in allowed_urls:
                ver_src_url = ""

            if ver_price and ver_src_url:
                price_display = ver_price
                price_status = "verified_from_source"
                verification_status = "verified_grounded"
                item_store = ver_src_name or urlparse(ver_src_url).netloc
                item_url = ver_src_url
                item_sources = [{"title": item_store, "url": ver_src_url}]
            else:
                price_display = f"{est_note}" if est_note else "Live price not in retrieved sources"
                price_status = "ai_estimate" if est_note else "unavailable"
                verification_status = "grounded_without_price"
                item_store = grounding_sources[0]["title"]
                item_url = grounding_sources[0]["url"]
                item_sources = grounding_sources[:3]
        else:
            # Strict non-fabrication in ungrounded free-tier mode
            if est_note:
                if "estimate" not in est_note.lower() and "unverified" not in est_note.lower():
                    price_display = f"{est_note} (AI Estimate)"
                else:
                    price_display = est_note
                price_status = "ai_estimate"
            else:
                price_display = "Live price unavailable"
                price_status = "unavailable"
            verification_status = "ai_estimate_unverified"
            item_store = store_badge
            item_url = None
            item_sources = []

        specs_summary = " • ".join(specs[:3])
        delivery_summary = specs_summary[:180] if specs_summary else best_for[:180]

        results.append({
            "brand": brand,
            "model": model_label,
            "title": title,
            "category": category,
            "specs": specs,
            "pros": pros,
            "cons": cons,
            "best_for": best_for,
            "price": price_display,
            "price_string": price_display,
            "price_status": price_status,
            "numeric_price": None,
            "extracted_price": None,
            "currency": "INR",
            "source": item_store,
            "store": item_store,
            "thumbnail": None,
            "product_url": item_url,
            "source_urls": item_sources,
            "rating": None,
            "reviews": None,
            "delivery": delivery_summary,
            "verification_status": verification_status,
            "retrieved_at": retrieved_at,
        })

    comparison_summary = str(parsed.get("comparison_summary") or "").strip()
    query_type = str(parsed.get("query_type") or "product_research").strip()
    disclaimer = (
        "Grounded with Google Search sources. Check source links before purchasing."
        if use_grounding
        else "AI product research (Gemini free tier; live Google Search grounding unavailable). Prices are unverified AI estimates only; live store prices, ratings, and purchase links are omitted."
    )

    response_data = {
        "status": "success",
        "query": clean_query,
        "query_type": query_type,
        "store": store_filter,
        "provider": "gemini",
        "model": MODEL,
        "research_mode": "google_search_grounded" if use_grounding else "ai_estimate_ungrounded",
        "grounding_used": bool(use_grounding and grounding_sources),
        "grounding_available": GEMINI_GROUNDING_ENABLED,
        "grounding_status": "verified_grounded" if use_grounding else "unavailable_on_free_tier",
        "comparison_summary": comparison_summary,
        "disclaimer": disclaimer,
        "source_urls": grounding_sources,
        "retrieved_at": retrieved_at,
        "results": results,
        "products": results,
        "items": results,
        "total": len(results),
        "count": len(results),
        "cached": False,
    }

    if results:
        set_cached_search(clean_query, store_filter, response_data, use_grounding=use_grounding)

    return response_data, 200


@app.get("/api/search-products")
def search_products():
    """AI-powered product research and comparison via Gemini API (preserves Android Compare contract)."""
    query = request.args.get("q", "").strip()
    store_filter = request.args.get("store", "All Stores")
    if store_filter in ("All Stores", "Any store", "all", ""):
        store_filter = "Any store"

    grounding_arg = request.args.get("grounding")
    require_grounding = None
    if grounding_arg is not None:
        require_grounding = grounding_arg.strip().lower() in ("true", "1", "yes")

    payload, status_code = run_gemini_product_research(
        query=query,
        store_filter=store_filter,
        require_grounding=require_grounding,
    )
    return jsonify(payload), status_code


@app.route("/api/product-research", methods=["GET", "POST"])
def product_research():
    """Dedicated structured AI product research endpoint supporting GET query params or POST JSON."""
    if request.method == "POST":
        data = request.get_json(silent=True)
        if not isinstance(data, dict):
            return jsonify({"status": "error", "error_code": "invalid_request", "message": "Provide a JSON body with 'query'."}), 400
        query = str(data.get("query") or data.get("q") or "").strip()
        store_filter = str(data.get("store") or "Any store").strip()
        require_grounding = data.get("require_grounding")
        if require_grounding is not None:
            require_grounding = bool(require_grounding)
    else:
        query = request.args.get("q", request.args.get("query", "")).strip()
        store_filter = request.args.get("store", "Any store").strip()
        grounding_arg = request.args.get("grounding")
        require_grounding = None if grounding_arg is None else grounding_arg.strip().lower() in ("true", "1", "yes")

    if store_filter in ("All Stores", "all", ""):
        store_filter = "Any store"

    payload, status_code = run_gemini_product_research(
        query=query,
        store_filter=store_filter,
        require_grounding=require_grounding,
    )
    return jsonify(payload), status_code


@app.get("/health")
@app.get("/api/health")
def api_health():
    """Health check endpoint providing status of backend, database, and Gemini AI capabilities."""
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

    return jsonify({
        "status": "healthy",
        "service": "ShopAssist AI",
        "platform": hosting_platform,
        "gemini_configured": client is not None,
        "gemini_model": MODEL,
        "research_configured": client is not None,
        "grounding_enabled": GEMINI_GROUNDING_ENABLED,
        "grounding_supported_on_free_tier": GROUNDING_SUPPORTED_ON_FREE_TIER,
        "searchapi_configured": False,
        "serpapi_configured": False,
        "provider": "gemini",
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

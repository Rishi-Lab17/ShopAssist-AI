"""Flask backend for the ShopAssist AI customer support chatbot."""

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
import requests


BASE_DIR = Path(__file__).resolve().parent
load_dotenv(BASE_DIR / ".env")

MODEL = os.getenv("GEMINI_MODEL", "gemini-3.5-flash-lite")
FALLBACK_MODEL = os.getenv("GEMINI_FALLBACK_MODEL", "gemini-3.5-flash")
API_KEY = os.getenv("GEMINI_API_KEY")
SEARCHAPI_API_KEY = (os.getenv("SEARCHAPI_API_KEY") or os.getenv("SERPAPI_API_KEY") or "").strip() or None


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

# In-memory search cache for free plan optimization (1 hour TTL)
SEARCH_CACHE = {}
SEARCH_CACHE_TTL_SECONDS = int(os.getenv("SEARCH_CACHE_TTL_SECONDS", "3600"))
_cache_lock = threading.Lock()


def get_cached_search(query: str, store: str):
    q_norm = query.strip().lower()
    s_norm = (store or "Any store").strip().lower()
    with _cache_lock:
        # Direct match check
        entry = SEARCH_CACHE.get((q_norm, s_norm))
        if entry:
            ts, data = entry
            if time.time() - ts < SEARCH_CACHE_TTL_SECONDS:
                cached_copy = dict(data)
                cached_copy["cached"] = True
                return cached_copy
            SEARCH_CACHE.pop((q_norm, s_norm), None)

        # Check if broad 'any store' cache exists and filter it
        broad_entry = SEARCH_CACHE.get((q_norm, "any store"))
        if broad_entry and s_norm != "any store":
            ts, broad_data = broad_entry
            if time.time() - ts < SEARCH_CACHE_TTL_SECONDS:
                all_results = broad_data.get("results", [])
                store_terms = STORE_MATCHES.get(store, ())
                filtered = [
                    r for r in all_results
                    if not store_terms or any(term in str(r.get("store") or "").lower() for term in store_terms)
                ]
                return {
                    "status": "success",
                    "query": query,
                    "store": store,
                    "provider": "searchapi",
                    "results": filtered,
                    "products": filtered,
                    "items": filtered,
                    "total": len(filtered),
                    "count": len(filtered),
                    "cached": True
                }
    return None


def set_cached_search(query: str, store: str, data: dict):
    q_norm = query.strip().lower()
    s_norm = (store or "Any store").strip().lower()
    with _cache_lock:
        if len(SEARCH_CACHE) > 200:
            oldest_key = min(SEARCH_CACHE.keys(), key=lambda k: SEARCH_CACHE[k][0])
            SEARCH_CACHE.pop(oldest_key, None)
        SEARCH_CACHE[(q_norm, s_norm)] = (time.time(), data)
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

SYSTEM_PROMPT = """You are ShopAssist AI, an expert e-commerce shopping consultant and price assistant for online shoppers.

Your goal is to provide warm, direct, expert shopping guidance, product recommendations, detailed spec comparisons, and price advice.

When [LIVE GOOGLE SHOPPING MARKET DATA] is provided in the conversation, incorporate these real products, live prices, and retailer stores (such as Amazon India, Flipkart, Croma, Vijay Sales, Tata CLiQ, Myntra, JioMart, etc.) directly into your recommendations. Always be accurate to the provided live data.

If live shopping data is not provided or unavailable for a query, provide your best expert analysis (features, specs, pros/cons, typical budget segments) and clearly let the shopper know that live listings can be checked anytime in the Compare tab.

For product comparison questions (e.g. iPhone 15 vs Samsung Galaxy S24), provide a detailed breakdown covering:
1. Design & Display
2. Camera Performance
3. Processor & Battery Life
4. Software & Ecosystem
5. Clear verdict based on user priorities.

Never invent false live prices or claim you verified a customer's private account or order. Format responses with clean Markdown bullet points and bold headers for mobile readability."""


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


def fetch_shopping_price(product, store, target_price=None):
    """Find the lowest matching Google Shopping offer through SearchApi with strict product & model verification."""
    if not SEARCHAPI_API_KEY:
        raise RuntimeError("Price monitoring provider is not configured")

    # Check cache first to avoid burning SearchApi free credits
    cached = get_cached_search(product, store)
    if cached and "results" in cached:
        store_terms = STORE_MATCHES.get(store, ())
        offers = []
        for r in cached.get("results", []):
            title = str(r.get("title") or "")
            source = normalize_store_name(str(r.get("store") or r.get("source") or "Online Store"))
            if store_terms and not any(term in source.lower() for term in store_terms):
                continue
            price = r.get("numeric_price") or r.get("extracted_price")
            if price is None:
                continue
            try:
                price = float(price)
            except (TypeError, ValueError):
                continue
            if price <= 0:
                continue
            if is_suspicious_offer(product, title, price, target_price):
                continue
            offers.append({
                "price": price,
                "source": source,
                "title": title[:300],
                "url": str(r.get("product_url") or ""),
            })
        if offers:
            return min(offers, key=lambda offer: offer["price"])

    try:
        response = requests.get(
            "https://www.searchapi.io/api/v1/search",
            params={
                "engine": "google_shopping",
                "q": sanitize_search_query(product),
                "gl": "in",
                "hl": "en",
                "api_key": SEARCHAPI_API_KEY,
            },
            timeout=25,
        )
    except requests.exceptions.Timeout:
        raise TimeoutError("Price search timed out connecting to SearchApi")
    except requests.exceptions.RequestException as exc:
        raise ConnectionError(f"Network error while connecting to SearchApi: {exc}")

    if response.status_code in (401, 403):
        raise PermissionError("SearchApi API key is invalid or unauthorized")
    if response.status_code in (402, 429):
        raise RuntimeError("SearchApi request rate limit or quota reached.")
    response.raise_for_status()

    try:
        payload = response.json()
    except ValueError:
        raise RuntimeError("SearchApi returned an invalid JSON response")

    if not isinstance(payload, dict):
        raise RuntimeError("SearchApi returned an unexpected response format")

    if payload.get("error"):
        err_text = str(payload.get("error"))
        lower_err = err_text.lower()
        if any(kw in lower_err for kw in ("quota", "rate limit", "used all", "credit", "upgrade your plan")):
            raise RuntimeError("SearchApi request rate limit or quota reached.")
        if any(kw in lower_err for kw in ("invalid api key", "unauthorized", "unauthenticated")):
            raise PermissionError("SearchApi API key is invalid or unauthorized")
        raise RuntimeError(f"SearchApi error: {err_text}")

    shopping_results = (
        payload.get("shopping_results")
        or payload.get("categorized_shopping_results")
        or payload.get("organic_results")
        or []
    )

    store_terms = STORE_MATCHES.get(store, ())
    offers = []
    for item in shopping_results:
        title = str(item.get("title") or "")
        raw_source = str(item.get("seller") or item.get("source") or "Online Store")
        source = normalize_store_name(raw_source)
        if store_terms and not any(term in source.lower() for term in store_terms):
            continue

        price = item.get("extracted_price")
        if price is None:
            raw_price = str(item.get("price") or "")
            match = re.search(r"[\d,]+(?:\.\d+)?", raw_price)
            if match:
                price = match.group(0).replace(",", "")
        elif isinstance(price, str):
            price = price.replace(",", "")
        try:
            price = float(price)
        except (TypeError, ValueError):
            continue
        if price <= 0:
            continue

        if is_suspicious_offer(product, title, price, target_price):
            continue

        product_url = str(item.get("product_link") or item.get("offers_link") or item.get("link") or "")
        if urlparse(product_url).scheme not in ("http", "https"):
            product_url = ""
        offers.append({
            "price": price,
            "source": source,
            "title": title[:300],
            "url": product_url,
        })

    if not offers:
        raise LookupError(f"No matching listings found for '{product}' on {store}")
    return min(offers, key=lambda offer: offer["price"])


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
    if not SEARCHAPI_API_KEY:
        app.logger.info("Automatic price alerts are disabled; SEARCHAPI_API_KEY is not configured")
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


def error_response(message: str, status: int):
    return jsonify({"reply": message}), status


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
        "configured": bool(SEARCHAPI_API_KEY),
        "searchapi_configured": bool(SEARCHAPI_API_KEY),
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

        initial_error = None if SEARCHAPI_API_KEY else "Background price monitoring requires SEARCHAPI_API_KEY in .env"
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
    notice = "" if SEARCHAPI_API_KEY else " (Note: Background checks require SEARCHAPI_API_KEY in backend .env)"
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


@app.get("/api/search-products")
def search_products():
    """Live Google Shopping search across stores via SearchApi."""
    query = request.args.get("q", "").strip()
    if not query:
        return jsonify({"message": "Please enter a product search query."}), 400
    if len(query) > 160:
        return jsonify({"message": "Search query too long."}), 400

    store_filter = request.args.get("store", "All Stores")
    if store_filter in ("All Stores", "Any store", "all", ""):
        store_filter = "Any store"

    if not SEARCHAPI_API_KEY:
        return jsonify({
            "configured": False,
            "status": "error",
            "error_code": "missing_api_key",
            "message": "SearchApi key not configured on backend. Add SEARCHAPI_API_KEY to your .env file."
        }), 503

    # Check cache first to preserve free API credits
    cached_data = get_cached_search(query, store_filter)
    if cached_data is not None:
        app.logger.info("Serving search for '%s' (%s) from in-memory cache", query, store_filter)
        return jsonify(cached_data)

    try:
        response = requests.get(
            "https://www.searchapi.io/api/v1/search",
            params={
                "engine": "google_shopping",
                "q": sanitize_search_query(query),
                "gl": "in",
                "hl": "en",
                "api_key": SEARCHAPI_API_KEY,
            },
            timeout=25,
        )
    except requests.exceptions.Timeout:
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "provider_timeout",
            "message": "Search request timed out. Please try again."
        }), 504
    except Exception as exc:
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "network_error",
            "message": f"Network error searching products: {exc}"
        }), 502

    if response.status_code in (401, 403):
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "invalid_api_key",
            "message": "Invalid or unauthorized SearchApi key. Please check your SEARCHAPI_API_KEY in .env."
        }), 502

    if response.status_code in (402, 429):
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "quota_exceeded",
            "message": "SearchApi free search quota exhausted or rate limit reached. Please try again later."
        }), 429

    if response.status_code != 200:
        provider_err = ""
        try:
            err_payload = response.json()
            if isinstance(err_payload, dict):
                provider_err = str(err_payload.get("error") or err_payload.get("message") or "").strip()
        except Exception:
            provider_err = ""
        lower_err = provider_err.lower()
        if any(kw in lower_err for kw in ("quota", "rate limit", "used all", "credit", "upgrade your plan")):
            return jsonify({
                "configured": True,
                "status": "error",
                "error_code": "quota_exceeded",
                "message": "SearchApi free search quota exhausted or rate limit reached. Please try again later."
            }), 429
        if any(kw in lower_err for kw in ("invalid api key", "unauthorized", "unauthenticated")):
            return jsonify({
                "configured": True,
                "status": "error",
                "error_code": "invalid_api_key",
                "message": "Invalid or unauthorized SearchApi key. Please check your SEARCHAPI_API_KEY in .env."
            }), 502
        detail = f": {provider_err}" if provider_err else ""
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "provider_error",
            "message": f"SearchApi returned HTTP {response.status_code}{detail}"
        }), 502

    try:
        payload = response.json()
    except Exception:
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "invalid_provider_response",
            "message": "Invalid JSON response from SearchApi"
        }), 502

    if payload.get("error"):
        err_text = str(payload.get("error"))
        lower_err = err_text.lower()
        if any(kw in lower_err for kw in ("quota", "rate limit", "used all", "credit", "upgrade your plan")):
            return jsonify({
                "configured": True,
                "status": "error",
                "error_code": "quota_exceeded",
                "message": "SearchApi free search quota exhausted or rate limit reached. Please try again later."
            }), 429
        if any(kw in lower_err for kw in ("invalid api key", "unauthorized", "unauthenticated")):
            return jsonify({
                "configured": True,
                "status": "error",
                "error_code": "invalid_api_key",
                "message": "Invalid or unauthorized SearchApi key. Please check your SEARCHAPI_API_KEY in .env."
            }), 502
        return jsonify({
            "configured": True,
            "status": "error",
            "error_code": "provider_error",
            "message": f"SearchApi error: {err_text}"
        }), 502

    results = []
    store_terms = STORE_MATCHES.get(store_filter, ())
    shopping_results = (
        payload.get("shopping_results")
        or payload.get("categorized_shopping_results")
        or payload.get("organic_results")
        or []
    )

    for item in shopping_results[:30]:
        title = str(item.get("title") or "")
        raw_seller = str(item.get("seller") or item.get("source") or "Online Store")
        seller = normalize_store_name(raw_seller)
        if store_terms and not any(term in seller.lower() for term in store_terms):
            continue

        raw_price_str = str(item.get("price") or "").strip()
        extracted_price = item.get("extracted_price")
        if extracted_price is None:
            match = re.search(r"[\d,]+(?:\.\d+)?", raw_price_str)
            if match:
                extracted_price = match.group(0).replace(",", "")
        elif isinstance(extracted_price, str):
            extracted_price = extracted_price.replace(",", "")
        try:
            numeric_price = float(extracted_price)
        except (TypeError, ValueError):
            numeric_price = None

        if numeric_price is not None and numeric_price <= 0:
            numeric_price = None

        if is_suspicious_offer(query, title, numeric_price or 0.0):
            continue

        if not raw_price_str and numeric_price is not None:
            raw_price_str = f"₹{int(numeric_price):,}" if numeric_price.is_integer() else f"₹{numeric_price:,.2f}"
        elif raw_price_str and not any(c in raw_price_str for c in ("₹", "$", "£", "€")):
            raw_price_str = f"₹{raw_price_str}"

        product_url = str(item.get("product_link") or item.get("offers_link") or item.get("link") or "")
        if urlparse(product_url).scheme not in ("http", "https"):
            product_url = ""

        thumbnail_url = str(item.get("thumbnail") or item.get("image") or "")

        results.append({
            "title": title[:300],
            "price": raw_price_str if raw_price_str else (numeric_price if numeric_price else "Price unavailable"),
            "price_string": raw_price_str,
            "numeric_price": numeric_price,
            "extracted_price": numeric_price,
            "currency": "INR",
            "source": seller,
            "store": seller,
            "thumbnail": thumbnail_url,
            "product_url": product_url,
            "rating": item.get("rating"),
            "reviews": item.get("reviews"),
            "delivery": item.get("delivery_return") or item.get("delivery") or "",
            "product_id": str(item.get("product_id") or "")
        })

    response_data = {
        "status": "success",
        "query": query,
        "store": store_filter,
        "provider": "searchapi",
        "results": results,
        "products": results,
        "items": results,
        "total": len(results),
        "count": len(results),
        "cached": False
    }

    # Store in memory cache only if valid results were found
    if results:
        set_cached_search(query, store_filter, response_data)

    return jsonify(response_data)


@app.get("/health")
@app.get("/api/health")
def api_health():
    """Health check endpoint providing status of backend, database, and API integrations."""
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
        "searchapi_configured": bool(SEARCHAPI_API_KEY),
        "serpapi_configured": bool(SEARCHAPI_API_KEY),  # For backward-compatibility with older Android clients
        "provider": "searchapi",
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


def fetch_shopping_context(query: str) -> str:
    """Fetch live shopping data for product/price questions and format as market context for Gemini."""
    if not SEARCHAPI_API_KEY:
        return ""
    q_lower = query.lower()
    shopping_keywords = (
        "price", "cost", "buy", "recommend", "best", "compare", "vs", "versus",
        "under", "budget", "cheap", "deal", "discount", "offer", "store",
        "phone", "mobile", "laptop", "headphone", "earphone", "earbuds", "watch",
        "tv", "camera", "tablet", "iphone", "samsung", "sony", "boat", "apple",
        "macbook", "ipad", "pixel", "oneplus", "xiaomi", "redmi", "realme"
    )
    if not any(kw in q_lower for kw in shopping_keywords) and len(query.split()) < 2:
        return ""

    search_q = re.sub(
        r"^(can you|please|tell me|what is the price of|price of|what are the best|best|recommend me|show me|find me)\s+",
        "",
        query,
        flags=re.IGNORECASE,
    ).strip()
    if not search_q:
        search_q = query

    try:
        cached = get_cached_search(search_q, "Any store")
        items = []
        if cached and "results" in cached:
            items = cached.get("results", [])[:5]
        else:
            resp = requests.get(
                "https://www.searchapi.io/api/v1/search",
                params={
                    "engine": "google_shopping",
                    "q": sanitize_search_query(search_q),
                    "gl": "in",
                    "hl": "en",
                    "api_key": SEARCHAPI_API_KEY,
                },
                timeout=8,
            )
            if resp.status_code == 200:
                p = resp.json()
                raw_items = (
                    p.get("shopping_results")
                    or p.get("categorized_shopping_results")
                    or p.get("organic_results")
                    or []
                )
                for item in raw_items[:5]:
                    title = str(item.get("title") or "")
                    seller = normalize_store_name(str(item.get("seller") or item.get("source") or "Online Store"))
                    raw_price = str(item.get("price") or "")
                    if title and raw_price:
                        items.append({"title": title, "price": raw_price, "store": seller})

        if not items:
            return ""

        context_lines = ["[LIVE GOOGLE SHOPPING MARKET DATA]"]
        for it in items[:4]:
            t = it.get("title") or ""
            p = it.get("price_string") or it.get("price") or ""
            s = it.get("store") or it.get("source") or "Online Store"
            context_lines.append(f"- {t} | Price: {p} | Retailer: {s}")
        context_lines.append("Use these real live listings in your response.")
        return "\n".join(context_lines)
    except Exception as exc:
        app.logger.info("Could not fetch shopping context for chat: %s", exc)
        return ""


@app.post("/chat")
def chat():
    if client is None:
        return error_response(
            "Gemini is not configured yet. Add GEMINI_API_KEY to your .env file and restart the app.",
            503,
        )

    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return error_response("Please send a valid chat message.", 400)

    message = data.get("message")
    if not isinstance(message, str):
        return error_response("Please enter a text message.", 400)

    message = message.strip()
    if not message:
        return error_response("Please enter a message.", 400)
    if len(message) > 2000:
        return error_response("Your message is too long. Please keep it under 2,000 characters.", 400)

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

    shopping_ctx = fetch_shopping_context(message)
    user_prompt = f"{shopping_ctx}\n\nUser Question: {message}" if shopping_ctx else message

    contents.append(
        types.Content(role="user", parts=[types.Part.from_text(text=user_prompt)])
    )

    try:
        response = client.models.generate_content(
            model=MODEL,
            contents=contents,
            config=types.GenerateContentConfig(
                system_instruction=SYSTEM_PROMPT,
                max_output_tokens=512,
                thinking_config=types.ThinkingConfig(thinking_level="low"),
            ),
        )
        reply = (response.text or "").strip()
        if not reply:
            return error_response(
                "I couldn't create a reply just now. Please try again.", 502
            )
        return jsonify({"status": "success", "reply": reply})

    except errors.APIError as exc:
        app.logger.error(
            "Gemini API returned HTTP %s: %s",
            exc.code,
            getattr(exc, "message", "No error details returned"),
        )
        if exc.code in (401, 403):
            return error_response(
                "Gemini could not authorize this request. Check that your API key is active and has access to the selected model.",
                502,
            )
        if exc.code == 429:
            api_message = str(getattr(exc, "message", "")).lower()
            if "per day" in api_message or "quota" in api_message:
                fallback_reply = generate_fallback_reply(contents)
                if fallback_reply:
                    return jsonify({"reply": fallback_reply})
                return error_response(
                    "The Gemini daily request quota for this model has been reached. Please try again after the quota resets, or review your Gemini API plan and limits.",
                    503,
                )
            return error_response(
                "Gemini is receiving too many requests right now. Please try again shortly.",
                503,
            )
        if exc.code in (503, 504):
            fallback_reply = generate_fallback_reply(contents)
            if fallback_reply:
                return jsonify({"reply": fallback_reply})
        if exc.code >= 500:
            return error_response(
                "Gemini is temporarily unavailable. Please wait a short time and try again.",
                503,
            )
        if exc.code == 404:
            return error_response(
                f"The configured Gemini model '{MODEL}' was not found or is unavailable to this API key. Check GEMINI_MODEL in .env and restart the app.",
                502,
            )
        if exc.code == 400:
            return error_response(
                "Gemini rejected the request settings. Check the model and generation settings in backend.py, then restart the app.",
                502,
            )
        return error_response(
            f"Gemini couldn't complete that request (HTTP {exc.code}). Please try again in a moment.",
            502,
        )
    except Exception as exc:
        exception_names = {item.__name__ for item in type(exc).__mro__}
        if isinstance(exc, TimeoutError) or any(
            name.endswith("Timeout") or name in {"TimeoutException", "APITimeoutError"}
            for name in exception_names
        ):
            app.logger.warning("Gemini request timed out")
            fallback_reply = generate_fallback_reply(contents)
            if fallback_reply:
                return jsonify({"reply": fallback_reply})
            return error_response(
                "Gemini is taking longer than expected. Please try again in a moment.",
                504,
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
            )
        app.logger.exception("Unexpected chatbot error")
        return error_response(
            "Something went wrong while preparing the reply. Please try again.",
            500,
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

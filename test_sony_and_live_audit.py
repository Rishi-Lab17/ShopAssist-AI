import urllib.request
import urllib.parse
import json
import time
import re

BASE_URL = "http://127.0.0.1:5000"

def get(path):
    url = f"{BASE_URL}{path}"
    req = urllib.request.Request(url, headers={"User-Agent": "TestAudit/1.0"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.status, json.loads(resp.read().decode())

def post(path, payload):
    url = f"{BASE_URL}{path}"
    data = json.dumps(payload).encode()
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json", "User-Agent": "TestAudit/1.0"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.status, json.loads(resp.read().decode())

def delete(path):
    url = f"{BASE_URL}{path}"
    req = urllib.request.Request(url, headers={"User-Agent": "TestAudit/1.0"}, method="DELETE")
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.status, json.loads(resp.read().decode())

def extract_numeric(p_val):
    if isinstance(p_val, (int, float)):
        return float(p_val)
    if not p_val:
        return 0.0
    m = re.search(r"[\d,]+(?:\.\d+)?", str(p_val))
    if m:
        try:
            return float(m.group(0).replace(",", ""))
        except ValueError:
            return 0.0
    return 0.0

def run_audit():
    print("=== SHOPASSIST AI FINAL AUDIT & SONY WH-1000XM5 VERIFICATION ===")

    # 1. Health check
    status, health = get("/api/health")
    print(f"\n[1] Health Check: HTTP {status}")
    print(f"    Status: {health.get('status')}")
    print(f"    Gemini Configured: {health.get('gemini_configured')}")
    print(f"    SearchApi Configured: {health.get('searchapi_configured')}")
    assert health.get("status") == "healthy"
    assert health.get("searchapi_configured") is True

    # 2. Live Sony WH-1000XM5 search and price accuracy
    print(f"\n[2] Searching for 'Sony WH-1000XM5'...")
    status, res = get("/api/search-products?q=Sony+WH-1000XM5")
    products = res.get("products", [])
    print(f"    HTTP {status}, Products found: {len(products)}")
    assert len(products) > 0, "No products returned for Sony WH-1000XM5"

    num_prices = [extract_numeric(p.get("numeric_price") or p.get("price")) for p in products]
    valid_prices = [p for p in num_prices if p > 0]

    print(f"    Top 5 results:")
    for i, p in enumerate(products[:5], 1):
        u = p.get('url') or p.get('product_url') or ''
        print(f"      {i}. {p.get('title')} | {p.get('store')} | Price: {p.get('price')}")
        print(f"         URL: {u[:60]}... | Thumb: {bool(p.get('thumbnail'))}")

    min_price = min(valid_prices)
    max_price = max(valid_prices)
    print(f"    Price range across valid offers: min=₹{min_price:,.2f}, max=₹{max_price:,.2f}")

    # Verify that boAt Rockerz (₹2,549) or cases (< ₹2,000) are NOT present
    for p in products:
        title_lower = p["title"].lower()
        price = extract_numeric(p.get("numeric_price") or p.get("price"))
        assert "boat" not in title_lower, f"Unrelated brand found: {p['title']}"
        assert not any(acc in title_lower for acc in ["case", "cover", "silicone", "cable", "cushion", "ear pads", "skins", "wraps"]), f"Accessory leaked: {p['title']}"
        assert price > 10000, f"Suspiciously low price for Sony WH-1000XM5: {price} ({p['title']})"
    print("    [PASS] All Sony WH-1000XM5 results are genuine headphones (> ₹10,000), no accessories, no boAt!")

    # 3. Store filters
    print(f"\n[3] Testing Store Filters for 'Sony WH-1000XM5'...")
    for store in ["Amazon", "Walmart", "Best Buy", "Target", "eBay", "All Stores"]:
        q_store = "" if store == "All Stores" else store
        status, s_res = get(f"/api/search-products?q=Sony+WH-1000XM5&store={urllib.parse.quote(q_store)}")
        s_prods = s_res.get("products", [])
        print(f"    Store '{store}': HTTP {status}, Found: {len(s_prods)}")
        if s_prods and store != "All Stores":
            for sp in s_prods:
                assert store.lower() in sp["store"].lower(), f"Filter mismatch: expected {store}, got {sp['store']}"
    print("    [PASS] Store filters verified!")

    # 4. Price Alert creation & Sony Price Check accuracy
    print(f"\n[4] Price Alert for Sony WH-1000XM5...")
    # Create alert with target price 24000
    alert_payload = {
        "product": "Sony WH-1000XM5",
        "target_price": 24000.0,
        "store": "Any store",
        "email": "audit@shopassist.test"
    }
    status, create_res = post("/api/price-alerts", alert_payload)
    alert_obj = create_res.get("alert") or create_res
    alert_id = alert_obj.get("id") or create_res.get("id")
    print(f"    Create Alert: HTTP {status}, ID: {alert_id}")
    assert alert_id is not None and alert_id > 0

    # Check alert trigger
    status, check_res = post(f"/api/price-alerts/{alert_id}/check", {})
    print(f"    Trigger Price Check: HTTP {status}, status={check_res.get('status')}")

    # Retrieve alerts to verify updated current_price
    status, alerts_res = get("/api/price-alerts")
    alerts_list = alerts_res.get("alerts", [])
    created_alert = next((a for a in alerts_list if a["id"] == alert_id), None)
    assert created_alert is not None
    current_price = created_alert.get("current_price")
    print(f"    Alert in SQLite: target=₹{created_alert['target_price']:,.2f}, current=₹{current_price:,.2f}")
    print(f"    Matched item: {created_alert.get('current_title')} from {created_alert.get('current_source')}")
    assert current_price is not None and current_price > 10000, f"Alert picked suspicious price: {current_price}"
    print(f"    [PASS] Alert price resolved accurately to ₹{current_price:,.2f} (> ₹10,000)! Not ₹2,549!")

    # Clean up alert
    status, del_res = delete(f"/api/price-alerts/{alert_id}")
    print(f"    Delete Alert: HTTP {status}, deleted={del_res.get('deleted')}")

    # 5. Gemini Chat test
    print(f"\n[5] Gemini Chat Integration...")
    chat_payload = {
        "message": "Hi! Briefly recommend whether the Sony WH-1000XM5 or Bose QC Ultra is better for noise cancellation."
    }
    chat_res = {}
    for attempt in range(1, 4):
        try:
            status, chat_res = post("/chat", chat_payload)
            print(f"    Attempt {attempt}: Chat HTTP {status}")
            if status == 200:
                break
        except Exception as e:
            print(f"    Attempt {attempt} failed: {e}")
            if attempt < 3:
                time.sleep(3)
    reply = chat_res.get("reply") or chat_res.get("response") or ""
    print(f"    Response preview: \"{reply[:120]}...\"")
    assert len(reply) > 20, f"Gemini response too short: {reply}"
    print("    [PASS] Gemini returned genuine AI recommendation!")

    print("\n=== ALL AUDIT CHECKS PASSED SUCCESSFULLY ===")

if __name__ == "__main__":
    run_audit()

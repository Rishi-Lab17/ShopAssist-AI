import os
import requests
from dotenv import load_dotenv
from backend import is_suspicious_offer

load_dotenv()
api_key = os.getenv("SEARCHAPI_API_KEY")

resp = requests.get(
    "https://www.searchapi.io/api/v1/search",
    params={
        "engine": "google_shopping",
        "q": "Sony WH-1000XM5",
        "gl": "in",
        "hl": "en",
        "api_key": api_key,
        "num": 30
    },
    timeout=15
)
data = resp.json()
items = data.get("shopping_results", [])
print(f"Total raw items from SearchApi: {len(items)}")

accepted = []
rejected = []
for item in items:
    title = str(item.get("title") or "")
    price = item.get("extracted_price") or 0.0
    store = item.get("seller") or item.get("source") or "Online"
    if is_suspicious_offer("Sony WH-1000XM5", title, float(price)):
        rejected.append((store, price, title))
    else:
        accepted.append((store, price, title))

print(f"\n--- ACCEPTED ({len(accepted)}) ---")
for s, p, t in accepted:
    print(f"  [{s}] ₹{p} -> {t[:70]}")

print(f"\n--- REJECTED ({len(rejected)}) ---")
for s, p, t in rejected:
    print(f"  [{s}] ₹{p} -> {t[:70]}")

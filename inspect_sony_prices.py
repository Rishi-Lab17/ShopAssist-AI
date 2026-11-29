import urllib.request
import json
import re

url = "http://127.0.0.1:5000/api/search-products?q=Sony+WH-1000XM5"
req = urllib.request.Request(url, headers={"User-Agent": "TestAudit/1.0"})
with urllib.request.urlopen(req, timeout=30) as resp:
    data = json.loads(resp.read().decode())

for i, p in enumerate(data.get("products", []), 1):
    title = p.get("title")
    price = p.get("price")
    store = p.get("store")
    print(f"{i:2d}. [{store}] {price} -> {title}")

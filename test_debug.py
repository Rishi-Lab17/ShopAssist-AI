import urllib.request
import json

url = "http://127.0.0.1:5000/api/search-products?q=Sony+WH-1000XM5"
req = urllib.request.Request(url, headers={"User-Agent": "TestAudit/1.0"})
with urllib.request.urlopen(req, timeout=30) as resp:
    data = json.loads(resp.read().decode())

print("Keys:", data.keys())
print("Total:", data.get("total"))
print("Products count:", len(data.get("products", [])))
if not data.get("products"):
    print("Full response:", data)

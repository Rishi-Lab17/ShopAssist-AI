import re
from backend import is_suspicious_offer

titles = [
    "Sony WH-1000XM5 Wireless Noise Headphones",
    "Sony Unisex Best Active Wireless Bluetooth Headphones with Mic-WH-1000XM5",
    "Sony WH-1000XM5 Active Noise Cancelling Wireless Headphones",
    "Sony WF-1000XM5 Wireless Noise Cancelling Earbuds",
    "XtremeSkins Sony WH-1000XM5 Skins & Wraps UK",
    "Sony WH 1000xm5"
]

q = "Sony WH-1000XM5"
for t in titles:
    suspicious = is_suspicious_offer(q, t, 24000.0)
    print(f"Title: {t}\n -> Suspicious: {suspicious}\n")

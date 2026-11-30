import os
import sqlite3
import threading
import time
from backend import open_alert_db, initialize_alert_db, is_price_monitor_enabled

def test_sqlite_fix():
    print("=== TESTING SQLITE LOCK & CONCURRENCY FIX ===")

    # 1. Test initialization
    initialize_alert_db()
    with open_alert_db() as conn:
        mode = conn.execute("PRAGMA journal_mode;").fetchone()[0]
        print(f"[1] SQLite journal_mode is: {mode}")
        assert mode.lower() == "wal", f"Expected WAL, got {mode}"
    print("    [PASS] WAL mode verified!")

    # 2. Test concurrent read/write threads
    print("\n[2] Testing 10 concurrent threads reading/writing SQLite...")
    errors = []

    def worker(worker_id):
        try:
            for i in range(5):
                with open_alert_db() as conn:
                    conn.execute("SELECT COUNT(*) FROM price_alerts").fetchone()
                    # Safe no-op update to test write lock concurrency
                    conn.execute("UPDATE price_alerts SET status = status WHERE id = 999999")
                time.sleep(0.01)
        except Exception as e:
            errors.append(f"Worker {worker_id}: {e}")

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(10)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    print(f"    Errors encountered during concurrent execution: {len(errors)}")
    assert len(errors) == 0, f"Concurrency errors: {errors}"
    print("    [PASS] Zero database locked errors across all concurrent threads!")

    # 3. Test price monitor enabled check
    print("\n[3] Testing is_price_monitor_enabled()...")
    os.environ["RENDER"] = "true"
    assert not is_price_monitor_enabled(), "Should be disabled on Render Free"
    print("    Render Free: Disabled = True [PASS]")

    os.environ["RENDER"] = "false"
    os.environ["DISABLE_PRICE_MONITOR"] = "true"
    assert not is_price_monitor_enabled(), "Should be disabled when DISABLE_PRICE_MONITOR=true"
    print("    DISABLE_PRICE_MONITOR=true: Disabled = True [PASS]")

    print("\n=== ALL SQLITE & CONCURRENCY TESTS PASSED! ===")

if __name__ == "__main__":
    test_sqlite_fix()

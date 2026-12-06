# Post a System announcement to everyone (run on the server phone):
#   python announce.py "New update out! Here's what's new..."
import json, os, sys, urllib.error, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = os.environ.get("PORT", "8080")
text = " ".join(sys.argv[1:]).strip()
if not text:
    sys.exit('Usage: python announce.py "your message"')
try:
    key = open(os.path.join(HERE, "admin_key.txt")).read().strip()
except FileNotFoundError:
    sys.exit("admin_key.txt not found - start the server once first.")
req = urllib.request.Request(
    f"http://127.0.0.1:{PORT}/admin/system", method="POST",
    data=json.dumps({"key": key, "text": text}).encode(),
    headers={"Content-Type": "application/json"})
try:
    print("Sent:", json.load(urllib.request.urlopen(req, timeout=15)))
except urllib.error.HTTPError as e:
    sys.exit("Failed: " + e.read().decode())
except Exception as e:
    sys.exit("Could not reach the server - is it running? (" + str(e) + ")")

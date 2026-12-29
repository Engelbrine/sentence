# Chat server. Run in Termux:  python server.py
import json, os, hashlib, hmac, secrets, threading, re, time, base64, subprocess, tempfile, collections
import urllib.error, urllib.parse, urllib.request
import smtplib, ssl
from email.message import EmailMessage
from email.utils import formataddr
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

PORT = int(os.environ.get("PORT", 8080))
DB_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "data.json")
lock = threading.Lock()


def load():
    if os.path.exists(DB_FILE):
        with open(DB_FILE) as f:
            return json.load(f)
    return {"users": {}, "requests": [], "messages": [], "next_id": 1}


db = load()
db.setdefault("groups", {})
db.setdefault("gmessages", [])
db.setdefault("next_group", 1)
db.setdefault("next_gmsg", 1)
db.setdefault("system", [])
db.setdefault("next_sys", 1)
db.setdefault("next_note", 1)
db.setdefault("media", {})


def save():
    tmp = DB_FILE + ".tmp"
    with open(tmp, "w") as f:
        json.dump(db, f)
    os.replace(tmp, DB_FILE)


def hash_pw(pw, salt_hex):
    return hashlib.pbkdf2_hmac("sha256", pw.encode(), bytes.fromhex(salt_hex), 100000).hex()


# ---------- push notifications (Firebase Cloud Messaging) ----------
HERE = os.path.dirname(os.path.abspath(__file__))
SA_FILE = os.environ.get("SA_FILE", os.path.join(HERE, "service-account.json"))
FCM_SEND_URL = os.environ.get("FCM_SEND_URL", "https://fcm.googleapis.com/v1/projects/{project}/messages:send")
try:
    with open(SA_FILE) as f:
        SA = json.load(f)
except Exception:
    SA = None
_tok = {"value": None, "exp": 0}
_tok_lock = threading.Lock()


def b64url(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def sign_rs256(data):
    # Uses the openssl command (Termux: pkg install openssl-tool)
    with tempfile.NamedTemporaryFile("w", suffix=".pem", delete=False) as kf:
        kf.write(SA["private_key"])
        path = kf.name
    try:
        os.chmod(path, 0o600)
        return subprocess.run(["openssl", "dgst", "-sha256", "-sign", path],
                              input=data, capture_output=True, check=True).stdout
    finally:
        os.remove(path)


def access_token():
    with _tok_lock:
        if _tok["value"] and time.time() < _tok["exp"] - 60:
            return _tok["value"]
        now = int(time.time())
        token_uri = SA.get("token_uri", "https://oauth2.googleapis.com/token")
        head = b64url(json.dumps({"alg": "RS256", "typ": "JWT"}).encode())
        claim = b64url(json.dumps({"iss": SA["client_email"],
                                   "scope": "https://www.googleapis.com/auth/firebase.messaging",
                                   "aud": token_uri, "iat": now, "exp": now + 3600}).encode())
        signing_input = head + "." + claim
        assertion = signing_input + "." + b64url(sign_rs256(signing_input.encode()))
        data = urllib.parse.urlencode({"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
                                       "assertion": assertion}).encode()
        resp = json.load(urllib.request.urlopen(urllib.request.Request(token_uri, data=data), timeout=15))
        _tok["value"] = resp["access_token"]
        _tok["exp"] = time.time() + int(resp.get("expires_in", 3600))
        return _tok["value"]


def send_all(tokens, data):
    try:
        at = access_token()
    except Exception as e:
        print("push: could not get an access token:", e)
        return
    url = FCM_SEND_URL.format(project=SA["project_id"])
    dead = []
    for t in tokens:
        body = json.dumps({"message": {"token": t, "data": data, "android": {"priority": "high"}}}).encode()
        req = urllib.request.Request(url, data=body, headers={
            "Authorization": "Bearer " + at, "Content-Type": "application/json"})
        try:
            urllib.request.urlopen(req, timeout=15)
            if data.get("type") == "call":
                print("[call] Google accepted the ring notification")
        except urllib.error.HTTPError as e:
            if e.code == 404:          # token no longer valid (app uninstalled)
                dead.append(t)
            else:
                print("push failed:", e.code, e.read()[:200])
        except Exception as e:
            print("push failed:", e)
    if dead:
        with lock:
            for u in db["users"].values():
                u["fcm"] = [x for x in u.get("fcm", []) if x not in dead]
            save()


def push(keys, data):
    """Send a notification to every device of the given users (runs in the background)."""
    is_call = data.get("type") == "call"
    if not SA:
        if is_call:
            print("[call] NO ring sent: push notifications are OFF (service-account.json missing)")
        return
    tokens = []
    for k in keys:
        tokens += db["users"][k].get("fcm", [])
    if is_call:
        who = ", ".join(db["users"][k]["username"] for k in keys)
        if tokens:
            print("[call] ringing %s: sending to %d phone(s)" % (who, len(tokens)))
        else:
            print("[call] NO ring sent: %s has no phone registered for push (they must open the app once, logged in, with the Firebase build)" % who)
    if tokens:
        # Google reserves some key names (like "from") and rejects the whole message if they appear
        data = {("sender" if k == "from" else k): str(v)[:600] for k, v in data.items()}
        threading.Thread(target=send_all, args=(tokens, data), daemon=True).start()


# Secret that lets you post System announcements (created on first start)
KEY_FILE = os.path.join(HERE, "admin_key.txt")
if os.path.exists(KEY_FILE):
    with open(KEY_FILE) as f:
        ADMIN_KEY = f.read().strip()
else:
    ADMIN_KEY = secrets.token_hex(16)
    with open(KEY_FILE, "w") as f:
        f.write(ADMIN_KEY)
    os.chmod(KEY_FILE, 0o600)


def add_note(key, note):
    """Store a notification (like 'you were added to a group') for a user."""
    note = dict(note)
    note["id"] = db["next_note"]
    note["ts"] = int(time.time())
    db["next_note"] += 1
    lst = db["users"][key].setdefault("notes", [])
    lst.append(note)
    del lst[:-30]


AVATAR_DIR = os.path.join(HERE, "avatars")
os.makedirs(AVATAR_DIR, exist_ok=True)
NAME_COOLDOWN = 14 * 24 * 3600   # seconds between username changes


def now():
    """Real (wall-clock) time. If the phone's clock ever goes backwards we
    never go back with it, so waiting periods can't be stretched."""
    t = time.time()
    hw = db.get("clock_hw", 0)
    if t < hw:
        return hw
    db["clock_hw"] = t
    return t


def name_wait(u):
    """Seconds until this user may change their username again.
    Based on saved dates, so time the server was switched off still counts."""
    base = u.get("name_changed") or u.get("created")
    if not base:
        return 0          # accounts from before this feature can change once
    return max(0, int(base + NAME_COOLDOWN - now()))


def human_wait(sec):
    d, rem = divmod(int(sec), 86400)
    h = rem // 3600
    if d >= 1:
        text = "%d day%s" % (d, "" if d == 1 else "s")
        if h:
            text += " and %d hour%s" % (h, "" if h == 1 else "s")
        return text
    if h >= 1:
        return "%d hour%s" % (h, "" if h == 1 else "s")
    return "less than an hour"


def rename_user(old, new_name):
    users = db["users"]
    new = new_name.lower()
    old_display = users[old]["username"]
    users[old]["username"] = new_name
    for u in users.values():
        for n in u.get("notes", []):
            if n.get("by") == old_display:
                n["by"] = new_name
    if new == old:
        return
    users[new] = users.pop(old)
    for u in users.values():
        u["friends"] = [new if f == old else f for f in u["friends"]]
        u["muted"] = [new if f == old else f for f in u.get("muted", [])]
        rd = u.get("read", {})
        if old in rd:
            rd[new] = rd.pop(old)
        nt = u.get("notif", {})
        if old in nt:
            nt[new] = nt.pop(old)
        for lst in ("archived", "ignored"):
            u[lst] = [new if k == old else k for k in u.get(lst, [])]
    for r in db["requests"]:
        if r["from"] == old:
            r["from"] = new
        if r["to"] == old:
            r["to"] = new
    for m in db["messages"]:
        if m["from"] == old:
            m["from"] = new
        if m["to"] == old:
            m["to"] = new
    for g in db["groups"].values():
        g["members"] = [new if k == old else k for k in g["members"]]
        if g.get("owner") == old:
            g["owner"] = new
    for m in db["gmessages"]:
        if m["from"] == old:
            m["from"] = new
    for md in db["media"].values():
        if md["from"] == old:
            md["from"] = new
        if md["to"] == old:
            md["to"] = new
    try:
        os.replace(os.path.join(AVATAR_DIR, old + ".jpg"), os.path.join(AVATAR_DIR, new + ".jpg"))
    except OSError:
        pass


def notif_for(u, key):
    """Per-chat notification switches for user u (all on unless changed)."""
    d = u.get("notif", {}).get(key, {})
    return {k: d.get(k, True) for k in ("mentions", "images", "calls", "voice")}


def box_of(u, key):
    """Where a chat lives for user u: '' (main list), 'archived' or 'ignored'."""
    if key in u.get("archived", []):
        return "archived"
    if key in u.get("ignored", []):
        return "ignored"
    return ""


def quiet(u, key):
    """True if u should get no push notifications from this chat."""
    return key in u.get("muted", []) or box_of(u, key) != ""


# ---------- password reset by email ----------
MAIL_FILE = os.environ.get("MAIL_FILE", os.path.join(HERE, "mail.json"))
try:
    with open(MAIL_FILE) as f:
        MAIL = json.load(f)
except Exception:
    MAIL = None
RESET_TTL = int(os.environ.get("RESET_TTL", 15 * 60))          # code lifetime (seconds)
RESET_COOLDOWN = int(os.environ.get("RESET_COOLDOWN", 60))     # seconds between code requests
RESET_MAX_TRIES = 5
_forgot_last = {}


def send_reset_mail(to, username, code):
    body = ("Hi %s,\n\nYour Sentence password reset code is:\n\n    %s\n\n"
            "It works for %d minutes. If you didn't ask for this, you can ignore this email - "
            "your password has not changed.\n\n- Sentence\n" % (username, code, RESET_TTL // 60))
    if not MAIL:
        print("[email is not set up] password reset code for %s: %s" % (username, code))
        return

    def run():
        try:
            msg = EmailMessage()
            msg["Subject"] = "Your Sentence password reset code"
            msg["From"] = formataddr((MAIL.get("from_name", "Sentence"), MAIL["user"]))
            msg["To"] = to
            msg.set_content(body)
            mode = MAIL.get("security", "ssl")
            host = MAIL.get("host", "smtp.gmail.com")
            port = int(MAIL.get("port", 465 if mode == "ssl" else 587))
            ctx = ssl.create_default_context()
            if mode == "ssl":
                server = smtplib.SMTP_SSL(host, port, timeout=20, context=ctx)
            else:
                server = smtplib.SMTP(host, port, timeout=20)
                if mode == "starttls":
                    server.starttls(context=ctx)
            with server:
                if MAIL.get("password"):
                    server.login(MAIL["user"], MAIL["password"])
                server.send_message(msg)
        except Exception as e:
            print("could not send the email:", e)
    threading.Thread(target=run, daemon=True).start()


def reset_hash(salt, code):
    return hashlib.sha256((salt + code).encode()).hexdigest()


def find_account(who):
    who = who.strip().lower()
    users = db["users"]
    if who in users:
        return who
    for k, u in users.items():
        if u["email"] == who:
            return k
    return None


def check_reset(who, code):
    """Returns the user if the code is right. Wrong guesses are counted."""
    bad = "That code is invalid or has expired"
    key = find_account(who)
    u = db["users"].get(key) if key else None
    r = u.get("reset") if u else None
    if not r or now() > r["expires"] or r["tries"] >= RESET_MAX_TRIES:
        raise Err(400, bad)
    code = "".join(ch for ch in str(code) if ch.isdigit())
    if not hmac.compare_digest(r["hash"], reset_hash(r["salt"], code)):
        r["tries"] += 1
        if r["tries"] >= RESET_MAX_TRIES:
            u.pop("reset", None)
        save()
        raise Err(400, bad)
    return u


# ---------- voice calls (audio is relayed through this server) ----------
RING_TIMEOUT = int(os.environ.get("RING_TIMEOUT", 45))   # seconds a call rings
BEAT_TIMEOUT = int(os.environ.get("BEAT_TIMEOUT", 15))   # seconds of silence before a call is dropped
call_cv = threading.Condition()
calls = {}   # call id -> call (kept in memory only)


def call_view(c, me):
    other = c["callee"] if me == c["caller"] else c["caller"]
    return {"id": c["id"], "with": db["users"][other]["username"],
            "role": "caller" if me == c["caller"] else "callee",
            "state": c["state"], "reason": c.get("reason", "")}


def call_reaper():
    """Ends calls nobody answered and calls where a phone stopped responding."""
    while True:
        time.sleep(1)
        try:
            with lock:
                with call_cv:
                    t = time.time()
                    for cid, c in list(calls.items()):
                        if c["state"] == "ringing" and t - c["created"] > RING_TIMEOUT:
                            c["state"], c["reason"], c["ended"] = "ended", "missed", t
                            if not c["silent"]:
                                name = db["users"][c["caller"]]["username"]
                                push([c["callee"]], {"type": "missed_call", "title": "Missed call",
                                                     "body": name + " called you", "from": name, "call_id": cid})
                        elif c["state"] == "active" and any(t - c["beat"][k] > BEAT_TIMEOUT for k in c["beat"]):
                            c["state"], c["reason"], c["ended"] = "ended", "lost", t
                        elif c["state"] == "ended" and t - c["ended"] > 60:
                            del calls[cid]
                    call_cv.notify_all()
        except Exception as e:
            print("call reaper:", e)


# ---------- photos in chats ----------
MEDIA_DIR = os.path.join(HERE, "media")
os.makedirs(MEDIA_DIR, exist_ok=True)
MEDIA_MAX = 3 * 1000 * 1000          # biggest photo accepted (bytes)
MEDIA_KEEP = 30 * 24 * 3600          # photos are deleted from the server after 30 days


def msg_json(m):
    out = {"id": m["id"], "from": db["users"][m["from"]]["username"], "text": m["text"], "ts": m.get("ts", 0)}
    if m.get("image"):
        out["image"] = m["image"]
    return out


def prune_media():
    cutoff = time.time() - MEDIA_KEEP
    for mid, md in list(db["media"].items()):
        if md.get("ts", 0) < cutoff:
            try:
                os.remove(os.path.join(MEDIA_DIR, mid + ".jpg"))
            except OSError:
                pass
            del db["media"][mid]


class Err(Exception):
    def __init__(self, code, msg):
        self.code, self.msg = code, msg


class Handler(BaseHTTPRequestHandler):
    def reply(self, code, obj):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def current_user(self):
        auth = self.headers.get("Authorization", "")
        tok = auth[7:] if auth.startswith("Bearer ") else ""
        if tok:
            for key, u in db["users"].items():
                if hmac.compare_digest(u["token"], tok):
                    u["last_seen"] = int(now())
                    return key
        raise Err(401, "Not logged in")

    def handle_req(self, method):
        u = urlparse(self.path)
        try:
            if u.path == "/call/audio":
                return self.handle_audio(method, u)
            if u.path == "/media/send" and method == "POST":
                return self.handle_media_upload(u)
            body = {}
            if method == "POST":
                n = int(self.headers.get("Content-Length", 0))
                if n > 1000000:
                    raise Err(413, "Too big")
                body = json.loads(self.rfile.read(n) or b"{}")
                if not isinstance(body, dict):
                    raise Err(400, "Bad request")
            q = parse_qs(u.query)
            deadline = time.time()
            if u.path == "/notifications" and int(q.get("since", ["-1"])[0]) >= 0:
                deadline += min(int(q.get("wait", ["0"])[0]), 30)   # long-poll
            while True:
                with lock:
                    result = self.route(method, u.path, q, body)
                if (u.path != "/notifications" or result["messages"]
                        or result["requests"] or time.time() >= deadline):
                    break
                time.sleep(1)
            if "_bytes" in result:
                data = result["_bytes"]
                self.send_response(200)
                self.send_header("Content-Type", "image/jpeg")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "max-age=31536000")
                self.end_headers()
                self.wfile.write(data)
            else:
                self.reply(200, result)
        except Err as e:
            self.reply(e.code, {"error": e.msg})
        except Exception:
            self.reply(400, {"error": "Bad request"})

    def handle_audio(self, method, u):
        """Raw audio in, raw audio out. Chunks are framed: [2-byte length][bytes]."""
        q = parse_qs(u.query)
        with lock:
            me = self.current_user()
        cid = q.get("id", [""])[0]
        if method == "POST":
            n = int(self.headers.get("Content-Length", 0))
            if n > 200000:
                raise Err(413, "Too big")
            data = self.rfile.read(n)
            chunks, i = [], 0
            while i + 2 <= len(data):
                ln = int.from_bytes(data[i:i + 2], "big")
                i += 2
                if ln == 0 or i + ln > len(data):
                    break
                chunks.append(data[i:i + ln])
                i += ln
            with call_cv:
                c = calls.get(cid)
                if not c or me not in (c["caller"], c["callee"]):
                    raise Err(404, "No such call")
                if c["state"] != "active":
                    raise Err(409, "The call is not active")
                c["beat"][me] = time.time()
                for ch in chunks:
                    c["seq"][me] += 1
                    c["buf"][me].append((c["seq"][me], ch))
                call_cv.notify_all()
            return self.reply(200, {"ok": True})
        since = int(q.get("since", ["0"])[0])
        deadline = time.time() + 1.0
        with call_cv:
            while True:
                c = calls.get(cid)
                if not c or me not in (c["caller"], c["callee"]):
                    raise Err(404, "No such call")
                other = c["callee"] if me == c["caller"] else c["caller"]
                c["beat"][me] = time.time()
                items = [(sq, b) for (sq, b) in c["buf"][other] if sq > since]
                if items or c["state"] != "active" or time.time() >= deadline:
                    break
                call_cv.wait(timeout=max(0.05, deadline - time.time()))
            state = c["state"]
        out = b"".join(sq.to_bytes(4, "big") + len(b).to_bytes(2, "big") + b for sq, b in items)
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(out)))
        self.send_header("X-Call-State", state)
        self.end_headers()
        self.wfile.write(out)

    def handle_media_upload(self, u):
        """A photo (JPEG bytes) sent into a chat or a group."""
        q = parse_qs(u.query)
        with lock:
            me = self.current_user()
        n = int(self.headers.get("Content-Length", 0))
        if n <= 0 or n > MEDIA_MAX:
            raise Err(413, "That photo is too big")
        data = self.rfile.read(n)
        if data[:2] != b"\xff\xd8":
            raise Err(400, "Photos must be JPEG")
        w = max(0, min(int(q.get("w", ["0"])[0]), 10000))
        h = max(0, min(int(q.get("h", ["0"])[0]), 10000))
        with lock:
            users = db["users"]
            mu = users[me]
            if q.get("group"):
                try:
                    gid = str(int(q["group"][0]))
                except ValueError:
                    raise Err(400, "Bad group")
                g = db["groups"].get(gid)
                if not g or me not in g["members"]:
                    raise Err(404, "No such group")
                if box_of(mu, "g:" + gid):
                    raise Err(403, "Remove this group from Archives to send photos")
                dest = "g:" + gid
            else:
                t = q.get("to", [""])[0].strip().lower()
                if t not in mu["friends"]:
                    raise Err(403, "You're not friends with that user")
                if box_of(mu, t):
                    raise Err(403, "Remove this chat from Archives or Ignored chats to send photos")
                dest = t
            mid = secrets.token_hex(10)
            with open(os.path.join(MEDIA_DIR, mid + ".jpg"), "wb") as f:
                f.write(data)
            db["media"][mid] = {"from": me, "to": dest, "ts": int(time.time()), "size": n}
            image = {"id": mid, "w": w, "h": h, "size": n}
            if dest.startswith("g:"):
                msg = {"id": db["next_gmsg"], "group": int(gid), "from": me, "text": "\U0001F4F7 Photo",
                       "ts": int(time.time()), "image": image}
                db["next_gmsg"] += 1
                db["gmessages"].append(msg)
                del db["gmessages"][:-10000]
                save()
                push([m for m in g["members"] if m != me and not quiet(users[m], "g:" + gid)],
                     {"type": "group", "title": g["name"], "body": mu["username"] + ": \U0001F4F7 Photo",
                      "group_id": gid, "group_name": g["name"]})
            else:
                msg = {"id": db["next_id"], "from": me, "to": dest, "text": "\U0001F4F7 Photo",
                       "ts": int(time.time()), "image": image}
                db["next_id"] += 1
                db["messages"].append(msg)
                del db["messages"][:-5000]
                save()
                if not quiet(users[dest], me):
                    push([dest], {"type": "chat", "title": mu["username"], "body": "\U0001F4F7 Photo",
                                  "from": mu["username"]})
            result = {"id": msg["id"], "media": mid}
        self.reply(200, result)

    def do_GET(self):
        self.handle_req("GET")

    def do_POST(self):
        self.handle_req("POST")

    def route(self, method, path, q, body):
        users = db["users"]

        if method == "POST" and path == "/signup":
            email = str(body.get("email", "")).strip().lower()
            name = str(body.get("username", "")).strip()
            pw = str(body.get("password", ""))
            if not re.fullmatch(r"[^@\s]+@[^@\s]+\.[^@\s]+", email):
                raise Err(400, "Enter a valid email")
            if not re.fullmatch(r"[A-Za-z0-9_]{3,20}", name):
                raise Err(400, "Username: 3-20 letters, numbers or _")
            if len(pw) < 6:
                raise Err(400, "Password must be at least 6 characters")
            if name.lower() in users:
                raise Err(409, "That username is already taken")
            if any(u["email"] == email for u in users.values()):
                raise Err(409, "That email already has an account")
            salt, tok = secrets.token_hex(16), secrets.token_hex(32)
            users[name.lower()] = {"username": name, "email": email, "salt": salt,
                                   "hash": hash_pw(pw, salt), "token": tok, "friends": [], "created": int(now())}
            save()
            return {"token": tok, "username": name}

        if method == "POST" and path == "/login":
            u = users.get(str(body.get("username", "")).strip().lower())
            pw = str(body.get("password", ""))
            if not u or not hmac.compare_digest(u["hash"], hash_pw(pw, u["salt"])):
                raise Err(401, "Wrong username or password")
            return {"token": u["token"], "username": u["username"]}

        if method == "POST" and path == "/password/forgot":
            who = str(body.get("who", "")).strip().lower()
            if not who:
                raise Err(400, "Enter your email or username")
            t = now()
            key = find_account(who)
            ident = key or who      # one cooldown per account, so email/username can't be alternated
            wait = RESET_COOLDOWN - (t - _forgot_last.get(ident, 0))
            if wait > 0:
                raise Err(429, "Please wait %d seconds before asking for another code" % int(wait + 1))
            if len(_forgot_last) > 1000:
                _forgot_last.clear()
            _forgot_last[ident] = t
            if key:
                code = "%06d" % secrets.randbelow(1000000)
                salt = secrets.token_hex(8)
                users[key]["reset"] = {"salt": salt, "hash": reset_hash(salt, code),
                                       "expires": t + RESET_TTL, "tries": 0}
                save()
                send_reset_mail(users[key]["email"], users[key]["username"], code)
            # same answer whether or not the account exists
            return {"ok": True, "message": "If that account exists, we sent a 6-digit code to its email."}

        if method == "POST" and path == "/password/verify":
            check_reset(str(body.get("who", "")), body.get("code", ""))
            return {"ok": True}

        if method == "POST" and path == "/password/reset":
            who, code, pw = str(body.get("who", "")), body.get("code", ""), str(body.get("password", ""))
            if len(pw) < 6:
                raise Err(400, "Password must be at least 6 characters")
            u = check_reset(who, code)
            u["salt"] = secrets.token_hex(16)
            u["hash"] = hash_pw(pw, u["salt"])
            u["token"] = secrets.token_hex(32)       # signs out every old session
            u["fcm"] = []
            u.pop("reset", None)
            save()
            return {"token": u["token"], "username": u["username"]}

        if method == "POST" and path == "/admin/system":
            if self.headers.get("Cf-Connecting-Ip") or self.headers.get("X-Forwarded-For"):
                raise Err(403, "Admin only works from the server phone")
            if not hmac.compare_digest(str(body.get("key", "")), ADMIN_KEY):
                raise Err(403, "Wrong admin key")
            text = str(body.get("text", "")).strip()[:1000]
            if not text:
                raise Err(400, "Empty message")
            sid = db["next_sys"]
            db["next_sys"] += 1
            db["system"].append({"id": sid, "text": text, "ts": int(time.time())})
            del db["system"][:-200]
            save()
            push(list(users.keys()), {"type": "system", "title": "System", "body": text})
            return {"ok": True, "id": sid}

        me = self.current_user()
        mu = users[me]

        if method == "GET" and path == "/overview":
            info = {}
            read = mu.get("read", {})
            for m in db["messages"]:
                if me not in (m["from"], m["to"]):
                    continue
                f = m["to"] if m["from"] == me else m["from"]
                d = info.setdefault(f, {"last": None, "unread": 0})
                d["last"] = m
                if m["to"] == me and m["id"] > read.get(f, 0):
                    d["unread"] += 1

            def friend_entry(f):
                d = info.get(f, {"last": None, "unread": 0})
                m = d["last"]
                status = ""
                if m and m["from"] == me:
                    if users[f].get("read", {}).get(me, 0) >= m["id"]:
                        status = "read"
                    elif users[f].get("last_seen", 0) > m.get("ts", 0):
                        status = "delivered"
                    else:
                        status = "sent"
                return {"username": users[f]["username"],
                        "last": m["text"] if m else "",
                        "last_from": users[m["from"]]["username"] if m else "",
                        "last_ts": m.get("ts", 0) if m else 0,
                        "unread": d["unread"], "status": status,
                        "muted": f in mu.get("muted", []),
                        "notif": notif_for(mu, f),
                        "box": box_of(mu, f),
                        "avatar_v": users[f].get("avatar_v", 0),
                        "_k": m["id"] if m else 0}
            entries = sorted((friend_entry(f) for f in mu["friends"]),
                             key=lambda e: (-e["_k"], e["username"].lower()))
            for e in entries:
                del e["_k"]
            sysm = db["system"]
            return {"me": mu["username"],
                    "system_id": sysm[-1]["id"] if sysm else 0,
                    "system_text": sysm[-1]["text"] if sysm else "",
                    "notes": mu.get("notes", []),
                    "system_ts": sysm[-1]["ts"] if sysm else 0,
                    "friends": entries,
                    "profile": {"bio": mu.get("bio", ""), "status": mu.get("status", ""),
                                "avatar_v": mu.get("avatar_v", 0), "name_wait": name_wait(mu), "stars": 0},
                    "requests": [users[r["from"]]["username"] for r in db["requests"] if r["to"] == me]}

        if method == "GET" and path == "/avatar":
            key = q.get("user", [""])[0].strip().lower()
            u = users.get(key)
            if not u or not u.get("avatar_v"):
                raise Err(404, "No avatar")
            try:
                with open(os.path.join(AVATAR_DIR, key + ".jpg"), "rb") as f:
                    return {"_bytes": f.read()}
            except OSError:
                raise Err(404, "No avatar")

        if method == "POST" and path == "/me/avatar":
            try:
                raw = base64.b64decode(str(body.get("image", "")))
            except Exception:
                raise Err(400, "Bad image")
            if len(raw) < 100 or len(raw) > 400000 or raw[:2] != b"\xff\xd8":
                raise Err(400, "Use a JPEG photo under 400 KB")
            with open(os.path.join(AVATAR_DIR, me + ".jpg"), "wb") as f:
                f.write(raw)
            mu["avatar_v"] = mu.get("avatar_v", 0) + 1
            save()
            return {"v": mu["avatar_v"]}

        if method == "POST" and path == "/me/profile":
            if "bio" in body:
                mu["bio"] = str(body["bio"]).strip()[:200]
            if "status" in body:
                mu["status"] = str(body["status"]).strip()[:40]
            save()
            return {"ok": True}

        if method == "POST" and path == "/me/username":
            wait = name_wait(mu)
            if wait > 0:
                raise Err(429, "You can change your username again in " + human_wait(wait))
            new = str(body.get("username", "")).strip()
            if not re.fullmatch(r"[A-Za-z0-9_]{3,20}", new):
                raise Err(400, "Username: 3-20 letters, numbers or _")
            if new == mu["username"]:
                raise Err(400, "That's already your username")
            if new.lower() != me and new.lower() in users:
                raise Err(409, "That username is already taken")
            rename_user(me, new)
            db["users"][new.lower()]["name_changed"] = int(now())
            save()
            return {"username": new}

        if method == "POST" and path == "/call/start":
            t = str(body.get("to", "")).strip().lower()
            if t not in mu["friends"]:
                raise Err(403, "You can only call your friends")
            if box_of(mu, t):
                raise Err(403, "Remove this chat from Archives or Ignored chats to call")
            with call_cv:
                for c in calls.values():
                    if c["state"] in ("ringing", "active"):
                        if me in (c["caller"], c["callee"]):
                            raise Err(409, "You're already on a call")
                        if t in (c["caller"], c["callee"]):
                            raise Err(409, "They're on another call")
                cid = secrets.token_hex(6)
                # their "Calls" switch off, or the chat archived/ignored: it rings for you only
                silent = box_of(users[t], me) != "" or not notif_for(users[t], me)["calls"]
                t0 = time.time()
                calls[cid] = {"id": cid, "caller": me, "callee": t, "state": "ringing", "created": t0,
                              "silent": silent, "beat": {me: t0, t: t0}, "seq": {me: 0, t: 0},
                              "buf": {me: collections.deque(maxlen=200), t: collections.deque(maxlen=200)}}
            if not silent:
                push([t], {"type": "call", "title": "Incoming call", "body": mu["username"] + " is calling you",
                           "from": mu["username"], "call_id": cid})
            return {"id": cid, "state": "ringing"}

        if method == "POST" and path == "/call/answer":
            with call_cv:
                c = calls.get(str(body.get("id", "")))
                if not c or c["callee"] != me:
                    raise Err(404, "No such call")
                if c["state"] != "ringing":
                    raise Err(409, "This call is no longer ringing")
                t0 = time.time()
                c["state"] = "active"
                c["beat"] = {c["caller"]: t0, c["callee"]: t0}
                call_cv.notify_all()
            return {"state": "active"}

        if method == "POST" and path == "/call/end":
            cancel_push = None
            with call_cv:
                c = calls.get(str(body.get("id", "")))
                if not c or me not in (c["caller"], c["callee"]):
                    raise Err(404, "No such call")
                if c["state"] != "ended":
                    was = c["state"]
                    c["state"], c["ended"] = "ended", time.time()
                    c["reason"] = "hangup" if was == "active" else ("cancelled" if me == c["caller"] else "declined")
                    if was == "ringing" and me == c["caller"] and not c["silent"]:
                        cancel_push = c
                    call_cv.notify_all()
            if cancel_push:
                push([cancel_push["callee"]], {"type": "call_end", "call_id": cancel_push["id"]})
            return {"ok": True}

        if method == "GET" and path == "/call/current":
            cid = q.get("id", [""])[0]
            with call_cv:
                found = None
                if cid:
                    c = calls.get(cid)
                    if c and me in (c["caller"], c["callee"]):
                        found = c
                else:
                    for c in calls.values():
                        if c["state"] in ("ringing", "active") and me in (c["caller"], c["callee"]):
                            if c["state"] == "ringing" and me == c["callee"] and c["silent"]:
                                continue
                            found = c
                            break
                return {"call": call_view(found, me) if found else None}

        if method == "POST" and path == "/archive":
            chat = str(body.get("chat", "")).strip().lower()
            kind = str(body.get("kind", ""))
            if chat.startswith("g:"):
                g = db["groups"].get(chat[2:])
                if not g or me not in g["members"]:
                    raise Err(404, "No such chat")
            elif chat not in mu["friends"]:
                raise Err(404, "No such chat")
            if kind not in ("archive", "ignore", "none"):
                raise Err(400, "Unknown option")
            if kind == "ignore" and chat.startswith("g:"):
                raise Err(400, "Groups can only be archived")
            for lst in ("archived", "ignored"):
                mu[lst] = [x for x in mu.get(lst, []) if x != chat]
            if kind == "archive":
                mu["archived"].append(chat)
            elif kind == "ignore":
                mu["ignored"].append(chat)
            save()
            return {"ok": True}

        if method == "POST" and path == "/notif":
            chat = str(body.get("chat", "")).strip().lower()
            setting = str(body.get("setting", ""))
            if chat.startswith("g:"):
                g = db["groups"].get(chat[2:])
                if not g or me not in g["members"]:
                    raise Err(404, "No such chat")
            elif chat not in mu["friends"]:
                raise Err(404, "No such chat")
            if setting == "chats":
                lst = [x for x in mu.get("muted", []) if x != chat]
                if not body.get("on"):
                    lst.append(chat)
                mu["muted"] = lst
            elif setting in ("mentions", "images", "calls", "voice"):
                mu.setdefault("notif", {}).setdefault(chat, {})[setting] = bool(body.get("on"))
            else:
                raise Err(400, "Unknown setting")
            save()
            return {"ok": True}

        if method == "POST" and path == "/friends/remove":
            t = str(body.get("username", "")).strip().lower()
            if t not in mu["friends"]:
                raise Err(404, "You're not friends")
            mu["friends"].remove(t)
            if me in users[t]["friends"]:
                users[t]["friends"].remove(me)
            db["requests"] = [r for r in db["requests"] if {r["from"], r["to"]} != {me, t}]
            mu["muted"] = [x for x in mu.get("muted", []) if x != t]
            users[t]["muted"] = [x for x in users[t].get("muted", []) if x != me]
            for lst in ("archived", "ignored"):
                mu[lst] = [x for x in mu.get(lst, []) if x != t]
                users[t][lst] = [x for x in users[t].get(lst, []) if x != me]
            save()
            return {"ok": True}

        if method == "POST" and path == "/mute":
            chat = str(body.get("chat", "")).strip().lower()
            if chat.startswith("g:"):
                g = db["groups"].get(chat[2:])
                if not g or me not in g["members"]:
                    raise Err(404, "No such chat")
            elif chat not in mu["friends"]:
                raise Err(404, "No such chat")
            lst = [x for x in mu.get("muted", []) if x != chat]
            if body.get("muted"):
                lst.append(chat)
            mu["muted"] = lst
            save()
            return {"ok": True}

        if method == "GET" and path == "/media":
            md = db["media"].get(q.get("id", [""])[0])
            gone = "That image is no longer available"
            if not md:
                raise Err(404, gone)
            if md["to"].startswith("g:"):
                g = db["groups"].get(md["to"][2:])
                allowed = bool(g) and me in g["members"]
            else:
                allowed = me in (md["from"], md["to"])
            if not allowed:
                raise Err(404, gone)
            try:
                with open(os.path.join(MEDIA_DIR, q["id"][0] + ".jpg"), "rb") as f:
                    return {"_bytes": f.read()}
            except OSError:
                raise Err(404, gone)

        if method == "GET" and path == "/users/profile":
            key = q.get("user", [""])[0].strip().lower()
            u = users.get(key)
            if not u:
                raise Err(404, "No such user")
            if key == me:
                rel = "me"
            elif key in mu["friends"]:
                rel = "friend"
            elif any(r["from"] == me and r["to"] == key for r in db["requests"]):
                rel = "sent"
            elif any(r["from"] == key and r["to"] == me for r in db["requests"]):
                rel = "incoming"
            else:
                rel = "none"
            return {"username": u["username"], "bio": u.get("bio", ""), "status": u.get("status", ""),
                    "avatar_v": u.get("avatar_v", 0), "friends": len(u["friends"]), "stars": 0,
                    "relation": rel}

        if method == "GET" and path == "/system":
            since = int(q.get("since", ["0"])[0])
            return {"messages": [{"id": m["id"], "from": "System", "text": m["text"], "ts": m["ts"]}
                                 for m in db["system"] if m["id"] > since]}

        if method == "POST" and path == "/notes/clear":
            mu["notes"] = []
            save()
            return {"ok": True}

        if method == "GET" and path == "/users/search":
            qs = q.get("q", [""])[0].strip().lower()
            if len(qs) < 2:
                return {"users": []}
            sent = {r["to"] for r in db["requests"] if r["from"] == me}
            got = {r["from"] for r in db["requests"] if r["to"] == me}
            found = []
            for k, u in users.items():
                if k == me or qs not in k:
                    continue
                status = ("friend" if k in mu["friends"] else "sent" if k in sent
                          else "incoming" if k in got else "none")
                found.append((0 if k.startswith(qs) else 1, k, {"username": u["username"], "status": status,
                                                       "avatar_v": u.get("avatar_v", 0)}))
            found.sort(key=lambda x: (x[0], x[1]))
            return {"users": [f[2] for f in found[:20]]}

        if method == "GET" and path == "/notifications":
            since = int(q.get("since", ["-1"])[0])
            known = set(x for x in q.get("known", [""])[0].lower().split(",") if x)
            pending = [users[r["from"]]["username"] for r in db["requests"] if r["to"] == me]
            out = []
            if since >= 0:
                out = [{"id": m["id"], "from": users[m["from"]]["username"], "text": m["text"]}
                       for m in db["messages"] if m["id"] > since and m["to"] == me]
            return {"messages": out,
                    "requests": [n for n in pending if n.lower() not in known],
                    "pending": pending, "max_id": db["next_id"] - 1}

        if method == "POST" and path == "/friends/add":
            t = str(body.get("username", "")).strip().lower()
            if t not in users:
                raise Err(404, "No user with that username")
            if t == me:
                raise Err(400, "That's you!")
            if t in mu["friends"]:
                raise Err(400, "Already friends")
            reqs = db["requests"]
            if any(r["from"] == me and r["to"] == t for r in reqs):
                raise Err(400, "Request already sent")
            incoming = [r for r in reqs if r["from"] == t and r["to"] == me]
            if incoming:  # they already asked us: just connect
                reqs.remove(incoming[0])
                mu["friends"].append(t)
                users[t]["friends"].append(me)
                save()
                return {"message": "You're now friends"}
            reqs.append({"from": me, "to": t})
            save()
            push([t], {"type": "request", "title": "Friend request",
                       "body": mu["username"] + " wants to add you", "from": mu["username"]})
            return {"message": "Request sent"}

        if method == "POST" and path == "/requests/respond":
            t = str(body.get("username", "")).strip().lower()
            match = [r for r in db["requests"] if r["from"] == t and r["to"] == me]
            if not match:
                raise Err(404, "No such request")
            db["requests"].remove(match[0])
            if body.get("accept"):
                if t not in mu["friends"]:
                    mu["friends"].append(t)
                if me not in users[t]["friends"]:
                    users[t]["friends"].append(me)
            save()
            return {"ok": True}

        if method == "POST" and path == "/send":
            t = str(body.get("to", "")).strip().lower()
            text = str(body.get("text", "")).strip()[:1000]
            if t not in mu["friends"]:
                raise Err(403, "You're not friends with that user")
            if box_of(mu, t):
                raise Err(403, "Remove this chat from Archives or Ignored chats to send messages")
            if not text:
                raise Err(400, "Empty message")
            db["messages"].append({"id": db["next_id"], "from": me, "to": t, "text": text,
                                   "ts": int(time.time())})
            db["next_id"] += 1
            del db["messages"][:-5000]
            save()
            if not quiet(users[t], me):
                push([t], {"type": "chat", "title": mu["username"], "body": text, "from": mu["username"]})
            return {"ok": True}

        if method == "GET" and path == "/messages":
            t = q.get("with", [""])[0].lower()
            since = int(q.get("since", ["0"])[0])
            if t not in mu["friends"]:
                raise Err(403, "You're not friends with that user")
            conv = [m for m in db["messages"] if {m["from"], m["to"]} == {me, t}]
            if conv:
                rd = mu.setdefault("read", {})
                if rd.get(t, 0) < conv[-1]["id"]:
                    rd[t] = conv[-1]["id"]
                    save()
            return {"messages": [
                msg_json(m) for m in conv if m["id"] > since]}

        if method == "POST" and path == "/fcm/register":
            tok = str(body.get("token", "")).strip()
            if not tok or len(tok) > 4096:
                raise Err(400, "Bad token")
            for u in users.values():
                if tok in u.get("fcm", []):
                    u["fcm"].remove(tok)
            mu.setdefault("fcm", []).append(tok)
            mu["fcm"] = mu["fcm"][-5:]
            save()
            return {"ok": True}

        if method == "POST" and path == "/fcm/unregister":
            tok = str(body.get("token", "")).strip()
            mu["fcm"] = [x for x in mu.get("fcm", []) if x != tok]
            save()
            return {"ok": True}

        # ---------- groups ----------
        def my_group(raw):
            try:
                gid = str(int(raw))
            except Exception:
                raise Err(400, "Bad group")
            g = db["groups"].get(gid)
            if not g or me not in g["members"]:
                raise Err(404, "No such group")
            return gid, g

        if method == "POST" and path == "/groups/create":
            name = str(body.get("name", "")).strip()[:30]
            if not name:
                raise Err(400, "Give the group a name")
            members = []
            for m in body.get("members", []):
                k = str(m).strip().lower()
                if k not in mu["friends"]:
                    raise Err(400, str(m) + " isn't your friend")
                if k not in members:
                    members.append(k)
            if len(members) < 2:
                raise Err(400, "Pick at least 2 friends")
            gid = db["next_group"]
            db["next_group"] += 1
            db["groups"][str(gid)] = {"id": gid, "name": name, "owner": me, "members": [me] + members}
            for k in members:
                add_note(k, {"type": "group_added", "group_id": gid, "group_name": name, "by": mu["username"]})
            save()
            push(members, {"type": "group_added", "title": name,
                           "body": mu["username"] + " added you to the group",
                           "group_id": gid, "group_name": name})
            return {"id": gid}

        if method == "GET" and path == "/groups":
            out = []
            for gid, g in db["groups"].items():
                if me not in g["members"]:
                    continue
                last = None
                for m in reversed(db["gmessages"]):
                    if str(m["group"]) == gid:
                        last = m
                        break
                unread = sum(1 for m in db["gmessages"]
                             if str(m["group"]) == gid and m["from"] != me
                             and m["id"] > g.get("read", {}).get(me, 0))
                out.append({"id": g["id"], "name": g["name"], "count": len(g["members"]),
                            "members": [users[k]["username"] for k in g["members"]],
                            "unread": unread, "last_ts": last.get("ts", 0) if last else 0,
                            "muted": ("g:" + gid) in mu.get("muted", []),
                            "notif": notif_for(mu, "g:" + gid),
                            "box": box_of(mu, "g:" + gid),
                            "last": last["text"] if last else "",
                            "last_from": users[last["from"]]["username"] if last else "",
                            "_k": last["id"] if last else 0})
            out.sort(key=lambda x: (x["_k"], x["id"]), reverse=True)
            for o in out:
                del o["_k"]
            return {"groups": out}

        if method == "GET" and path == "/groups/messages":
            gid, g = my_group(q.get("group", [""])[0])
            since = int(q.get("since", ["0"])[0])
            gconv = [m for m in db["gmessages"] if str(m["group"]) == gid]
            if gconv:
                rd = g.setdefault("read", {})
                if rd.get(me, 0) < gconv[-1]["id"]:
                    rd[me] = gconv[-1]["id"]
                    save()
            return {"messages": [
                msg_json(m) for m in gconv if m["id"] > since]}

        if method == "POST" and path == "/groups/send":
            gid, g = my_group(body.get("group"))
            if box_of(mu, "g:" + gid):
                raise Err(403, "Remove this group from Archives to send messages")
            text = str(body.get("text", "")).strip()[:1000]
            if not text:
                raise Err(400, "Empty message")
            db["gmessages"].append({"id": db["next_gmsg"], "group": int(gid), "from": me,
                                    "text": text, "ts": int(time.time())})
            db["next_gmsg"] += 1
            del db["gmessages"][:-10000]
            save()
            push([m for m in g["members"] if m != me and not quiet(users[m], "g:" + gid)],
                 {"type": "group", "title": g["name"], "body": mu["username"] + ": " + text,
                  "group_id": gid, "group_name": g["name"]})
            return {"ok": True}

        if method == "POST" and path == "/groups/invite":
            gid, g = my_group(body.get("group"))
            added = []
            for m in body.get("members", []):
                k = str(m).strip().lower()
                if k not in mu["friends"]:
                    raise Err(400, str(m) + " isn't your friend")
                if k not in g["members"] and k not in added:
                    added.append(k)
            if not added:
                raise Err(400, "Nobody new to invite")
            g["members"].extend(added)
            for k in added:
                add_note(k, {"type": "group_added", "group_id": int(gid), "group_name": g["name"], "by": mu["username"]})
            save()
            push(added, {"type": "group_added", "title": g["name"],
                         "body": mu["username"] + " added you to the group",
                         "group_id": gid, "group_name": g["name"]})
            return {"added": len(added)}

        if method == "POST" and path == "/groups/leave":
            gid, g = my_group(body.get("group"))
            g["members"].remove(me)
            g.get("read", {}).pop(me, None)
            mu["muted"] = [x for x in mu.get("muted", []) if x != "g:" + gid]
            mu.get("notif", {}).pop("g:" + gid, None)
            mu["archived"] = [x for x in mu.get("archived", []) if x != "g:" + gid]
            if not g["members"]:
                del db["groups"][gid]
                db["gmessages"] = [m for m in db["gmessages"] if str(m["group"]) != gid]
            save()
            return {"ok": True}

        raise Err(404, "Not found")

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    def heartbeat():
        while True:
            time.sleep(300)
            with lock:
                now()
                prune_media()
                save()
    threading.Thread(target=heartbeat, daemon=True).start()
    threading.Thread(target=call_reaper, daemon=True).start()
    print("Email:", "ON" if MAIL else "OFF (reset codes will be printed here instead)")
    print("Push notifications:", "ON" if SA else "OFF (add service-account.json to turn them on)")
    print(f"Chat server running on port {PORT}")
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()

# One command to start everything in Termux:  python run.py
# Starts the chat server + a Cloudflare tunnel, then publishes the tunnel's
# address to your GitHub gist so the app finds it by itself.
import json, os, re, signal, subprocess, sys, time, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = os.environ.get("PORT", "8080")
URL_RE = re.compile(r"https://[a-z0-9-]+\.trycloudflare\.com")


def load_config():
    try:
        with open(os.path.join(HERE, "config.json")) as f:
            return json.load(f)
    except Exception:
        return {}


def publish(url, cfg):
    gist, token = cfg.get("gist_id"), cfg.get("token")
    if not gist or not token:
        print("(No config.json found - the app won't find this link by itself)")
        return
    req = urllib.request.Request(
        "https://api.github.com/gists/" + gist, method="PATCH",
        data=json.dumps({"files": {"server.txt": {"content": url}}}).encode(),
        headers={"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json",
                 "User-Agent": "wifi-chat", "Content-Type": "application/json"})
    try:
        urllib.request.urlopen(req, timeout=15)
        print("Published the new address to GitHub")
    except Exception as e:
        print("Could not publish the address:", e)


def main():
    signal.signal(signal.SIGTERM, lambda *a: sys.exit(0))
    cfg = load_config()
    try:
        subprocess.run(["termux-wake-lock"], check=False)
    except FileNotFoundError:
        pass
    server = subprocess.Popen([sys.executable, os.path.join(HERE, "server.py")],
                              env={**os.environ, "PORT": PORT})
    tunnel = None
    try:
        while True:
            try:
                tunnel = subprocess.Popen(
                    ["cloudflared", "tunnel", "--url", "http://localhost:" + PORT],
                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            except FileNotFoundError:
                print("cloudflared is missing. Run:  pkg install cloudflared")
                return
            published = False
            for line in tunnel.stdout:
                m = URL_RE.search(line)
                if m and not published:
                    published = True
                    print("Your server link:", m.group(0))
                    publish(m.group(0), cfg)
            tunnel.wait()
            print("Tunnel stopped, restarting in 5 seconds...")
            time.sleep(5)
    except KeyboardInterrupt:
        pass
    finally:
        if tunnel and tunnel.poll() is None:
            tunnel.terminate()
        server.terminate()


if __name__ == "__main__":
    main()

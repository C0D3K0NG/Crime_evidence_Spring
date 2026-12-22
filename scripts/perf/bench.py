"""Measures BlockEvidence through its public REST API. Standard library only. See README.md.

  python scripts/perf/bench.py latency|writes|reads --out result.json     (PERF_DIR must be set)

latency: one user, one request at a time. writes/reads: N clients, each sending its next request as soon as the previous
one is answered (closed loop). Every response is checked; anything but the expected status is counted as an error and is
never included in a timing.
"""
import argparse, http.client, json, os, statistics as st, subprocess, threading, time, uuid

HOST, PORT = "127.0.0.1", 18080
PASSWORD = dict(l.strip().split("=", 1) for l in open(os.environ["PERF_DIR"] + "/secrets.env"))["BLOCKEVIDENCE_DEV_SEED_PASSWORD"]


class Client:
    """One keep-alive connection, like one browser tab."""
    def __init__(self, token=None):
        self.c, self.token = http.client.HTTPConnection(HOST, PORT, timeout=120), token

    def call(self, method, path, body=None, ctype="application/json", expect=200):
        if isinstance(body, dict):
            body = json.dumps(body)
        h = {"Content-Type": ctype} if body is not None else {}
        if self.token:
            h["Authorization"] = "Bearer " + self.token
        t = time.perf_counter()
        self.c.request(method, path, body, h)
        r = self.c.getresponse()
        data = r.read()                                  # the timing includes receiving the whole body
        ms = (time.perf_counter() - t) * 1000
        if r.status != expect:
            raise RuntimeError(f"{method} {path} -> {r.status} {data[:200]!r}")
        return ms, data

    def register(self, case, content=None):
        b = uuid.uuid4().hex
        meta = {"caseId": case, "type": "DIGITAL" if content else "PHYSICAL", "description": "performance test " + b}
        parts = [f'--{b}\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n{json.dumps(meta)}\r\n'.encode()]
        if content:
            parts += [f'--{b}\r\nContent-Disposition: form-data; name="file"; filename="e.pdf"\r\nContent-Type: application/pdf\r\n\r\n'.encode(), content, b"\r\n"]
        body = b"".join(parts + [f"--{b}--\r\n".encode()])
        ms, d = self.call("POST", "/api/evidence", body, "multipart/form-data; boundary=" + b, 201)
        return ms, json.loads(d)["evidenceId"]


def login(role):
    d = json.loads(Client().call("POST", "/api/auth/login", {"email": role + "@blockevidence.local", "password": PASSWORD})[1])
    return d["accessToken"]


def height():
    out = subprocess.run(["docker", "exec", "beperf-cli", "bash", "-c",
        "O=/work/organizations/peerOrganizations/org1.example.com; CORE_PEER_TLS_ENABLED=true CORE_PEER_LOCALMSPID=Org1MSP "
        "CORE_PEER_ADDRESS=peer0.org1.example.com:7051 CORE_PEER_TLS_ROOTCERT_FILE=$O/peers/peer0.org1.example.com/tls/ca.crt "
        "CORE_PEER_MSPCONFIGPATH=$O/users/Admin@org1.example.com/msp peer channel getinfo -c crimechannel 2>/dev/null"],
        capture_output=True, text=True, check=True).stdout
    return json.loads(out[out.index("{"):])["height"]


def summary(v):
    v = sorted(v)
    return {"n": len(v), "min": round(v[0], 1), "median": round(st.median(v), 1),
            "p95": round(v[max(0, -(-95 * len(v) // 100) - 1)], 1), "max": round(v[-1], 1)}


def load(clients, seconds, token, fn):
    """Runs fn on `clients` threads for `seconds`; requests in flight at the end are finished and counted."""
    times, errors, lock, gate = [], [], threading.Lock(), threading.Barrier(clients + 1)

    def work():
        c, mine, bad = Client(token), [], []
        gate.wait()
        while time.perf_counter() < end[0]:
            try:
                mine.append(fn(c))
            except Exception as e:
                bad.append(str(e)[:200]); c = Client(token)
        with lock:
            times.extend(mine); errors.extend(bad)
    end = [float("inf")]
    ts = [threading.Thread(target=work) for _ in range(clients)]
    [t.start() for t in ts]
    start = time.perf_counter(); end[0] = start + seconds
    gate.wait()
    [t.join() for t in ts]
    took = time.perf_counter() - start
    return {"clients": clients, "seconds": round(took, 1), "per_second": round(len(times) / took, 1),
            "errors": len(errors), "first_error": errors[0] if errors else None, "ms": summary(times) if times else None}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("mode", choices=["latency", "writes", "reads"])
    p.add_argument("--out", required=True)
    p.add_argument("--n", type=int, default=15, help="samples per write in latency mode (reads take 4x)")
    p.add_argument("--clients", type=int, nargs="+", default=[1, 10, 25, 50])
    p.add_argument("--seconds", type=float, default=12)
    a = p.parse_args()
    col, ana, adm = login("collector"), login("forensic-analyst"), login("admin")
    me = lambda t: json.loads(Client(t).call("GET", "/api/auth/me")[1])["id"]
    case = "PERF-" + uuid.uuid4().hex[:8]
    cid = json.loads(Client(adm).call("POST", "/api/cases", {"caseNumber": case, "title": "Performance test", "leadOfficerId": me(col)}, expect=201)[1])["id"]
    Client(adm).call("POST", f"/api/cases/{cid}/members", {"userId": me(ana), "caseRole": "FORENSIC_ANALYST"})
    c, an, out = Client(col), Client(ana), {"mode": a.mode, "case": case}
    # Warm-up, not recorded: first calls pay for JIT compilation and opening the per-user gateway connections.
    load(10, 6, col, lambda k: k.register(case)[0])
    warm = c.register(case, os.urandom(1 << 20))[1]
    load(4, 3, col, lambda k: k.call("GET", f"/api/evidence/{warm}/verify")[0])

    if a.mode == "latency":
        r, MB = {}, 1 << 20
        w = lambda name, fn, n=a.n: r.__setitem__(name, summary([fn(i) for i in range(n)]))
        ids = {}
        def reg(key, size):
            def f(i):
                ms, e = c.register(case, os.urandom(size) if size else None)
                ids.setdefault(key, []).append(e); return ms
            return f
        w("Register (no file)", reg("p", 0)); w("Register (1 MB file)", reg("1", MB)); w("Register (10 MB file)", reg("10", 10 * MB))
        to = me(ana); P = ids["p"]
        w("Start transfer", lambda i: c.call("POST", f"/api/evidence/{P[i]}/transfers", {"expectedVersion": 1, "toUserId": to, "reason": "performance test"})[0])
        w("Accept transfer", lambda i: an.call("POST", f"/api/evidence/{P[i]}/transfers/accept", {"expectedVersion": 2})[0])
        w("Change status", lambda i: an.call("POST", f"/api/evidence/{P[i]}/status", {"expectedVersion": 3, "status": "PROCESSING", "reason": "performance test"})[0])
        g = lambda name, key, tail: w(name, lambda i: c.call("GET", f"/api/evidence/{ids[key][i % len(ids[key])]}{tail}")[0], 4 * a.n)
        g("View evidence", "1", ""); g("Ledger history (4 versions)", "p", "/history")
        g("Verify (1 MB file)", "1", "/verify"); g("Verify (10 MB file)", "10", "/verify")
        g("Download (1 MB file)", "1", "/file"); g("Download (10 MB file)", "10", "/file"); g("Custody report PDF", "p", "/report")
        w("Search", lambda i: c.call("GET", "/api/evidence/search?caseId=" + case)[0], 4 * a.n)
        # A timing for a wrong answer is worthless, so prove the operations really happened.
        v = json.loads(c.call("GET", f"/api/evidence/{ids['10'][0]}/verify")[1])
        h = json.loads(c.call("GET", f"/api/evidence/{P[-1]}/history")[1])
        out["check"] = {"verify": v, "history_actions": [x.get("action") or x.get("lastAction") for x in h]}
        out["latency_ms"] = r
    else:
        out["load"] = []
        for n in a.clients:
            if a.mode == "writes":
                b0 = height(); x = load(n, a.seconds, col, lambda k: k.register(case)[0]); b1 = height()
                x["blocks"] = b1 - b0; x["tx_per_block"] = round(x["ms"]["n"] / max(1, b1 - b0), 1)
                out["load"].append(x)
            else:
                for name, tail in (("View evidence", ""), ("Verify (1 MB file)", "/verify")):
                    out["load"].append({"op": name, **load(n, a.seconds, col, lambda k: k.call("GET", f"/api/evidence/{warm}{tail}")[0])})
    json.dump(out, open(a.out, "w"), indent=1)
    print(json.dumps(out, indent=1))


main()

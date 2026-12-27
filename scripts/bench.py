"""폰 화면을 보고 조작하는 모델의 자리에서 앱을 몰아 본다. 디버그 빌드 전용.

  python scripts/bench.py -s <기기> start            세션을 연다
  python scripts/bench.py -s <기기> look out.png      모델이 받는 화면을 그대로 꺼낸다
  python scripts/bench.py -s <기기> do '[{"type":"computer.move","x":{"absolute":100},"y":{"absolute":200}},{"type":"computer.click","button":"left"}]'
  python scripts/bench.py -s <기기> stop
"""
import argparse, base64, json, re, socket, subprocess, sys, time


class Bench:
    def __init__(self, serial, package="inc.fun.joyride.debug"):
        self.adb = ["adb", "-s", serial]
        self.package = package
        self.stamp = None

    def sh(self, command, timeout=60):
        return subprocess.run(self.adb + ["shell", command], capture_output=True, timeout=timeout).stdout.decode("utf-8", "replace").replace("\r", "")

    link = None

    def fast(self, method, body, timeout):
        """앱 안의 소켓으로 부른다. content 명령은 부를 때마다 프로세스를 새로 띄워 1초쯤 걸린다."""
        for fresh in (False, True):
            try:
                if self.link is None:
                    port = subprocess.run(self.adb + ["forward", "tcp:0", f"localabstract:{self.package}.bench"], capture_output=True).stdout.decode().strip()
                    self.link = socket.create_connection(("127.0.0.1", int(port)), 5); self.lines = self.link.makefile("rb")
                self.link.settimeout(timeout); self.link.sendall((json.dumps({"m": method, "a": body or {}}) + "\n").encode())
                line = self.lines.readline()
                if line: return json.loads(line)
            except (OSError, ValueError): pass
            self.link = None
            if method not in ("state", "stats"): break   # 두 번 보내면 안 되는 것이 있다

    def call(self, method, body=None, timeout=60):
        got = self.fast(method, body, timeout) if self.link or method in ("state", "arm") else None
        if got is None:
            arg = " --arg " + base64.b64encode(json.dumps(body).encode()).decode() if body is not None else ""
            out = self.sh(f"content call --uri content://{self.package}.bench --method {method}{arg}", timeout)
            found = re.search(r"r=([A-Za-z0-9+/=]+)", out)
            if not found: raise RuntimeError(out.strip()[-400:] or "대답 없음")
            got = json.loads(base64.b64decode(found[1]))
        if "error" in got: raise RuntimeError(got["error"])
        return got

    def allow(self):
        service = f"{self.package}/inc.fun.joyride.skydive.SkydiveWindows"
        self.sh(f"appops set {self.package} PROJECT_MEDIA allow; pm grant {self.package} android.permission.RECORD_AUDIO; "
                f"pm grant {self.package} android.permission.POST_NOTIFICATIONS 2>/dev/null; "
                f"settings put secure enabled_accessibility_services {service}; settings put secure accessibility_enabled 1")

    part = 0  # 가상 기기는 화면을 CPU로 압축한다. 2나 4면 가로세로를 그만큼 줄여 압축해, 압축기가 있는 폰에 가깝게 잰다.
    hold = 0  # 그림마다 이만큼(ms) 붙든다. 화면이 바뀐 것을 앱이 한참 뒤에야 보는, 몹시 바쁜 폰 흉내다.

    def start(self, measure=False, wait=25, level="1f", kbps=0, most=0):
        self.allow()
        for _ in range(20):
            if self.call("arm", {"measure": measure, "level": level, "kbps": kbps, "most": most, "part": self.part, "hold": self.hold})["controls"]: break
            time.sleep(0.5)
        else: raise RuntimeError("접근성 서비스가 붙지 않음")
        self.sh(f"am start -W -n {self.package}/inc.fun.joyride.skydive.BenchStart")
        end = time.time() + wait
        while time.time() < end:
            state = self.call("state")
            if state.get("frames") and (measure or state.get("stamp")): return state
            time.sleep(0.3)
        raise RuntimeError(f"화면이 오지 않음: {state}")

    def settle(self, quiet=500, limit=5):
        """화면이 멈출 때까지 기다린다."""
        end = time.time() + limit
        while time.time() < end:
            state = self.call("state")
            if state["quiet_ms"] >= quiet: break
            time.sleep(0.1)
        return state

    def look(self, path=None):
        state = self.settle()
        self.stamp = state["stamp"]
        if path:
            data = subprocess.run(self.adb + ["exec-out", "content", "read", "--uri", f"content://{self.package}.bench/picture"], capture_output=True, timeout=60).stdout
            open(path, "wb").write(data)
        return state

    def do(self, commands, stamp=None, split=False, timeout=15000):
        body = {"commands": commands, "split": split, "timeout": timeout}
        if stamp or self.stamp: body["stamp"] = stamp or self.stamp
        return self.call("send", body, timeout / 1000 + 30)

    def script(self, steps, **more):
        """날것의 이벤트를 정해진 간격으로 보낸다. steps: [{"send": {...}}, {"wait": 60}]"""
        return self.call("script", {"steps": steps, **more}, 60)

    def burst(self, ms=3000):
        """ms 동안 받은 화면을 모두 기기에 저장한다. 경로와 시각을 돌려준다."""
        return self.call("burst", {"ms": ms}, ms / 1000 + 120)

    def stop(self): return self.call("stop")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    ask = argparse.ArgumentParser()
    ask.add_argument("-s", required=True); ask.add_argument("-p", default="inc.fun.joyride.debug")
    ask.add_argument("--stamp", type=int); ask.add_argument("--split", action="store_true"); ask.add_argument("--measure", action="store_true")
    ask.add_argument("--level", default="1f"); ask.add_argument("--kbps", type=int, default=0); ask.add_argument("--part", type=int, default=0)
    ask.add_argument("what", choices=["start", "look", "do", "stop", "state", "stats"]); ask.add_argument("arg", nargs="?")
    got = ask.parse_args(); bench = Bench(got.s, got.p)
    out = (bench.start(got.measure, level=got.level, kbps=got.kbps) if got.what == "start" else bench.look(got.arg) if got.what == "look"
           else bench.do(json.loads(got.arg), got.stamp, got.split) if got.what == "do" else bench.call(got.what))
    print(json.dumps(out, ensure_ascii=False, indent=1))

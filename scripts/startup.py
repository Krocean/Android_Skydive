"""화면 공유에 동의한 뒤 첫 화면이 갈 때까지 걸리는 시간. 디버그 빌드 전용.

  python scripts/startup.py -s <기기> -n 8 --allow 845,1637     동의 단추의 자리

동의 창이 떠 있는 동안 연결을 준비해 두는 것과 그러지 않는 것을 번갈아 잰다. 앱은 매번 새로 켠다.
가짜 상대와 잇기 때문에 인터넷과 서버에서 걸리는 시간은 들어 있지 않다.
"""
import argparse, json, re, statistics, sys, time
from bench import Bench

sys.stdout.reconfigure(encoding="utf-8")
ask = argparse.ArgumentParser()
ask.add_argument("-s", required=True); ask.add_argument("-n", type=int, default=8)
ask.add_argument("--allow", default="845,1637"); ask.add_argument("--read", type=float, default=2.5, help="동의 창을 읽는 시간(초)")
got = ask.parse_args()
ms = {"cold": [], "ready": []}
for turn in range(got.n * 2):
    kind = ("cold", "ready")[turn % 2]
    bench = Bench(got.s)
    bench.sh(f"am force-stop {bench.package}"); bench.allow()
    for _ in range(40):
        if bench.call("arm", {})["controls"]: break
        time.sleep(0.5)
    bench.sh(f"appops set {bench.package} PROJECT_MEDIA default; logcat -c")
    time.sleep(1.5)
    bench.sh(f"am start -W -n {bench.package}/inc.fun.joyride.skydive.BenchStart --ez cold {'true' if kind == 'cold' else 'false'}")
    time.sleep(got.read)
    bench.sh("input tap " + got.allow.replace(",", " "))
    for _ in range(40):
        line = re.search(r"After agreeing: (.*)", bench.sh("logcat -d -s Joyride:I"))
        if line: break
        time.sleep(0.4)
    if not line: print(kind, "화면이 오지 않음"); bench.call("stop"); continue
    steps = {k: int(v) for k, v in re.findall(r"(\w+) (-?\d+)", line[1])}
    ms[kind].append(steps); print(kind, json.dumps(steps), flush=True)
    bench.call("stop"); time.sleep(1)
for kind, all in ms.items():
    print(kind, {k: statistics.median(s[k] for s in all if k in s) for k in (all[0] if all else {})}, "n =", len(all))

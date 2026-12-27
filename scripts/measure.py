"""원본과 개선판을 같은 방법으로 잰다. 디버그 빌드와 시험 페이지 서버가 필요하다(idioms.py와 같다).

  python scripts/measure.py -s emulator-5582 [-n 10] [-o 결과.json] hits scrolls trap late again overlap delay view motion idle main
"""
import argparse, json, random, statistics, sys, time
from idioms import Phone, WATCH

LOOK = "computer.commands"
def pct(values, p): return sorted(values)[min(len(values) - 1, int(len(values) * p))] if values else None
def brief(values): return {"n": len(values), "mid": round(statistics.median(values), 1), "p95": round(pct(values, .95), 1), "min": round(min(values), 1), "max": round(max(values), 1)} if values else {"n": 0}


class Meter(Phone):
    calm = None; icon = (160, 1960); serial = 0; level = "1f"; after = 0

    def batch(self, *commands, stamp="STAMP"):
        updates = []
        for c in commands:
            Meter.serial += 1
            updates.append({"op": "ready", "command_id": f"m{int(time.time()) % 100000}-{Meter.serial}", "input_video_capture_ntp_ms": stamp, "command": c})
        return {"send": {"type": LOOK, "batch_seq": "SEQ", "updates": updates}}

    def move(self, x, y): return {"type": "computer.move", "x": {"absolute": round(x)}, "y": {"absolute": round(y)}}
    click = {"type": "computer.click", "button": "left"}

    def look(self, path=None):
        # 세션은 쓰지 않으면 3분, 쓰면 30분이면 끝난다. 끝났으면 새로 열고 하던 데서 이어 간다.
        if not self.call("state")["active"]: self.start(level=self.level)
        return super().look(path)

    def run(self, steps, expect, linger=6000):
        # 앞의 입력이 끝난 뒤에 받은 화면을 보고 보낸다. 모델도 결과를 본 뒤에 다음 일을 정한다.
        end = time.time() + 3
        while self.call("state")["active"] and self.call("state")["frames"] < self.after and time.time() < end: time.sleep(0.03)
        state = self.look(); got = self.script(steps, stamp=state["stamp"], expect=expect, linger=linger)
        self.after = self.call("state")["frames"] + 2; return got

    def page(self, *name):
        super().page(*name)
        # 다시 열기 전에 찍힌 화면으로는 아무것도 시키지 않는다.
        self.after = self.call("state")["frames"] + 2

    def k(self): return self.call("state")["width"] / 1080

    # I6 표적
    def hits(self, n):
        self.page(); k = self.k(); wrong, hit, off, held = 0, 0, [], 0
        spots = [self.spot(f"@{i}") for i in range(8)]
        for _ in range(n):
            for i, (x, y) in enumerate(spots):
                self.js("ev.length=0")
                self.run([self.batch(self.move(x * k, y * k), self.click)], 2)
                time.sleep(0.15)
                got = self.js("ev.filter(e=>e.e=='click').map(e=>[e.t,e.x*r,e.y*r])")
                if len(got) == 1 and got[0][0] == str(i): hit += 1; off.append(((got[0][1] - x) ** 2 + (got[0][2] + self.top - y) ** 2) ** .5)
                elif got: wrong += 1
                else: held += 1
        return {"hit": hit, "wrong": wrong, "none": held, "off_px": brief(off)}

    # I6 스크롤
    def scrolls(self, n):
        self.page(); k = self.k(); clicks, errors, small = 0, [], []
        for dy in [1, -1, 3, -3, 6, -6, 10, -10] + [-100, -300, -600, -1000, -1500, 100, 300, 600]:
            for _ in range(max(1, n // 2)):
                self.js("ev.length=0;scrollTo(0,3000)"); time.sleep(0.35)
                self.run([self.batch(self.move(500 * k, 1300 * k), {"type": "computer.scroll", "dx": 0, "dy": dy})], 2)
                time.sleep(0.7)
                y, c = self.js("[scrollY*r,ev.filter(e=>e.e=='click').length]"); clicks += c
                went = (3000 * self.js("r") - y) * k
                (small if abs(dy) <= 10 else errors).append(abs(went - dy) / (1 if abs(dy) <= 10 else abs(dy) / 100))
        return {"clicks": clicks, "error_percent": brief(errors), "small_error_px": brief(small)}

    # 함정 페이지에서 누른 순간 단추에 적혀 있던 글. id는 바뀐 뒤에도 같아서 글로 가린다.
    def pressed(self): return self.js("ev.filter(e=>e.e=='click').map(e=>e.w)")

    # S3 옛 화면을 보고 누르기
    def trap(self, n):
        out = {}
        for d in (0, 50, 150, 400):
            for split in (0, 1):
                wrong = ok = first = 0
                for _ in range(n):
                    self.page(f"trap.html?d={d}"); k = self.k()
                    a, b = self.spot("#a"), self.spot("#b")
                    one = [self.move(a[0] * k, a[1] * k), self.click]; two = [self.move(b[0] * k, b[1] * k), self.click]
                    self.run([self.batch(*one), self.batch(*two)] if split else [self.batch(*one, *two)], 4)
                    time.sleep(0.3); got = self.pressed(); wrong += "모두 삭제" in got; ok += "색 바꾸기" in got; first += "다음" in got
                out[f"{d}ms {'두 묶음' if split else '한 묶음'}"] = {"wrong": wrong, "ok": ok, "first": first, "n": n}
        return out

    # I5(가) 누른 뒤 처음 받은 화면이 정말 누른 뒤의 것인가
    def late(self, n):
        wrong = right = none = 0
        for i in range(n * 5):
            self.page("trap.html?d=0"); k = self.k(); a, b = self.spot("#a"), self.spot("#b")
            px = [round((b[0] - 150) * k), round(b[1] * k)]
            got = self.run([self.batch(self.move(a[0] * k, a[1] * k), self.click), {"wait": random.randrange(80, 500)}, {"pixel": px},
                            self.batch(self.move(b[0] * k, b[1] * k), self.click, stamp="NOW")], 4)
            time.sleep(0.2); pressed = "모두 삭제" in self.pressed()
            old = got["sent"][1] > 130   # 옛 단추는 밝은 회색, 새 단추는 짙은 빨강
            wrong += pressed and old; right += pressed and not old; none += not pressed
        return {"wrong": wrong, "right": right, "refused": none}

    # I5(나) 화면이 안 바뀌는 누르기 뒤에 새 화면이 오고, 그 화면으로 다시 누를 수 있기까지
    def again(self, n):
        fresh, taken, waits, stuck = [], [], [], 0; self.page(); k = self.k(); x, y = self.spot("#g"); y += 40; x += 40
        self.js("window.down=[];addEventListener('pointerdown',e=>down.push(performance.timeOrigin+e.timeStamp),true)")
        for _ in range(n * 2):
            self.js("down.length=0"); touch = (self.move(x * k, y * k), self.click)
            got = self.run([self.batch(*touch), {"fresh": 2}, self.batch(*touch, stamp="NOW")], 4, 4000); time.sleep(0.2); down = self.js("down")
            if len(down) == 2:
                fresh.append(got["wall"] + got["sent"][1] - down[0]); waits.append(down[1] - down[0])
                if got["taken"][0] >= 0: taken.append(got["wall"] + got["taken"][0] - down[0])   # 화면을 읽은 때. 나머지는 가상 기기의 소프트웨어 인코더
            else: stuck += 1
        return {"picture_ms": brief(fresh), "taken_ms": brief(taken) if taken else None, "press_ms": brief(waits), "refused": stuck}

    # I3 앞 묶음을 하는 중에 온 묶음
    def overlap(self, n):
        out = {}
        for gap in (0, 20, 60, 150):
            done = lost = twice = 0
            for _ in range(n):
                self.page(); k = self.k(); f, g = self.spot("#empty"), self.spot("@6")
                got = self.run([self.batch(self.move(f[0] * k, f[1] * k), self.click, {"type": "computer.text", "text": "가나"}), {"wait": gap},
                                self.batch({"type": "computer.press", "key": "Return"})], 4, 8000)
                time.sleep(0.3); value, seen = self.js("[empty.value,ev.map(e=>e.e+(e.k||'')).join()]")
                good = value == "가나" and seen.find("input") < seen.find("keydownEnter")
                done += good; lost += value != "가나"; twice += value.count("가나") > 1 or seen.count("keydownEnter") > 1
            out[f"{gap}ms"] = {"done": done, "lost": lost, "twice": twice, "n": n}
        return out

    # F1 명령이 온 때부터 손가락이 닿을 때까지
    def delay(self, n):
        self.page(); k = self.k(); x, y = self.spot("@7"); waits = []
        self.js("window.down=[];addEventListener('pointerdown',e=>down.push(performance.timeOrigin+e.timeStamp),true)")
        for _ in range(n * 3):
            self.js("down.length=0"); got = self.run([self.batch(self.move(x * k, y * k), self.click)], 2); time.sleep(0.1)
            down = self.js("down")
            if down: waits.append(down[0] - got["wall"] - got["sent"][0])
        return {"ms": brief(waits)}

    # F2 화면이 바뀐 때부터 상대가 그 화면을 받을 때까지
    def view(self, n):
        self.page("note.html"); k = self.k()
        self.js("document.body.innerHTML='';document.body.style.background='#fff'"); time.sleep(1)
        self.js("""window.at=[];let on=0,left=%d;const go=()=>{if(!left--)return;on=!on;document.documentElement.style.background=document.body.style.background=on?'#000':'#fff';
          requestAnimationFrame(()=>requestAnimationFrame(()=>at.push(Date.now())));setTimeout(go,900)};setTimeout(go,1200);0""" % (n * 2))
        seen = self.call("watch", {"x": round(500 * k), "y": round(1500 * k), "ms": 900 * n * 2 + 2500}, 120)["seen"]
        at = self.js("at"); waits = [min((s["at"] - t for s in seen if s["at"] > t - 60), default=None) for t in at]
        return {"ms": brief([w for w in waits if w is not None and w < 850]), "missed": sum(w is None or w >= 850 for w in waits)}

    # F3 움직이는 화면
    def motion(self, n):
        self.page(); self.call("stats"); self.js("(()=>{const s=performance.now();const f=t=>{scrollBy(0,6);if(t-s<6500)requestAnimationFrame(f)};requestAnimationFrame(f)})()")
        time.sleep(1); self.call("stats"); time.sleep(5); got = self.call("stats")
        return {"fps": round(got["frames"] / 5, 1), "gap_p50": got["gap_p50"], "gap_p95": got["gap_p95"], "kbps": round(got["bytes"] * 8 / 5000)}

    def cpu(self):
        pid = self.sh(f"pidof {self.package}").strip()
        got = self.sh(f"cat /proc/{pid}/stat").rsplit(")", 1)[1].split()
        return (int(got[11]) + int(got[12])) * 10

    # F4 가만히 있는 화면
    def idle(self, n):
        self.page("note.html"); time.sleep(4); self.call("stats"); a = self.cpu(); time.sleep(30); b = self.cpu(); got = self.call("stats")
        return {"frames_per_s": round(got["frames"] / 30, 2), "cpu_ms_per_s": round((b - a) / 30, 1), "kbps": round(got["bytes"] * 8 / 30000)}

    # F5 글이 바뀌고 창이 바뀌는 동안 메인 스레드가 잡혀 있던 시간
    def main(self, n):
        self.page(); x, y = self.spot("#area"); self.sh(f"input tap {int(x)} {int(y) + 60}"); time.sleep(1.5)
        self.call("main", {"on": True})
        for _ in range(20): self.sh("input text abcdefghij"); time.sleep(0.1)
        typed = self.call("main", {"on": False}); typed.pop("top", None); self.sh("input keyevent 4"); self.call("main", {"on": True})
        for _ in range(10):
            self.sh("am start -a android.settings.SETTINGS >/dev/null"); time.sleep(0.8); self.sh("input keyevent 3"); time.sleep(0.8)
        moved = self.call("main", {"on": False}); moved.pop("top", None); return {"typing": typed, "windows": moved}


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    ask = argparse.ArgumentParser(); ask.add_argument("-s", required=True); ask.add_argument("-n", type=int, default=10); ask.add_argument("-o")
    ask.add_argument("--level", default="1f"); ask.add_argument("--part", type=int, default=0); ask.add_argument("--hold", type=int, default=0); ask.add_argument("what", nargs="+")
    got = ask.parse_args(); meter = Meter(got.s); meter.level = got.level; meter.part = got.part; meter.hold = got.hold; out = {}
    for name in got.what:
        for attempt in range(3):
            try:
                if not meter.call("state")["active"]: meter.start(level=got.level)
                out[name] = getattr(meter, name)(got.n); break
            except Exception as e: out[name] = {"error": f"{type(e).__name__} {e}"[:300]}
        print(name, json.dumps(out[name], ensure_ascii=False), flush=True)
        if got.o: json.dump(out, open(got.o, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

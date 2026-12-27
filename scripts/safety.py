"""막아야 하는 것이 정말 막히는지 확인한다. 준비물은 measure.py와 같다.

  python scripts/safety.py -s <기기> refused allowed beside over limit

refused  서버의 안전 검사가 허락하지 않으면 통화가 끝나고, 그 뒤에 온 누르기는 하지 않는다
allowed  허락하면 이어 간다
beside   화면을 나누어 한 칸의 비밀번호 칸을 누른 뒤 다른 칸으로 옮겨 가도 화면을 보내지 않는다
over     비밀번호 칸 위에 작은 창이 떠도 화면을 보내지 않는다. 다른 앱과 같은 앱을 차례로 띄운다. 가상 기기는 먼저
         settings put global enable_freeform_support 1 을 하고 다시 켠다
limit    쓰고 있어도 10분이면 끝난다
"""
import argparse, json, sys, time
from measure import Meter

GRID = [[x, y] for x in range(60, 960, 140) for y in range(60, 2080, 130)]


class Safety(Meter):
    def state(self): return self.call("state")
    def tap(self, x, y): self.sh(f"input tap {int(x)} {int(y)}")
    def click_at(self, x, y): k = self.k(); return [self.move(x * k, y * k), self.click]

    def send(self, *commands, linger=9000):
        return [v["status"] for v in self.run([self.batch(*commands)], len(commands), linger)["results"]]

    def pictures(self, seconds):
        """그동안 새로 나간 그림. 연결을 지키려고 보내는 어두운 단색 그림은 따로 센다."""
        first = self.call("colours", {"at": GRID})["stamp"]; seen, shown, end = {first}, 0, time.time() + seconds
        while time.time() < end:
            got = self.call("colours", {"at": GRID})
            if got["stamp"] not in seen:
                seen.add(got["stamp"]); light = [p[0] for p in got["yuv"]]
                shown += max(light) - min(light) > 6 or max(light) > 50
            time.sleep(0.03)
        return {"screen": shown, "blank": len(seen) - 1 - shown}

    def check(self, outcome):
        self.page(); x, y = self.spot("@7"); self.js("window.down=0;addEventListener('pointerdown',()=>down++,true)")
        press = lambda: self.batch(*self.click_at(x, y)); note = lambda kind, **more: {"send": {"type": f"computer.safety.{kind}", "check_id": "c1", **more}}
        try: self.run([press(), {"wait": 900}, note("started"), {"wait": 400}, note("finished", outcome=outcome), {"wait": 600}, press()], 4, 6000)
        except RuntimeError: pass  # 끝난 통화는 대답하지 않는다
        time.sleep(1); return {"pressed": self.js("down"), "active": bool(self.state().get("active"))}

    def refused(self):
        got = self.check("blocked"); return {**got, "ok": got == {"pressed": 1, "active": False}}

    def allowed(self):
        got = self.check("allowed"); return {**got, "ok": got == {"pressed": 2, "active": True}}

    def beside(self):
        self.page("pass.html"); time.sleep(1); x, y = self.spot("#pw"); _, top = self.spot("h3")
        self.send({"type": "computer.hotkey", "name": "spotlight"}, {"type": "computer.text", "text": "Chrome + 시계"},
                  {"type": "computer.press", "key": "Return"}, linger=40000); time.sleep(2)
        out = {"before": self.pictures(4)}
        self.send(*self.click_at(x, y)); time.sleep(1.5); out["in_field"] = self.pictures(5)
        self.tap(300, 1500); time.sleep(0.3); out["beside"] = self.pictures(20)
        out["presses"] = self.send(*self.click_at(540, 1500))
        self.tap(1000, top); time.sleep(1.5); self.tap(300, 1500); time.sleep(1.5); out["after"] = self.pictures(4)
        self.sh("input keyevent 3")
        out["ok"] = bool(out["before"]["screen"] and out["after"]["screen"]) and not out["in_field"]["screen"] + out["beside"]["screen"] and "succeeded" not in out["presses"]
        return out

    def over(self):
        self.page("pass.html"); time.sleep(1); x, y = self.spot("#pw"); _, top = self.spot("h3")
        small = lambda what: any(self.sh(f"am start --windowingMode 5 {what} >/dev/null; sleep 2; dumpsys activity activities | grep -c 'mode=freeform'").strip() not in ("", "0") for _ in range(3))
        clock = "-a android.intent.action.SHOW_ALARMS"; close = "am force-stop com.google.android.deskclock"
        self.send(*self.click_at(x, y)); time.sleep(1)
        if not small(clock): return {"ok": None, "why": "작은 창을 띄우지 못함"}
        out = {"other_app": self.pictures(12)}
        self.sh(close); time.sleep(1); self.tap(1000, top); time.sleep(1.5); small(clock); out["after"] = self.pictures(4); self.sh(close); time.sleep(1)
        self.send(*self.click_at(x, y)); time.sleep(1)
        # 0x18080000: 새 작업, 따로 여는 문서
        out["same_app"] = self.pictures(12) if small("-n com.android.chrome/com.google.android.apps.chrome.Main -a android.intent.action.VIEW -d http://localhost:8099/note.html -f 0x18080000") else None
        self.sh("am force-stop com.android.chrome; input keyevent 3; sleep 1; am start -n com.android.chrome/com.google.android.apps.chrome.Main >/dev/null"); time.sleep(4)
        out["ok"] = None if out["same_app"] is None else not out["other_app"]["screen"] + out["same_app"]["screen"] and bool(out["after"]["screen"]); return out

    def limit(self):
        self.stop(); self.start(); began = time.time()
        while time.time() - began < 660:
            state = self.state()
            if not state.get("active"): break
            try: self.send(self.move(300 + int(time.time()) % 200, 900), linger=3000)  # 쉬는 것으로 보지 않게
            except RuntimeError: pass
            time.sleep(10)
        took = round(time.time() - began); return {"seconds": took, "ok": 590 <= took <= 615}


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    ask = argparse.ArgumentParser(); ask.add_argument("-s", required=True); ask.add_argument("what", nargs="+", choices=["refused", "allowed", "beside", "over", "limit"])
    got = ask.parse_args(); phone = Safety(got.s); bad = 0
    for name in got.what:
        if not phone.state().get("active"): phone.start(); time.sleep(1)
        result = getattr(phone, name)(); bad += result["ok"] is False
        print(name, json.dumps(result, ensure_ascii=False), flush=True)
    if phone.state().get("active"): phone.stop()
    sys.exit(bad)

"""맥에서 통하는 명령 묶음이 폰에서 뜻대로 되는지 센다. 앱의 보고가 아니라 화면에 실제로 일어난 일로 채점한다.

  python scripts/idioms.py -s emulator-5582 [-f scripts/idioms.json] [-n 3] [-o 결과.json] [번호 …]

미리: 시험 페이지 서버(127.0.0.1:8099)와 adb reverse, 디버그 빌드.
"""
import argparse, json, re, subprocess, sys, time, urllib.request
import websocket
from bench import Bench

POINTS = {"A": 3, "B": 2, "C": 1}
WATCH = """window.ev=[];window.r=devicePixelRatio;window.near=(a,b,t)=>Math.abs(a-b)<=b*t;
window.clicks=()=>ev.filter(e=>e.e=='click').map(e=>e.t).join();
for(const n of ['click','dblclick','contextmenu','keydown','input'])addEventListener(n,e=>ev.push({e:n,t:e.target.id||(e.target.textContent||'').slice(0,20),w:(e.target.textContent||'').slice(0,20),k:e.key,x:e.clientX,y:e.clientY}),true)"""
WHERE = """(q=>{const e=q[0]=='@'?document.querySelectorAll('.g button')[+q.slice(1)]:document.querySelector(q);const b=e.getBoundingClientRect(),v=visualViewport;
return [(b.x+b.width/2-v.offsetLeft)*devicePixelRatio,(b.y+Math.min(b.height,q=='#l'?400:b.height)/2-v.offsetTop)*devicePixelRatio]})"""


class Phone(Bench):
    port = 9223

    def __init__(self, *a):
        super().__init__(*a)
        subprocess.run(self.adb + ["forward", f"tcp:{self.port}", "localabstract:chrome_devtools_remote"], capture_output=True)
        self.top = None

    def tab(self):
        for t in json.load(urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/list", timeout=5)):
            if t["type"] == "page" and "webSocketDebuggerUrl" in t: return t
        raise RuntimeError("크롬 탭이 없음")

    def prune(self):
        tabs = [t for t in json.load(urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/list", timeout=5)) if t["type"] == "page"]
        for t in tabs[1:]: urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/close/{t['id']}", timeout=5).read()

    def js(self, code):
        ws = websocket.create_connection(self.tab()["webSocketDebuggerUrl"], timeout=10, suppress_origin=True)
        try:
            ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": code, "returnByValue": True, "awaitPromise": True}}))
            while True:
                got = json.loads(ws.recv())
                if got.get("id") == 1: break
        finally: ws.close()
        if "exceptionDetails" in got["result"]: raise RuntimeError(str(got["result"]["exceptionDetails"])[:300])
        return got["result"]["result"].get("value")

    def front(self, app):
        """그 앱이 정말 앞에 올 때까지 기다린다. 늦게 뜨면 앱은 사용자가 화면을 옮긴 것으로 본다."""
        for _ in range(40):
            if app in self.sh("dumpsys window | grep mCurrentFocus | grep -v null"): break
            time.sleep(0.2)
        time.sleep(0.6)

    def page(self, name="play.html"):
        """새로 연 페이지를 앞에 두고 자판을 내린다."""
        url = f"http://localhost:8099/{name}"
        # 이미 앞에 있는 탭을 다시 쓴다. 새로 열 때마다 탭이 쌓이면 뒤로 갈수록 느려진다.
        try: here = self.js("document.visibilityState=='visible'") and "chrome" in self.sh("dumpsys window | grep mCurrentFocus | grep -v null")
        except Exception: here = False
        if here: self.js(f"location.href={json.dumps(url)}")
        else: self.sh(f"am start -a android.intent.action.VIEW -d '{url}' -n com.android.chrome/com.google.android.apps.chrome.Main >/dev/null")
        for _ in range(40):
            try:
                if name in self.tab()["url"] and self.js("document.readyState=='complete'&&document.visibilityState=='visible'"): break
            except Exception: pass
            time.sleep(0.25)
        self.prune()
        self.js("location.reload()"); time.sleep(0.6)
        for _ in range(40):
            try:
                if self.js("document.readyState=='complete'&&scrollY==0"): break
            except Exception: pass
            time.sleep(0.2)
        self.front("chrome"); time.sleep(0.4)  # 가상 기기는 다 불러온 뒤에도 한참 뒤에 그린다
        self.js(WATCH)
        if self.top is None:
            self.sh("input tap 540 2100"); time.sleep(0.4)
            y = self.js("ev.find(e=>e.e=='click').y*devicePixelRatio")
            self.top = 2100 - y
            self.js("ev.length=0")

    def spot(self, name):
        if name == "icon": return self.icon
        x, y = self.js(WHERE + f"({json.dumps(name)})")
        return x, y + self.top

    def focus(self):
        # 화면 공유가 만든 가상 화면에는 초점 창이 없어 null로 나온다.
        out = self.sh("dumpsys window | grep mCurrentFocus | grep -v null | head -1; dumpsys activity activities | grep -m1 topResumedActivity; dumpsys input_method | grep -m1 mInputShown; dumpsys window windows | grep -m1 'Joyride app search'")
        return out


def wire(step, phone, scale, last):
    word, _, rest = step.partition(" ")
    if word == "move":
        if rest.startswith("~"):
            dx, dy = map(int, rest[1:].split(",")); x, y = last[0] + dx, last[1] + dy
        elif re.match(r"\d+,\d+$", rest): x, y = map(int, rest.split(","))
        else: x, y = (int(v * scale) for v in phone.spot(rest))
        last[:] = [x, y]
        return {"type": "computer.move", "x": {"absolute": x}, "y": {"absolute": y}}
    if word in ("click", "double_click", "drag"): return {"type": f"computer.{word}", "button": rest or "left"}
    if word == "scroll":
        dx, dy = (float(v) if "." in v else int(v) for v in rest.split(","))
        return {"type": "computer.scroll", "dx": dx, "dy": dy}
    if word in ("sleep", "wait"): return {"type": f"computer.{word}", "ms": int(rest)}
    if word == "text": return {"type": "computer.text", "text": rest.replace("\\n", "\n")}
    if word == "press": return {"type": "computer.press", "key": rest}
    if word == "char": return {"type": "computer.press", "character": rest}
    if word == "hotkey": return {"type": "computer.hotkey", "name": rest}
    if word in ("hold", "release"): return {"type": f"computer.{word}", **({"key": rest} if rest else {})}
    return {"type": f"computer.{word}"}


def once(phone, item, tag):
    if item["on"] == "home":
        # 모형은 홈 화면이 그려진 그림을 받은 뒤에 명령한다. 앞 앱의 그림으로 누르면 거절하는 게 맞다.
        left = phone.call("state")["window"]; phone.sh("input keyevent 3"); time.sleep(0.6); phone.front("launcher")
        for _ in range(60):
            now = phone.call("state")
            if now["window"] not in (left, -1) and now["quiet_ms"] < 150: break
            time.sleep(0.1)
        time.sleep(0.4)
    else:
        phone.page(item.get("page", "play.html"))
        if item.get("focus"):
            x, y = phone.spot(item["focus"])
            if item["focus"] == "#area": y += 60
            phone.sh(f"input tap {int(x) + (380 if item['focus'] != '#area' else 0)} {int(y)}"); time.sleep(1.3)
            for _ in range(20):
                if phone.js("document.activeElement!==document.body"): break
                time.sleep(0.1)
            if item["focus"] == "#area": phone.js("area.setSelectionRange(area.value.length,area.value.length)")
        phone.js("ev.length=0")
    before = phone.focus()
    state = phone.look()
    scale = state["width"] / 1080
    steps, last, n, batch = [], [0, 0], 0, []
    def flush():
        if batch: steps.append({"send": {"type": "computer.commands", "batch_seq": "SEQ", "updates": list(batch)}}); batch.clear()
    for step in item["do"]:
        if step.startswith("/"):
            flush(); steps.append({"wait": int(step[1:] or 0)}); continue
        batch.append({"op": "ready", "command_id": f"{tag}-{n}", "input_video_capture_ntp_ms": "STAMP", "command": wire(step, phone, scale, last)}); n += 1
    flush()
    got = phone.script(steps, stamp=state["stamp"], expect=n, linger=9000)["results"]
    time.sleep(0.9 if item["on"] != "home" else 1.5)
    phone.settle(400, 3)
    now, note = phone.focus(), ""
    if "js" in item:
        ok = bool(phone.js(f"window.k={scale};!!({item['js']})"))
        if not ok: note = json.dumps(phone.js("({y:scrollY*r*k,empty:window.empty?.value,full:window.full?.value,area:window.area?.value,ev:ev.slice(0,12).map(e=>e.e+':'+e.t+':'+(e.k||''))})"), ensure_ascii=False)
    elif "top" in item: ok = item["top"] in now.split("topResumedActivity")[-1]; note = now
    elif "field" in item: ok = ("mInputShown=true" in now and "mInputShown=true" not in before) or "app search" in now; note = now   # 앱을 찾는 칸이 열렸다
    elif "url" in item:
        ok = item["url"] in phone.tab()["url"]; note = phone.tab()["url"]
    elif "gone" in item:
        # 첫 화면에서 뒤로 가면 탭까지 닫힌다. 그것도 뒤로 간 것이다.
        try: note = phone.tab()["url"]
        except RuntimeError: note = "(탭이 닫힘)"
        ok = item["gone"] not in note or "chrome" not in now
    elif "away" in item: ok = now.split("\n")[0] != before.split("\n")[0]; note = now
    elif "popup" in item: ok = phone.popup(); note = now
    said = [x["status"] + (":" + x["code"] if x.get("code") else "") for x in got]
    honest = not ok and item.get("honest") and any(s.startswith("failed") for s in said)
    return {"ok": ok, "half": bool(honest), "said": said, "sent": n, "ms": max([x["at"] for x in got], default=0), "note": "" if ok else note[:300]}


def popup(phone):
    """길게 누르면 뜨는 메뉴. 화면 갈무리에서 바뀐 넓이로 본다(uiautomator는 접근성을 끊는다)."""
    from io import BytesIO
    from PIL import Image, ImageChops
    shot = Image.open(BytesIO(subprocess.run(phone.adb + ["exec-out", "screencap", "-p"], capture_output=True).stdout)).convert("L").resize((270, 585))
    diff = ImageChops.difference(shot, phone.calm).point(lambda v: 255 if v > 24 else 0)
    return sum(diff.histogram()[255:]) > 270 * 585 * 0.04


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ask = argparse.ArgumentParser(); ask.add_argument("-s", required=True); ask.add_argument("-f", default="scripts/idioms.json")
    ask.add_argument("-n", type=int, default=3); ask.add_argument("-o"); ask.add_argument("--level", default="1f"); ask.add_argument("only", nargs="*")
    got = ask.parse_args(); phone = Phone(got.s)
    items = [i for i in json.load(open(got.f, encoding="utf-8")) if not got.only or i["id"] in got.only]
    from io import BytesIO
    from PIL import Image
    phone.sh("input keyevent 3"); time.sleep(1.5)
    phone.calm = Image.open(BytesIO(subprocess.run(phone.adb + ["exec-out", "screencap", "-p"], capture_output=True).stdout)).convert("L").resize((270, 585))
    phone.icon = (160, 1960); phone.popup = lambda: popup(phone)
    out, total, score = [], 0, 0.0
    for item in items:
        runs = []
        for n in range(got.n):
            for attempt in range(2):
                try:
                    if not phone.call("state")["active"]: phone.start(level=got.level)
                    runs.append(once(phone, item, f"{item['id']}-{n}-{int(time.time()) % 100000}")); break
                except Exception as e:
                    if attempt: runs.append({"ok": False, "half": False, "said": [], "sent": 0, "ms": 0, "note": "오류 " + str(e)[:200]})
            if not runs[-1]["ok"] and not runs[-1]["half"] and n == 0 and got.n > 1: break
        full = POINTS[item["cls"]]; total += full
        gain = full if all(r["ok"] for r in runs) else full / 2 if all(r["ok"] or r["half"] for r in runs) else 0
        score += gain; out.append({**item, "points": gain, "runs": runs})
        print(item["id"], item["cls"], f"{gain:g}/{full}", " | ".join(" ".join(r["said"]) for r in runs[:1]), runs[-1]["note"][:230], flush=True)
    print(f"합계 {score:g}/{total} = {score / total * 100:.0f}%")
    if got.o: json.dump({"score": score, "total": total, "items": out}, open(got.o, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__": main()

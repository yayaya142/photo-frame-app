#!/usr/bin/env python3
"""Drives the release APK on an emulator the way a person would.

e2e.py app.apk outdir           the whole app
e2e.py old.apk outdir update    updating from an older published release with the button in the settings
e2e.py app.apk outdir kiosk k.apk beside the real Office Panel Kiosk, which opens and watches the photos
e2e.py app.apk outdir soak 150  the slideshow left alone for 150 minutes, a new photo every five seconds
"""
import io, os, re, shutil, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw

APK, OUT = sys.argv[1], sys.argv[2]
PKG = "io.github.yayaya142.photoframe"
SHOW, SETUP, SETTINGS = "SlideshowActivity", "SetupActivity", "SettingsActivity"
os.makedirs(OUT, exist_ok=True)
results = []
painted = True


def adb(*a, binary=False, check=False, timeout=90):
    r = subprocess.run(["adb", *a], capture_output=True, timeout=timeout)
    if check and r.returncode:
        raise RuntimeError((r.stdout + r.stderr).decode(errors="replace")[-500:])
    return r.stdout if binary else r.stdout.decode(errors="replace")


def sh(cmd, **k): return adb("shell", cmd, **k)
sh("wm size 1280x800"); sh("wm density 213")
API = int(sh("getprop ro.build.version.sdk"))
DENSITY = int(re.findall(r"\d+", sh("wm density"))[-1]) / 160


def ok(name, good, note=""):
    results.append((bool(good), name, note))
    print(("PASS " if good else "FAIL ") + name + (f" ({note})" if note else ""), flush=True)


def wait(cond, seconds=20, step=0.5):
    end = time.time() + seconds
    while time.time() < end:
        v = cond()
        if v: return v
        time.sleep(step)
    return cond()


def top():
    m = re.findall(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[=:].*?u0 (\S+)", sh("dumpsys activity activities"))
    return m[0] if m else ""


def on(screen, seconds=20): return wait(lambda: PKG in top() and screen in top(), seconds)


def grab(name=None):
    raw = adb("exec-out", "screencap", "-p", binary=True)
    if not raw: print("Android gave no picture of the screen, on top is", top(), flush=True)
    # Some Android versions give no picture at all of a protected window such as the kiosk's.
    img = Image.open(io.BytesIO(raw)).convert("RGB") if raw else Image.new("RGB", (1280, 800))
    if name: img.resize((img.width // 2, img.height // 2)).save(f"{OUT}/{name}.jpg", quality=85)
    return img


def has_photo(img=None):
    """The painted test photos are bright and colourful; waiting and empty screens are not."""
    img = (img or grab()).resize((64, 40))
    raw = img.tobytes(); px = [raw[i:i + 3] for i in range(0, len(raw), 3)]
    return sum(max(p) > 90 and max(p) - min(p) > 25 for p in px) > len(px) * 0.4


def nodes():
    for _ in range(4):
        sh("rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml")
        text = adb("exec-out", "cat", "/data/local/tmp/ui.xml")
        if text.startswith("<?xml"):
            return list(ET.fromstring(text).iter("node"))
        time.sleep(1)
    return []


def texts(): return [n.get("text") for n in nodes() if n.get("text")]


def tap_text(*labels, seconds=15, above=1.0):
    def find():
        ns = nodes()
        for label in labels:
            for n in ns:
                if n.get("text", "").lower() == label.lower():
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                    if (y1 + y2) / 2 > above * size()[1]: continue
                    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                    return True
        return False
    return wait(find, seconds, 1)


def launch():
    """Exactly what a launcher or Tasker's Launch App sends."""
    return sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n {PKG}/.show.{SHOW}")


def size():
    img = grab(); return img.width, img.height


def open_settings():
    w, h = size()
    # Version 2 put a heart into the row of buttons.
    beside = 118 if version().startswith("1.") else 146
    for _ in range(4):
        # Both taps in one shell call: the buttons leave by themselves after five seconds.
        sh(f"input tap {w // 2} {h // 2}; sleep 1; input tap {int(w / 2 + beside * DENSITY)} {int(74 * DENSITY)}")
        if on(SETTINGS, 6): return True
        if painted: grab("98-no-settings")
        if PKG not in top(): launch(); on(SHOW)
        time.sleep(5)
    return False


def first_photo():
    lines = re.findall(r"First photo (\d+) ms after opening, (\d+) ms after process", adb("logcat", "-d", "-s", "PhotoFrame"))
    return lines[-1] if lines else None


def paint(i, w, h):
    skies = [((60, 110, 190), (240, 170, 110)), ((40, 140, 170), (220, 240, 120)), ((150, 60, 130), (250, 150, 90)), ((70, 160, 90), (190, 230, 250))]
    a, b = skies[i % len(skies)]
    img = Image.new("RGB", (w, h)); d = ImageDraw.Draw(img)
    for y in range(h):
        t = y / h; d.line([(0, y), (w, y)], tuple(int(p + (q - p) * t) for p, q in zip(a, b)))
    d.ellipse([w * .6, h * .15, w * .6 + h * .15, h * .3], fill=(255, 245, 210))
    d.polygon([(0, h), (w * (.2 + i % 5 * .1), h * .5), (w, h)], fill=tuple(int(c * .6) for c in a))
    path = f"/tmp/photo{i}.jpg"; img.save(path, quality=88); return path


def push(i, w=1600, h=1200):
    adb("push", paint(i, w, h), f"/sdcard/Pictures/Family/photo{i}.jpg", check=True)


def scan(): sh("content call --method scan_volume --uri content://media --arg external_primary")


def pid(): return sh(f"pidof {PKG}").strip() or "none"


def pss():
    m = re.search(r"TOTAL(?: PSS)?:?\s+(\d+)", sh(f"dumpsys meminfo {PKG}")); return int(m.group(1)) // 1024 if m else -1


def first_run():
    sh("settings put global window_animation_scale 1"); sh("svc power stayon true"); sh("input keyevent 82")
    sh("settings put system accelerometer_rotation 0"); 
    # Android's own one-time "Viewing full screen" message; a person taps "Got it".
    sh("settings put secure immersive_mode_confirmations confirmed")
    # The emulator's launcher sometimes hangs on slow machines; its dialog would cover the app.
    sh("settings put global hide_error_dialogs 1")
    ok("shared storage", wait(lambda: "yes" in sh("mkdir -p /sdcard/Pictures/Family && touch /sdcard/Pictures/Family/.t && rm /sdcard/Pictures/Family/.t && echo yes"), 120, 3))
    for i in range(14): push(i, *((1200, 1600) if i % 3 == 0 else (1600, 1200)))
    scan()
    adb("install", APK, check=True, timeout=180)
    adb("logcat", "-c")

    launch()
    ok("without a source it opens the setup", on(SETUP)); time.sleep(1.5); grab("01-setup")
    ok("device albums", tap_text("Album on this tablet")); time.sleep(1); grab("02-permission")
    tap_text("Allow access"); time.sleep(1.5); grab("03-system-dialog")
    ok("permission dialog", tap_text("Allow all", "Allow", "ALLOW", seconds=60)); time.sleep(3); grab("04-albums")
    ok("choosing the album", tap_text("Family"))
    ok("goes straight to the slideshow", on(SHOW) and wait(has_photo, 15)); time.sleep(3); grab("05-slideshow")


def main():
    first_run()
    for kind in ("closed", "background"):
        if kind == "closed": sh(f"am force-stop {PKG}")
        else: sh("input keyevent 3"); time.sleep(2)
        adb("logcat", "-c"); launch()
        t = wait(first_photo, 25)
        shown = wait(has_photo, 15); grab(f"05-{kind}")
        # A slow emulator may not have stopped the screen yet; then the same slideshow simply goes on.
        ok(f"opens to photos when {kind}", (t or kind == "background") and shown and SHOW in top(), f"{t[0]} ms after opening, {t[1]} ms after process start" if t else "still running")

    w, h = size()
    sh(f"input swipe {w // 4} {h // 2} {w // 4} {h // 2} 1200"); time.sleep(2)
    img = grab("05-large"); edge = [img.getpixel((x, y)) for x in (3, w - 4) for y in (h // 3, h // 2, h * 2 // 3)]
    ok("holding a photo opens it large", all(max(p) < 90 for p in edge) and max(img.getpixel((w // 2, h // 2))) > 90, str(edge))
    sh(f"input tap {w // 2} {h // 2}"); time.sleep(2)
    ok("a tap closes it", wait(has_photo, 10) and SHOW in top())

    ok("a tap offers the settings", open_settings()); time.sleep(5); grab("06-settings")
    w, h = size()
    for i in range(2, 6):
        sh(f"input swipe {w * 2 // 3} {h * 4 // 5} {w * 2 // 3} {h // 5} 600"); time.sleep(1.5); grab(f"06-settings-{i}")
    for _ in range(8): sh(f"input swipe {w * 2 // 3} {h // 5} {w * 2 // 3} {h * 4 // 5} 150")
    time.sleep(1)
    ok("settings list the album", any("14 photos" in t for t in texts()))
    launch()
    ok("opening the app over the settings returns to photos", on(SHOW, 20) and wait(has_photo, 20))

    sh("cmd connectivity airplane-mode enable"); sh(f"am force-stop {PKG}"); launch()
    ok("opens without a network", wait(has_photo, 25) and SHOW in top())
    sh("cmd connectivity airplane-mode disable")

    adb("install", "-r", APK, check=True, timeout=180); launch()
    # Android may still be closing the old version, and then closes what was just opened as well.
    if not on(SHOW, 10): print("Opened again after the update:", top(), flush=True); launch()
    ok("settings survive an update", on(SHOW, 25) and wait(has_photo, 25))

    push(20); push(21); sh("rm /sdcard/Pictures/Family/photo1.jpg"); scan(); time.sleep(14); grab("06-after-scan")
    open_settings(); time.sleep(1.5)
    found = [t for t in texts() if t.endswith(" photos")]
    ok("new and removed device photos are noticed", "15 photos" in found, str(found))
    launch(); on(SHOW)

    sh("svc power stayon false"); sh("input keyevent 223"); time.sleep(4)
    asleep = "mWakefulness=Asleep" in sh("dumpsys power") or "mWakefulness=Dozing" in sh("dumpsys power")
    launch(); time.sleep(4); awake = "mWakefulness=Awake" in sh("dumpsys power")
    ok("opening turns a dark screen on", asleep and awake and wait(has_photo, 15), f"asleep {asleep}, awake {awake}")
    sh("svc power stayon true")

    w, h = size()
    turned = 0 if w < h else 1
    for rotation in (1, 0):
        sh(f"settings put system user_rotation {rotation}"); time.sleep(5)
        ok(f"rotation {rotation}", wait(has_photo, 15)); grab(f"07-rotation-{rotation}")

    w, h = size()
    for _ in range(20): sh(f"input swipe {w * 3 // 4} {h // 2} {w // 4} {h // 2} 120")
    time.sleep(3); before = pss()
    for block in range(6):
        sh(f"for i in $(seq 40); do input swipe {w * 3 // 4} {h // 2} {w // 4} {h // 2} 100; sleep 0.45; done", timeout=200)
    time.sleep(3); after = pss()
    ok("memory is steady over 240 photos", 0 < after < before + 60, f"{before} MB to {after} MB")
    # On a slow emulator the last swipe can turn into a long touch, which opens the photo large.
    if not wait(has_photo, 8): sh(f"input tap {w // 2} {h // 2}")
    ok("still running", wait(has_photo, 20) and SHOW in top()); grab("07-after-stress")

    if API >= 34:
        sh(f"pm revoke {PKG} android.permission.READ_MEDIA_IMAGES"); sh(f"pm grant {PKG} android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        time.sleep(2); launch(); time.sleep(4); grab("08-partial-slideshow")
        sh(f"am start -n {PKG}/.ui.{SETUP}"); time.sleep(1); tap_text("Album on this tablet"); time.sleep(1.5); grab("09-partial")
        ok("partial access is explained", any("Only the photos you selected" in t for t in texts()))
        sh(f"pm grant {PKG} android.permission.READ_MEDIA_IMAGES"); time.sleep(1); launch(); on(SHOW)

    google()
    picked()
    google_sign_in()
    network_folder()
    use_family()

    sh(f"settings put secure screensaver_components {PKG}/.system.FrameDream"); sh("settings put secure screensaver_enabled 1")
    if API >= 33: adb("root"); time.sleep(4); adb("wait-for-device")
    sh("input keyevent 3"); time.sleep(1); sh("cmd dreams start-dreaming" if API >= 33 else "am start -n com.android.systemui/.Somnambulator"); time.sleep(8)
    shown = wait(has_photo, 20); dreams = sh("dumpsys dreams"); grab("11-screensaver")
    ok("screen saver", "FrameDream" in dreams and shown, "" if shown else " / ".join(l[-160:] for l in adb("logcat", "-d").splitlines() if "ream" in l and ("Dream" in l[:60] or "dream" in l[:60]))[-700:])

    if API < 33: adb("root"); time.sleep(4); adb("wait-for-device")
    sh("settings put secure screensaver_enabled 0"); sh("input keyevent 224")
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow"); launch(); on(SHOW); wait(has_photo, 15); open_settings()
    w, h = size()
    for _ in range(20):
        if tap_text("Start when the tablet turns on", seconds=0, above=.85): break
        sh(f"input swipe {w // 2} {h * 3 // 4} {w // 2} {h // 3} 500"); time.sleep(1)
    time.sleep(1); grab("12-boot-setting"); sh("input keyevent 3"); time.sleep(12); sh(f"am kill {PKG}"); time.sleep(1)
    sh(f"am broadcast -a android.intent.action.BOOT_COMPLETED -p {PKG}")
    ok("starts after the tablet turns on", on(SHOW, 25) and wait(has_photo, 20), top())

    log = adb("logcat", "-d", timeout=60)
    ours = [l for l in log.splitlines() if "FATAL EXCEPTION" in l or f"ANR in {PKG}" in l]
    if ours: open(f"{OUT}/crash.txt", "w").write("\n".join(l for l in log.splitlines() if "AndroidRuntime" in l or "ANR" in l)[-20000:])
    ok("no crashes", not any(PKG in l for l in log.splitlines() if "AndroidRuntime" in l and "Process:" in l) and not any(PKG in l for l in ours))
    leaks = sorted({l[:19] and " ".join(l.split()[4:6]) for l in log.splitlines() if "photos.app.goo.gl/" in l and re.search(rf"\b{pid()}\b", l)})
    ok("the app does not log the private link", not leaks, str(leaks))


def network_folder():
    """A real Samba server on this machine, which the emulator sees as 10.0.2.2. NAS is the folder it shares."""
    nas = os.environ.get("NAS")
    if not nas: print("No network folder here"); return
    def add(i): shutil.copy(paint(i, 2400, 1600), f"{nas}/net{i}.jpg")
    for i in range(3): add(i)
    def fill(values):
        # A busy emulator can lose a typed letter. A password shows only its length.
        for _ in range(3):
            put(values)
            now = [n.get("text", "") for n in nodes() if n.get("class") == "android.widget.EditText"]
            if now[:2] == values[:2] and (len(now) < 3 or len(now[2]) in (0, len(values[2]))): break
            print("Typed again, the fields held", now[:2], flush=True)
        grab("19-network"); sh("input keyevent 66")
    def put(values):
        for i, value in enumerate(values):
            fields = [n for n in nodes() if n.get("class") == "android.widget.EditText"]
            if len(fields) <= i: sh("input keyevent 61")
            else:
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", fields[i].get("bounds")))
                sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(1); sh("input keyevent 123"); sh("input keyevent " + " ".join(["67"] * 45)); sh(f"input text '{value}'"); time.sleep(.5)
    sh(f"am start -n {PKG}/.ui.{SETUP}"); on(SETUP); tap_text("Network folder"); time.sleep(2)
    fill(["10.0.2.2:4450/Photos", "frame", "wrong-password"])
    refused = wait(lambda: any("user name or password is wrong" in t for t in texts()), 30, 1); grab("19-network-refused")
    ok("a wrong network password is explained", refused, "" if refused else str(texts())[:400])
    fill(["10.0.2.2:4450/Photos", "frame", "test-password"])
    connected = on(SHOW, 40) and wait(has_photo, 20)
    if not connected: grab("19-network-failed")
    ok("photos from a network folder", connected, "" if connected else str(texts())[:400])
    if not connected: launch(); on(SHOW); return
    add(3); open_settings(); time.sleep(1); tap_text("Sync now")
    ok("a new photo in the network folder arrives", wait(lambda: any("4 of 4 photos" in t for t in texts()), 40, 1), str(texts())[:200]); grab("19-network-settings")
    launch(); on(SHOW); wait(has_photo, 15)


def finger(x, y):
    """A touch from the touch screen itself, rather than one that a program injects."""
    adb("root"); time.sleep(3); adb("wait-for-device")
    screens = []
    for part in re.split(r"add device \d+: ", sh("getevent -p"))[1:]:
        ranges = {k: int(v) for k, v in re.findall(r"(0035|0036)\s+: value -?\d+, min -?\d+, max (\d+)", part)}
        name = re.search(r'name:\s+"([^"]*)"', part)
        if len(ranges) == 2: screens.append((name[1] if name else "", part.split()[0], ranges["0035"], ranges["0036"]))
    if not screens: return "no touch screen: " + sh("getevent -p")[:600]
    name, device, mx, my = sorted(screens, key=lambda s: (len(s[0]), s[0]))[0]
    w, h = size()
    def send(*events): sh(" ; ".join(f"sendevent {device} {a} {b} {c}" for a, b, c in (*events, (0, 0, 0))))
    send((3, 47, 0), (3, 57, 1), (3, 53, x * mx // w), (3, 54, y * my // h), (3, 58, 1024)); time.sleep(.05)
    send((3, 57, 4294967295))
    return f"finger on {name} {device} {mx}x{my}"


def google_sign_in():
    """The encrypted sign-in on a real Android, up to the point where Google itself answers. The client is made up."""
    client = '{"installed":{"client_id":"1-made-up.apps.googleusercontent.com","client_secret":"made-up-for-the-test"}}'
    open("client.json", "w").write(client); adb("push", "client.json", "/sdcard/Download/client_secret_test.json"); scan(); time.sleep(2)
    sh(f"am start -n {PKG}/.ui.{SETUP}"); on(SETUP); tap_text("My Google Photos"); tap_text("Sync my albums automatically"); time.sleep(2); grab("16-account")
    tap_text("Choose the client file"); time.sleep(4); grab("17-client-file")
    for attempt in range(3):
        rows = [n.get("bounds") for n in nodes() if n.get("text") == "client_secret_test.json"]
        if not rows: time.sleep(2); continue
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", rows[0])); x, y = (x1 + x2) // 2, (y1 + y2) // 2
        # Before Android 12 "input tap" does not say that it is a finger, and the file list ignores it.
        if API >= 31: way = "tap"; sh(f"input tap {x} {y}")
        elif attempt < 2: way = finger(x, y)
        else: way = "keyboard"; sh("input keyevent 20"); time.sleep(.5); sh("input keyevent 20"); time.sleep(.5); grab("17-keyboard"); sh("input keyevent 66")
        if on(SETUP, 6): print("The file was chosen with", way, flush=True); break
        print(f"{way} at {rows[0]} did not choose the file: {top()}", flush=True); grab(f"17-attempt-{attempt}")
    offered = tap_text("Sign in with Google", seconds=15)
    ok("the client file is accepted", offered, "" if offered else str(texts())[:300])
    if offered:
        time.sleep(3); grab("18-signing-in")  # The message is a toast, which only the picture shows.
        ok("Google's refusal leads back to the page", wait(lambda: "Sign in with Google" in texts(), 15), str(texts())[:300])
        adb("root"); time.sleep(3); adb("wait-for-device")
        stored = sh(f"cat /data/data/{PKG}/shared_prefs/google_account.xml")
        ok("the secret is stored encrypted", "clientSecret" in stored and "made-up-for-the-test" not in stored, re.sub(r">[^<]{30,}<", ">...<", stored)[:300])
    sh("rm /sdcard/Download/client_secret_test.json"); launch(); on(SHOW); wait(has_photo, 15)


def google_photos_app():
    """Choosing inside the real Google Photos app. Without an account it offers what is on the tablet."""
    sh(f"am start -n {PKG}/.ui.{SETUP}"); on(SETUP); tap_text("My Google Photos"); time.sleep(2); grab("30-choices")
    if not tap_text("Choose inside Google Photos", seconds=5): print("Google Photos is not offered here"); return
    for i in range(5):  # Its first start asks a few things.
        time.sleep(6); grab(f"31-google-photos-{i}")
        print("Google Photos shows", top(), str([n.get("text") or n.get("content-desc") for n in nodes() if n.get("text") or n.get("content-desc")])[:700], flush=True)
        if not tap_text("Skip", "Not now", "Don't allow", "Got it", "No thanks", "Allow all", "Allow", "Use without an account", seconds=1): break
    sh(f"am force-stop com.google.android.apps.photos"); launch(); on(SHOW)


def beside_kiosk(apk):
    """The real kiosk in charge of the screen. Its settings are written as root, as if a person had chosen them."""
    kiosk = "com.officepanel.kiosk"
    web = subprocess.Popen([sys.executable, "-c", "import http.server as h\nclass P(h.BaseHTTPRequestHandler):\n def do_GET(s): s.send_response(200); s.send_header('Content-Type','text/html'); s.end_headers(); s.wfile.write(b'<body style=background:#123><h1 style=color:#fff>Dashboard')\nh.HTTPServer(('127.0.0.1',8123),P).serve_forever()"])
    adb("install", apk, check=True, timeout=180)
    adb("root"); time.sleep(4); adb("wait-for-device")
    for op in ("GET_USAGE_STATS", "SYSTEM_ALERT_WINDOW", "WRITE_SETTINGS"): sh(f"appops set {kiosk} {op} allow")
    sh(f"dumpsys deviceidle whitelist +{kiosk}"); sh(f"pm grant {kiosk} android.permission.POST_NOTIFICATIONS")
    sh("locksettings set-disabled true"); bright = sh("settings get system screen_brightness")

    # Files written by root lack the label of the app, which then cannot open them.
    def label(home): return f"chcon -R $(ls -Zd {home} | cut -d' ' -f1) {home}/shared_prefs"

    def mode(wanted):
        sh(f"am force-stop {kiosk}")
        strings = dict(url="http://10.0.2.2:8123/", photo_package=PKG, desired_mode=wanted)
        flags = dict(pin_disabled=True, enabled=True, desired=True, auto_brightness=False, show_over_lock=False, daily_enabled=False)
        xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>" + "".join(f'<string name="{k}">{v}</string>' for k, v in strings.items()) + "".join(f'<boolean name="{k}" value="{str(v).lower()}" />' for k, v in flags.items()) + '<int name="brightness" value="70" /></map>'
        open(f"{OUT}/kiosk.xml", "w").write(xml); adb("push", f"{OUT}/kiosk.xml", "/data/local/tmp/kiosk.xml", check=True); os.remove(f"{OUT}/kiosk.xml")
        home = f"/data/data/{kiosk}"
        sh(f"mkdir -p {home}/shared_prefs; cp /data/local/tmp/kiosk.xml {home}/shared_prefs/kiosk.xml; chown -R $(stat -c %u:%g {home}) {home}/shared_prefs; chmod 771 {home}/shared_prefs; chmod 660 {home}/shared_prefs/kiosk.xml; {label(home)}")
        # The kiosk confirms no app while the lock screen is there, and the emulator starts with one.
        sh("wm dismiss-keyguard"); sh("input keyevent 3"); time.sleep(2)
        sh(f"am start -n {kiosk}/.MainActivity")

    def said(): return re.findall(r"(\d\d:\d\d:\d\d)\.\d+  ([^&<]+)", sh(f"cat /data/data/{kiosk}/shared_prefs/safe_events.xml"))
    def seen():
        """What the kiosk believes is on the screen. It keeps the screen awake only while that is what it should show."""
        holds = [e for e in said() if "keep-awake" in e[1] or e[1] == "Application opened"]
        return holds[-1][1].split("=")[-1] if holds and "acquired" in holds[-1][1] else "unknown"
    def photos(): return seen() == "Photos"
    def ours():
        """Android's list of screens, which the kiosk goes by."""
        return "\n".join(l.strip()[:190] for l in sh("dumpsys usagestats", timeout=60).splitlines() if "type=ACTIVITY_" in l and (PKG in l or kiosk in l))[-3500:]

    mode("Photos")
    ok("the kiosk opens the photos", on(SHOW, 40) and wait(has_photo, 20), top())
    ok("the kiosk sees that photos are shown", wait(photos, 30, 1), seen()); grab("50-kiosk-photos")
    if not photos(): print("Then the list was:", ours(), "keyguard:", *re.findall(r"(?:mKeyguardShowing|isKeyguardShowing|KeyguardShowing|showing)=\w+", sh("dumpsys window; dumpsys activity activities"))[:6], "on top:", top(), sep="\n", flush=True)
    ok("settings beside the kiosk", open_settings()); time.sleep(1)
    sh("input keyevent 4"); back = on(SHOW, 10)
    ok("the kiosk sees the photos again after the settings", back and wait(photos, 30, 1), seen())
    looks = []
    for _ in range(12): time.sleep(2.5); looks.append(photos())
    grab("50-kiosk-after-settings")
    def dashboard():
        parts = re.split(r"\* Hist +#\d+: ", sh("dumpsys activity activities"))
        return [m.group(1) for p in parts if re.match(rf"ActivityRecord\{{\S+ u0 {re.escape(kiosk)}/", p) and (m := re.search(r"\bstate=(\w+)", p))]
    resting = wait(lambda: (d := dashboard()) and all(x in ("STOPPED", "STOPPING", "DESTROYED") for x in d), 15, 1)
    ok("the dashboard rests behind the photos", resting, str(dashboard()))
    ok("and it goes on seeing them", SHOW in top() and all(looks[4:]) and has_photo(), f"{top()} {looks}")

    sh("svc power stayon false"); sh("input keyevent 223"); time.sleep(5); dark = "mWakefulness=Awake" not in sh("dumpsys power") and not photos()
    sh("input keyevent 224")
    ok("photos come back with the screen", dark and wait(lambda: SHOW in top() and has_photo() and photos(), 40, 1), f"dark {dark}, {seen()}")
    ok("the brightness is the one of the kiosk", sh("settings get system screen_brightness") == bright and "sbrt=" not in sh(f"dumpsys window {PKG}"), sh("settings get system screen_brightness").strip())

    # A tablet without a code still has a lock screen. The slideshow shows above it, but the kiosk
    # reports no app while it is there. Woken like by the button or a charger, without the kiosk's help.
    sh("locksettings set-disabled false")
    def locked(): return "true" in re.search(r"(?:isKeyguardShowing|mKeyguardShowing|KeyguardShowing)=(\w+)", sh("dumpsys activity activities") + "KeyguardShowing=none").group(1)
    rounds = []
    for _ in range(5):
        sh("input keyevent 223"); time.sleep(7); was = locked()
        sh("input keyevent 224"); start = time.time()
        good = wait(lambda: SHOW in top() and photos() and not locked(), 15, 1)
        rounds.append((was, bool(good), round(time.time() - start), seen()))
    ok("photos are reported after the lock screen, five times", all(w and g for w, g, _, _ in rounds) and wait(has_photo, 10), str(rounds)); grab("50-kiosk-after-lock")
    time.sleep(12); ok("and stay reported", photos() and SHOW in top(), f"{top()} {seen()}")
    sh("input keyevent 3"); ok("not after Home", wait(lambda: not photos(), 15, 1), f"{top()} {seen()}")

    # With a code the lock screen stays, and the photos show above it. The kiosk's own report is only
    # printed: 1.0.1 says nothing about apps while the tablet is locked. Android's list has to be right.
    def last():
        """The newest entry of Android's list that belongs to one of the two apps."""
        lines = [l for l in sh("dumpsys usagestats", timeout=60).splitlines() if re.search(r"type=ACTIVITY_(RESUMED|PAUSED|STOPPED)", l) and (PKG in l or kiosk in l)]
        newest = max(lines, key=lambda l: re.search(r'time="([^"]+)"', l).group(1)) if lines else ""
        return " ".join(re.findall(r"ACTIVITY_\w+|class=\S+", newest))
    def above(): return SHOW in top() and has_photo() and locked()
    def shown(): return "RESUMED" in last() and SHOW.split(".")[-1] in last()
    launch(); on(SHOW); sh("locksettings set-pin 2468")
    rounds = []
    for _ in range(5):
        sh("input keyevent 223"); time.sleep(7); off = last()
        sh("input keyevent 224"); good = wait(lambda: above() and shown(), 15, 1)
        rounds.append((bool(good), off, last(), seen()))
    ok("with a code the photos show above the lock screen, and Android lists them", all(r[0] for r in rounds) and not any("RESUMED" in r[1] for r in rounds), str(rounds)); grab("50-kiosk-code")
    sh("input keyevent 3"); time.sleep(4); print("With a code, after Home:", top(), "locked", locked(), last(), flush=True); grab("50-kiosk-code-home")
    ok("with a code Home is listed too", not shown(), last())
    sh(f"am force-stop {PKG}"); sh("input keyevent 223"); time.sleep(6); sh("input keyevent 224"); time.sleep(2); launch()
    ok("with a code the photos can be opened above the lock screen", wait(lambda: above() and shown(), 20, 1), f"{top()} locked {locked()} {last()}"); grab("50-kiosk-code-open")
    sh("locksettings clear --old 2468"); sh("locksettings set-disabled true"); launch(); on(SHOW)
    ok("the lock screen of the test is gone", wait(lambda: not locked() or sh("wm dismiss-keyguard") and False, 30, 2), f"{top()} locked {locked()}")
    sh("svc power stayon true")

    own = f"/data/data/{PKG}/shared_prefs"
    sh(f"am force-stop {PKG}"); sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    sh(f"for f in {own}/*.xml; do sed -i 's#</map>#<boolean name=\"startOnBoot\" value=\"true\" /></map>#' $f; done; chown $(stat -c %u:%g /data/data/{PKG}) {own}/*; {label(f'/data/data/{PKG}')}")
    ok("start with the tablet is switched on", "startOnBoot" in sh(f"cat {own}/settings.xml"))
    launch(); on(SHOW); wait(has_photo, 15)
    mode("Panel")
    panel = wait(lambda: seen() == "Panel" and kiosk in top(), 40, 1); grab("51-kiosk-panel")
    ok("the kiosk goes back to its dashboard", panel, f"{top()} {seen()}")
    sh(f"am broadcast -a android.intent.action.BOOT_COMPLETED -p {PKG}"); time.sleep(12)
    ok("the photos do not cover the dashboard after a restart", kiosk in top(), top())
    mode("Photos")
    ok("and the photos open again", on(SHOW, 40) and wait(photos, 20, 1) and wait(has_photo, 10), f"{top()} {seen()}")
    if not all(g for g, _, _ in results): print("The kiosk says:", *(" ".join(e) for e in said()[-60:]), ours(), sep="\n", flush=True)
    print("Reminders:", *re.findall(r"\S+ .*does not see.*", adb("logcat", "-d", "-s", "PhotoFrame")), sep="\n", flush=True)
    if PKG in top(): sh("input keyevent 4"); time.sleep(3); ok("back leaves the photos", PKG not in top(), top())
    log = adb("logcat", "-d", timeout=60)
    ok("no crashes", not any(PKG in l for l in log.splitlines() if "ANR in" in l or ("AndroidRuntime" in l and "Process:" in l)))
    web.kill()


def soak(minutes):
    first_run()
    google_photos_app()
    open_settings(); w, h = size()
    for _ in range(12):
        if tap_text("5s", seconds=0, above=.85): break
        sh(f"input swipe {w * 2 // 3} {h * 3 // 4} {w * 2 // 3} {h // 3} 500"); time.sleep(1)
    time.sleep(1); grab("40-interval"); launch(); on(SHOW); time.sleep(20)
    start, process, memory, shown, seen = time.time(), pid(), [], 0, set()
    checks = 0
    while time.time() - start < minutes * 60:
        time.sleep(120); checks += 1
        memory.append(pss())
        img = grab(); shown += has_photo(img) and SHOW in top()
        seen.add(img.crop((img.width // 4, 0, img.width * 3 // 4, img.height // 2)).resize((8, 8)).quantize(8).tobytes())
        if checks % 10 == 0: print(f"{checks * 2} minutes: {memory[-1]} MB, cpu", " ".join(sh(f"top -b -n 1 -p {pid()} | tail -1").split())[:120], flush=True)
    grab("41-after")
    early, late = sorted(memory[2:12])[5], sorted(memory[-10:])[5]
    ok("the same process ran all the time", pid() == process, f"{process}, {pid()}")
    ok("a photo at every look", shown == checks, f"{shown} of {checks}")
    ok("photos keep changing", len(seen) > 5, f"{len(seen)} different pictures")
    ok("memory does not grow", late < early + 25, f"{early} MB in the first minutes, {late} MB at the end, highest {max(memory)} MB")
    log = adb("logcat", "-d", timeout=60)
    ok("no crashes", not any(PKG in l for l in log.splitlines() if "ANR in" in l or ("AndroidRuntime" in l and "Process:" in l)))


def version(): return "".join(re.findall(r"versionName=(\S+)", sh(f"dumpsys package {PKG}"))[:1])


def update():
    first_run()
    old = version()
    sh(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    open_settings()
    w, h = size()
    for _ in range(16): sh(f"input swipe {w // 2} {h * 4 // 5} {w // 2} {h // 5} 200")
    time.sleep(1); grab("20-about")
    # Opening the settings already looks for one; the button is there to look again.
    if not any("is available" in t for t in texts()): ok("checking for updates", tap_text("Check for updates"))
    ok("an update is found", wait(lambda: any("is available" in t for t in texts()), 30, 1)); grab("21-available")
    tap_text("Update now"); time.sleep(6); grab("22-confirm")
    tap_text("Update", "Install", seconds=25)
    ok("the update is installed", wait(lambda: version() != old, 60, 2), f"{old} to {version()}"); grab("23-after")
    launch()
    ok("the slideshow continues after the update", on(SHOW, 25) and wait(has_photo, 25)); grab("24-slideshow")


def use_family():
    """Back to painted photos, so no real picture ends up in a screenshot."""
    sh(f"am start -n {PKG}/.ui.{SETUP}"); on(SETUP); tap_text("Album on this tablet"); time.sleep(1); tap_text("Family"); on(SHOW); wait(has_photo, 20)
    global painted
    painted = True


def picked():
    """Photos chosen by hand: handed over by another app, and with Android's own photo picker."""
    # A wide one: an upright photo on its dark blurred background would not count as "a photo is shown".
    ids = [i for i, w, h in re.findall(r"_id=(\d+), width=(\d+), height=(\d+)", sh("content query --uri content://media/external/images/media --projection _id:width:height")) if int(w) > int(h)]
    sh(f"am start -a android.intent.action.SEND -t image/jpeg --eu android.intent.extra.STREAM content://media/external/images/media/{ids[0]} --grant-read-uri-permission -n {PKG}/.ui.{SETUP}")
    wait(lambda: SHOW not in top(), 10, .3)
    came = on(SHOW, 30); shown = wait(has_photo, 20); grab("13-shared")
    ok("a shared photo starts its own slideshow", came and shown, f"slideshow {bool(came)}, photo {bool(shown)}")
    global painted
    painted = True
    open_settings(); time.sleep(2); grab("13-picked")
    ok("the shared photo was copied", any(t.startswith("1 photo ·") for t in texts()), str(texts()[:8]))
    if API >= 33:
        tap_text("Add photos"); time.sleep(6); grab("14-picker")
        def thumbs(): return [n for n in nodes() if re.match(r"Photo|Image", n.get("content-desc", "")) and n.get("clickable") == "true"]
        def tap(n):
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(1)
        if len(thumbs()) < 3: tap_text("Family", "Photos", seconds=5); time.sleep(3)
        if len(thumbs()) >= 3:
            for n in thumbs()[:3]: tap(n)
        else:  # The picker of Android 16 does not describe its photos.
            for x in (320, 535, 746): sh(f"input tap {x} 604"); time.sleep(1)
        grab("15-picker-chosen")
        done = [n for n in nodes() if re.match(r"(Add|Done|Select)\b", n.get("text", ""))]
        if done: tap(done[-1])
        came = on(SHOW, 40); shown = wait(has_photo, 20); open_settings(); time.sleep(2)
        line = [t for t in texts() if " photos ·" in t]
        ok("photos from Android's picker are added", came and shown and line and int(line[0].split()[0]) > 1, str(line) if line else str(texts()[:12]))
    sh("cmd connectivity airplane-mode enable"); sh(f"am force-stop {PKG}"); launch()
    ok("chosen photos stay without a network", wait(has_photo, 25) and SHOW in top())
    sh("cmd connectivity airplane-mode disable")


def google():
    """A real shared album, on real Android. The link is a library's own published test album; it is
    looked up when the test runs and neither it nor its photos are stored or printed here."""
    try:
        base = "https://codeload.github.com/yumetodo/google-photos-album-image-url-fetch/tar.gz/HEAD"
        import gzip
        for attempt in range(5):  # The build machine's own network drops out now and then.
            try: packed = urllib.request.urlopen(base, timeout=30).read(); break
            except OSError:
                if attempt == 4: raise
                time.sleep(10)
        data = gzip.decompress(packed).decode("latin1")
        links = sorted(set(re.findall(r"https://photos\.app\.goo\.gl/[A-Za-z0-9]{15,20}", data)))
    except Exception as e:
        ok("sample link", False, type(e).__name__); return
    global painted
    painted = False
    for link in links:
        sh(f"am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT {link} -n {PKG}/.ui.{SETUP}")
        wait(lambda: SHOW not in top(), 10, .3)  # The slideshow of before must not count.
        if on(SHOW, 40): break
    else:
        ok("real Google Photos album", False, "no sample album opened: " + str([t for t in texts()][-3:])[:200]); return
    wait(first_photo, 30); time.sleep(10); opened = open_settings()
    line = wait(lambda: [t for t in texts() if "photos saved" in t], 30, 3)
    m = re.match(r"(\d+) of (\d+)", line[0]) if line else None
    ok("real Google Photos album is read and saved", m and m.group(1) == m.group(2) and int(m.group(2)) > 0, str(line) if line else f"opened {opened}, now {top()}, {len(texts())} texts")
    sh("cmd connectivity airplane-mode enable"); sh(f"am force-stop {PKG}"); launch(); time.sleep(4)
    shot = grab().resize((32, 20)); raw = shot.tobytes(); bright = sum(max(raw[i:i + 3]) > 60 for i in range(0, len(raw), 3))
    ok("Google album plays without a network", SHOW in top() and bright > 100, f"{bright}/640 bright")
    sh("cmd connectivity airplane-mode disable")


try:
    if "update" in sys.argv[3:]: update()
    elif "soak" in sys.argv[3:]: soak(int(sys.argv[4]))
    elif "kiosk" in sys.argv[3:]: first_run(); beside_kiosk(sys.argv[4])
    else: main()
except Exception as e:
    import traceback; traceback.print_exc(); ok("script", False, repr(e)[:300]); painted and grab("99-failure")
report = "\n".join(f"{'PASS' if g else 'FAIL'} {n} {t}" for g, n, t in results)
open(f"{OUT}/report.txt", "w").write(f"API {API}\n{report}\n")
sys.exit(0 if all(r[0] for r in results) else 1)

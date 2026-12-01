"""GoFile download logic (no UI). Used by main.py."""
import hashlib
import mimetypes
import os
import re
import time

import requests

API = "https://api.gofile.io"
FALLBACK_WT = "4fd6sg89d7s6"
IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".tiff", ".tif", ".heic", ".heif", ".avif"}
UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

session = requests.Session()
session.headers["User-Agent"] = UA


class GofileError(Exception):
    pass


def safe_name(name):
    name = re.sub(r'[\\/:*?"<>|]', "_", name or "").strip()
    return name or "file"


def parse_id(text):
    text = (text or "").strip()
    m = re.search(r"gofile\.io/d/([A-Za-z0-9]+)", text)
    if m:
        return m.group(1)
    if re.fullmatch(r"[A-Za-z0-9]+", text):
        return text
    return None


def get_guest_token():
    r = session.post(f"{API}/accounts", json={}, timeout=30)
    r.raise_for_status()
    j = r.json()
    if j.get("status") != "ok":
        raise GofileError(f"Could not create guest account: {j.get('status')}")
    return j["data"]["token"]


def get_wt():
    try:
        r = session.get("https://gofile.io/dist/js/alljs.js", timeout=20)
        m = re.search(r'wt\s*[:=]\s*"([^"]+)"', r.text)
        if m:
            return m.group(1)
    except requests.RequestException:
        pass
    return FALLBACK_WT


def get_contents(cid, token, wt, password=None):
    params = {"wt": wt, "cache": "true"}
    if password:
        params["password"] = hashlib.sha256(password.encode()).hexdigest()
    headers = {"Authorization": f"Bearer {token}", "X-Website-Token": wt}
    r = session.get(f"{API}/contents/{cid}", params=params, headers=headers, timeout=30)
    try:
        j = r.json()
    except ValueError:
        raise GofileError(f"Unexpected response from GoFile (HTTP {r.status_code})")
    if j.get("status") != "ok":
        raise GofileError(j.get("status", "unknown-error"))
    return j["data"]


def is_image(item):
    ext = os.path.splitext(item.get("name", ""))[1].lower()
    return ext in IMAGE_EXTS or str(item.get("mimetype", "")).startswith("image/")


def collect(cid, token, wt, password, prefix=""):
    """Return list of (file_item, subfolder_path) for every image, recursing into folders."""
    data = get_contents(cid, token, wt, password)
    found = []
    for child in (data.get("children") or {}).values():
        if child.get("type") == "folder":
            sub = (prefix + "/" if prefix else "") + safe_name(child.get("name"))
            found += collect(child["id"], token, wt, password, sub)
        elif child.get("type") == "file" and is_image(child):
            found.append((child, prefix))
    return found


def download_to_temp(item, work_dir, token, on_percent=None):
    os.makedirs(work_dir, exist_ok=True)
    tmp = os.path.join(work_dir, "current.part")
    size = item.get("size") or 0
    for attempt in range(3):
        try:
            with session.get(
                item["link"],
                stream=True,
                headers={"Authorization": f"Bearer {token}"},
                cookies={"accountToken": token},
                timeout=60,
            ) as r:
                r.raise_for_status()
                total = int(r.headers.get("content-length") or size or 0)
                done = 0
                with open(tmp, "wb") as f:
                    for chunk in r.iter_content(65536):
                        f.write(chunk)
                        done += len(chunk)
                        if total and on_percent:
                            on_percent(done * 100 // total)
            return tmp
        except (requests.RequestException, OSError):
            time.sleep(2)
    return None


def guess_mime(item):
    m = str(item.get("mimetype", ""))
    if m.startswith("image/"):
        return m
    g = mimetypes.guess_type(item.get("name", ""))[0]
    return g if g and g.startswith("image/") else "image/jpeg"


def explain(code):
    if "passwordRequired" in code or "passwordWrong" in code:
        return "This link needs a password. Type it in the Password box and try again."
    if "notPremium" in code:
        return ("GoFile is blocking guest access to this link. Paste your GoFile account token "
                "(gofile.io/myprofile) into the token box and try again.")
    if "notFound" in code:
        return "Link not found or expired."
    return f"GoFile said: {code}"


def download_all(link, password, token, work_dir, log, progress, save):
    """save(tmp_path, name, subdir, mime) -> where the file ended up."""
    cid = parse_id(link)
    if not cid:
        log("That doesn't look like a GoFile link. Example: https://gofile.io/d/AbC123")
        return
    log("Connecting to GoFile...")
    try:
        token = token or get_guest_token()
        wt = get_wt()
        items = collect(cid, token, wt, password)
    except GofileError as e:
        log(explain(str(e)))
        return
    except requests.RequestException as e:
        log(f"Network problem: {e.__class__.__name__}. Check your connection.")
        return

    if not items:
        log("No images found in that link.")
        return

    n = len(items)
    log(f"Found {n} image(s).")
    ok = failed = 0
    last_dest = ""
    for i, (item, prefix) in enumerate(items, 1):
        name = safe_name(item.get("name"))
        log(f"[{i}/{n}] {name}")
        progress(0)
        tmp = download_to_temp(item, work_dir, token, progress)
        if not tmp:
            log("   FAILED to download")
            failed += 1
            continue
        try:
            subdir = cid + ("/" + prefix if prefix else "")
            last_dest = save(tmp, name, subdir, guess_mime(item))
            ok += 1
        except Exception as e:  # saving problems shouldn't stop the whole run
            log(f"   FAILED to save ({e.__class__.__name__}: {e})")
            failed += 1
        finally:
            if os.path.exists(tmp):
                os.remove(tmp)
        progress(100)
    log(f"\nFinished: {ok} saved, {failed} failed.")
    if ok:
        log(f"Saved to: {last_dest}")

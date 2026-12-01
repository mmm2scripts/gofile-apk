"""GoFile download logic (no UI). Used by main.py."""
import hashlib
import mimetypes
import os
import re
import time
from urllib.parse import urlsplit

import requests

API = "https://api.gofile.io"
IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".tiff", ".tif", ".heic", ".heif", ".avif"}
UA = "Mozilla/5.0"
LOCALE = "en-US"
# Website protocol reference: https://github.com/Lysagxra/GoFileDownloader
# The guest session is temporary and does not grant access to private files.
WEBSITE_SEED = "12af056dacea0b"

session = requests.Session()
session.headers["User-Agent"] = UA


class GofileError(Exception):
    pass


def safe_name(name):
    name = re.sub(r'[\\/:*?"<>|]', "_", name or "").strip()
    return name if name not in ("", ".", "..") else "file"


def parse_id(text):
    text = (text or "").strip()
    m = re.search(r"gofile\.io/d/([A-Za-z0-9]+)", text)
    if m:
        return m.group(1)
    if re.fullmatch(r"[A-Za-z0-9]+", text):
        return text
    return None


def get_json(r, stage):
    try:
        j = r.json()
    except ValueError:
        raise GofileError(f"{stage}: HTTP {r.status_code}")
    status = str(j.get("status", "unknown-error"))
    if r.status_code in (401, 403) or status != "ok":
        raise GofileError(f"{stage}: {status} (HTTP {r.status_code})")
    r.raise_for_status()
    return j["data"]


def guest_session():
    response = session.post(API + "/accounts", timeout=30)
    result = get_json(response, "Guest authentication")
    token = result.get("token")
    if not isinstance(token, str) or not token:
        raise GofileError("Guest authentication: no account token returned")
    return token


def website_headers(token):
    window = int(time.time() / (4 * 60 * 60))
    components = [UA, LOCALE, token, str(window), WEBSITE_SEED]
    digest = hashlib.sha256("::".join(components).encode("utf-8")).hexdigest()
    return {
        "Authorization": "Bearer " + token,
        "X-Website-Token": digest,
        "X-BL": LOCALE,
        "Accept": "*/*",
        "Origin": "https://gofile.io",
        "Referer": "https://gofile.io/",
    }


def get_contents(cid, token, password=None, guest=False):
    params = {"cache": "true", "sortField": "createTime", "sortDirection": 1}
    if password:
        params["password"] = hashlib.sha256(password.encode()).hexdigest()
    headers = website_headers(token) if guest else {"Authorization": "Bearer " + token}
    response = session.get(API + "/contents/" + cid, params=params,
                           headers=headers, timeout=30)
    data = get_json(response, "Folder listing")
    if data.get("password") and data.get("passwordStatus") != "passwordOk":
        raise GofileError("passwordRequired")
    return data


def is_image(item):
    ext = os.path.splitext(item.get("name", ""))[1].lower()
    return ext in IMAGE_EXTS or str(item.get("mimetype", "")).startswith("image/")


def collect(cid, token, password, prefix="", guest=False, visited=None):
    """Return list of (file_item, subfolder_path) for every image, recursing into folders."""
    if visited is None:
        visited = set()
    if cid in visited:
        return []
    visited.add(cid)
    data = get_contents(cid, token, password, guest)
    if data.get("type") == "file":
        return [(data, prefix)] if is_image(data) else []
    found = []
    for child in (data.get("children") or {}).values():
        if child.get("type") == "folder":
            sub = (prefix + "/" if prefix else "") + safe_name(child.get("name"))
            found += collect(child["id"], token, password, sub, guest, visited)
        elif child.get("type") == "file" and is_image(child):
            found.append((child, prefix))
    return found


def download_to_temp(item, work_dir, token, on_percent=None):
    os.makedirs(work_dir, exist_ok=True)
    tmp = os.path.join(work_dir, "current.part")
    size = item.get("size") or 0
    target = urlsplit(item.get("link", ""))
    host = target.hostname or ""
    if target.scheme != "https" or not (host == "gofile.io" or host.endswith(".gofile.io")):
        raise GofileError("Untrusted file URL")
    cookies = requests.cookies.RequestsCookieJar()
    cookies.set("accountToken", token, domain=host, secure=True)
    for attempt in range(3):
        try:
            with session.get(
                item["link"],
                stream=True,
                headers={"Authorization": f"Bearer {token}"},
                cookies=cookies,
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
        except requests.HTTPError as e:
            if e.response is not None and e.response.status_code in (401, 403):
                raise GofileError(f"File download: HTTP {e.response.status_code}")
            time.sleep(2)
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
    if "notPremium" in code or "premiumRequired" in code:
        return "GoFile did not authorize this download for your account. Use the browser option or an account with permission."
    if "401" in code or "403" in code:
        return "Access denied: " + code + ". Check your permissions or use Open free download page."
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
        guest = not bool(token)
        if guest:
            log("Opening a temporary GoFile guest session...")
            token = guest_session()
        else:
            token = token.strip()
            if token.lower().startswith("bearer "):
                token = token[7:].strip()
        items = collect(cid, token, password, guest=guest)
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
        try:
            tmp = download_to_temp(item, work_dir, token, progress)
        except GofileError as e:
            log(explain(str(e)))
            return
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

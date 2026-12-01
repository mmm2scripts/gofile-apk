import os
import shutil
import threading
import webbrowser

from kivy.app import App
from kivy.clock import Clock
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.button import Button
from kivy.uix.label import Label
from kivy.uix.progressbar import ProgressBar
from kivy.uix.scrollview import ScrollView
from kivy.uix.textinput import TextInput
from kivy.utils import platform

import gofile_core as core


def make_saver():
    """Return a function(tmp_path, name, subdir, mime) that stores the image."""
    if platform == "android":
        from jnius import autoclass

        sdk = autoclass("android.os.Build$VERSION").SDK_INT

        if sdk >= 29:
            def save(tmp, name, subdir, mime):
                PythonActivity = autoclass("org.kivy.android.PythonActivity")
                ContentValues = autoclass("android.content.ContentValues")
                Media = autoclass("android.provider.MediaStore$Images$Media")
                FileInputStream = autoclass("java.io.FileInputStream")
                FileUtils = autoclass("android.os.FileUtils")
                resolver = PythonActivity.mActivity.getContentResolver()
                values = ContentValues()
                values.put("_display_name", name)
                values.put("mime_type", mime)
                values.put("relative_path", "Pictures/GoFile/" + subdir)
                uri = resolver.insert(Media.EXTERNAL_CONTENT_URI, values)
                if uri is None:
                    raise RuntimeError("could not create gallery entry")
                out = resolver.openOutputStream(uri)
                fin = FileInputStream(tmp)
                try:
                    FileUtils.copy(fin, out)
                finally:
                    fin.close()
                    out.close()
                return "Pictures/GoFile/" + subdir
            return save

        from android.storage import primary_external_storage_path

        def save_legacy(tmp, name, subdir, mime):
            dest = os.path.join(primary_external_storage_path(), "Pictures", "GoFile", *subdir.split("/"))
            os.makedirs(dest, exist_ok=True)
            shutil.copyfile(tmp, os.path.join(dest, name))
            return dest
        return save_legacy

    def save_desktop(tmp, name, subdir, mime):
        dest = os.path.join(os.path.expanduser("~"), "Pictures", "GoFile", *subdir.split("/"))
        os.makedirs(dest, exist_ok=True)
        shutil.copyfile(tmp, os.path.join(dest, name))
        return dest
    return save_desktop


class GoFileApp(App):
    title = "GoFile Images"

    def build(self):
        root = BoxLayout(orientation="vertical", padding=12, spacing=8)
        self.link = TextInput(hint_text="GoFile link (https://gofile.io/d/...)",
                              multiline=False, size_hint_y=None, height=48)
        self.password = TextInput(hint_text="Password (only if the link needs one)",
                                  multiline=False, password=True, size_hint_y=None, height=48)
        self.token = TextInput(hint_text="Premium API token (optional)",
                               multiline=False, password=True, size_hint_y=None, height=48)
        self.btn = Button(text="Download images", size_hint_y=None, height=56)
        self.btn.bind(on_release=self.start)
        self.free_btn = Button(text="Open free download page", size_hint_y=None, height=48)
        self.free_btn.bind(on_release=self.open_free)
        self.bar = ProgressBar(max=100, size_hint_y=None, height=12)

        self.log_label = Label(text="Paste a link. Free downloads open in your browser.", size_hint_y=None,
                               halign="left", valign="top")
        self.log_label.bind(
            width=lambda *_: setattr(self.log_label, "text_size", (self.log_label.width, None)),
            texture_size=lambda *_: setattr(self.log_label, "height", self.log_label.texture_size[1]),
        )
        scroll = ScrollView()
        scroll.add_widget(self.log_label)

        for w in (self.link, self.password, self.token, self.btn, self.free_btn, self.bar, scroll):
            root.add_widget(w)
        self.lines = []
        return root

    def on_start(self):
        if platform == "android":
            try:
                from android.permissions import Permission, request_permissions
                request_permissions([Permission.WRITE_EXTERNAL_STORAGE])
            except Exception:
                pass

    # ---- thread-safe UI helpers ----
    def log(self, msg):
        def _do(_dt):
            self.lines.append(str(msg))
            self.lines = self.lines[-300:]
            self.log_label.text = "\n".join(self.lines)
        Clock.schedule_once(_do)

    def set_progress(self, pct):
        Clock.schedule_once(lambda _dt: setattr(self.bar, "value", pct))

    def finish(self):
        Clock.schedule_once(lambda _dt: setattr(self.btn, "disabled", False))

    # ---- actions ----
    def open_free(self, *_):
        cid = core.parse_id(self.link.text.strip())
        if not cid:
            self.log("Paste a valid GoFile link first.")
            return
        url = "https://gofile.io/d/" + cid
        try:
            if platform == "android":
                from jnius import autoclass
                Intent = autoclass("android.content.Intent")
                Uri = autoclass("android.net.Uri")
                activity = autoclass("org.kivy.android.PythonActivity").mActivity
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            else:
                if not webbrowser.open(url):
                    raise RuntimeError("No browser found")
            self.log("Opened GoFile. Download the available files in your browser.")
        except Exception:
            self.log("Open the GoFile link manually in your browser.")

    def start(self, *_):
        link = self.link.text.strip()
        if not link:
            self.log("Paste a GoFile link first.")
            return
        if not self.token.text.strip():
            self.open_free()
            return
        self.btn.disabled = True
        self.bar.value = 0
        self.lines = []
        threading.Thread(
            target=self.worker,
            args=(link, self.password.text.strip() or None, self.token.text.strip() or None),
            daemon=True,
        ).start()

    def worker(self, link, password, token):
        try:
            core.download_all(
                link, password, token,
                os.path.join(self.user_data_dir, "tmp"),
                self.log, self.set_progress, make_saver(),
            )
        except Exception as e:
            self.log(f"Unexpected error: {e.__class__.__name__}: {e}")
        finally:
            self.finish()


if __name__ == "__main__":
    GoFileApp().run()

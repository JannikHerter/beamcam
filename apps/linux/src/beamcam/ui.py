"""The GTK window. Thin on purpose: discovery, sessions and video live in their own modules."""

from __future__ import annotations

import logging
import os
import sys
import threading

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
gi.require_version("Gst", "1.0")
from gi.repository import Adw, Gdk, Gio, GLib, Gtk  # noqa: E402

from beamcam import APP_ID, __version__, i18n, updates, virtualcam  # noqa: E402
from beamcam.client import CLOSED, UNKNOWN_PHONE, StreamInfo, end_message, parse_address  # noqa: E402
from beamcam.config import Config, PairedPhone, computer_name  # noqa: E402
from beamcam.controller import Controller  # noqa: E402
from beamcam.i18n import _  # noqa: E402
from beamcam.mdns import Browser, Phone  # noqa: E402
from beamcam.pipeline import Pipeline, missing_elements  # noqa: E402
from beamcam.reconnect import Reconnector, Target  # noqa: E402

log = logging.getLogger(__name__)


def _last_connected(timestamp: int) -> str | None:
    if timestamp <= 0:
        return None
    when = GLib.DateTime.new_from_unix_local(timestamp)
    now = GLib.DateTime.new_now_local()
    if (when.get_year(), when.get_day_of_year()) == (now.get_year(), now.get_day_of_year()):
        return _("Last connected today at {time}").format(time=when.format("%R"))
    return _("Last connected on {date}").format(date=when.format("%x"))


class Window(Adw.ApplicationWindow):
    def __init__(self, app: Adw.Application) -> None:
        super().__init__(application=app, title="Beamcam", default_width=760, default_height=580)
        self.set_size_request(360, 420)
        self.config = Config.load()
        self.phones: list[Phone] = []
        self.controller: Controller | None = None
        self.auto_connect_allowed = True
        self.reconnector = Reconnector()
        self.reconnect_source = 0

        self.toasts = Adw.ToastOverlay()
        self.banner = Adw.Banner(revealed=False)
        self.banner.connect("button-clicked", self._on_banner_button)
        self.updates_action: Gio.SimpleAction | None = None
        self.update_bar = self._build_update_bar()
        self.stack = Adw.ViewStack(vexpand=True)
        self.stack.add_named(self._build_phones_page(), "phones")
        self.stack.add_named(self._build_connecting_page(), "connecting")
        self.stack.add_named(self._build_streaming_page(), "streaming")

        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        content.append(self.banner)
        content.append(self.update_bar)
        content.append(self.stack)
        self.toasts.set_child(content)

        header = Adw.HeaderBar()
        menu = Gio.Menu()
        menu.append(_("Connect by Address…"), "win.connect-address")
        menu.append(_("Paired Phones"), "win.paired-phones")
        menu.append(_("Remove Virtual Camera…"), "win.remove-camera")
        if updates.available():
            menu.append(_("Look for New Versions"), "win.check-updates")
            self.updates_action = Gio.SimpleAction.new_stateful("check-updates", None, GLib.Variant.new_boolean(False))
            # The opposite of the check mark the user saw, which _render_updates refreshes on opening.
            self.updates_action.connect("activate", lambda action, _p: self._turn_updates(not action.get_state().unpack()))
            self.add_action(self.updates_action)
        menu.append(_("Language…"), "win.language")
        menu.append(_("About Beamcam"), "win.about")
        menu_button = Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu, tooltip_text=_("Main Menu"))
        # The software settings may have turned the repository off meanwhile.
        menu_button.connect("notify::active", lambda button, _p: button.get_active() and self._render_updates())
        header.pack_end(menu_button)
        view = Adw.ToolbarView()
        view.add_top_bar(header)
        view.set_content(self.toasts)
        self.set_content(view)

        for name, callback in (
            ("connect-address", self._ask_address),
            ("paired-phones", self._show_paired_phones),
            ("remove-camera", self._confirm_remove_camera),
            ("language", self._choose_language),
            ("about", self._show_about),
        ):
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", lambda *_a, cb=callback: cb())
            self.add_action(action)

        self.connect("close-request", self._on_close)
        self.refresh_camera_state()
        self._render_updates()
        self._render_phones()
        self.browser = Browser(lambda phones: GLib.idle_add(self._on_phones, phones))
        self.browser.start()

        missing = missing_elements(preview=True)
        if missing:
            self.toast(
                _("Missing video components: {names}. Install gst-plugins-good, gst-libav and gst-plugin-gtk4.").format(
                    names=", ".join(missing)
                )
            )

    # Pages

    def _build_phones_page(self) -> Gtk.Widget:
        self.phones_status = Adw.StatusPage(icon_name="camera-web-symbolic", vexpand=True)
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=18, halign=Gtk.Align.CENTER)
        self.searching_spinner = Gtk.Spinner(spinning=True, width_request=32, height_request=32)
        box.append(self.searching_spinner)
        self.phone_list = Gtk.ListBox(selection_mode=Gtk.SelectionMode.NONE, width_request=340)
        self.phone_list.add_css_class("boxed-list")
        box.append(self.phone_list)
        manual = Gtk.Button(label=_("Connect by Address…"), halign=Gtk.Align.CENTER)
        manual.add_css_class("pill")
        manual.connect("clicked", lambda _b: self._ask_address())
        box.append(manual)
        self.phones_status.set_child(box)
        return self.phones_status

    def _build_connecting_page(self) -> Gtk.Widget:
        self.connecting_status = Adw.StatusPage(icon_name="phone-symbolic", vexpand=True)
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=24, halign=Gtk.Align.CENTER)
        box.append(Gtk.Spinner(spinning=True, width_request=32, height_request=32))
        cancel = Gtk.Button(label=_("Cancel"))
        cancel.add_css_class("pill")
        cancel.connect("clicked", lambda _b: self.disconnect())
        box.append(cancel)
        self.connecting_status.set_child(box)
        return self.connecting_status

    def _build_streaming_page(self) -> Gtk.Widget:
        self.picture = Gtk.Picture(content_fit=Gtk.ContentFit.CONTAIN, hexpand=True, vexpand=True)
        frame = Gtk.Box(css_classes=["preview"])
        frame.append(self.picture)
        css = Gtk.CssProvider()
        css.load_from_string(".preview { background: black; }")
        Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)

        self.streaming_title = Gtk.Label(xalign=0, css_classes=["heading"], ellipsize=3)
        self.streaming_hint = Gtk.Label(xalign=0, wrap=True, css_classes=["dim-label"])
        labels = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2, hexpand=True, valign=Gtk.Align.CENTER)
        labels.append(self.streaming_title)
        labels.append(self.streaming_hint)

        switch = Gtk.Button(label=_("Switch Camera"), valign=Gtk.Align.CENTER)
        switch.connect("clicked", lambda _b: self._switch_camera())
        stop = Gtk.Button(label=_("Disconnect"), valign=Gtk.Align.CENTER)
        stop.add_css_class("destructive-action")
        stop.connect("clicked", lambda _b: self.disconnect())

        bar = Gtk.Box(spacing=12, margin_start=18, margin_end=18, margin_top=12, margin_bottom=12)
        bar.append(labels)
        bar.append(switch)
        bar.append(stop)

        page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        page.append(frame)
        page.append(bar)
        self.facing = "front"
        return page

    # Virtual camera

    def refresh_camera_state(self) -> None:
        camera = virtualcam.find_camera()
        self.camera = camera if camera and camera.writable else None
        if camera and not camera.writable:
            self._banner(_("Your user can’t write to the virtual camera."), _("Details"), "permission")
        elif camera:
            self.banner.set_revealed(False)
        elif virtualcam.module_installed():
            self._banner(_("Set up the virtual camera so other apps can use your phone."), _("Set Up"), "setup")
        else:
            self._banner(_("The virtual camera driver (v4l2loopback) isn’t installed."), _("How to Install"), "install")

    def _banner(self, title: str, button: str, kind: str) -> None:
        self.banner.set_title(title)
        self.banner.set_button_label(button)
        self.banner_kind = kind
        self.banner.set_revealed(True)

    def _on_banner_button(self, _banner) -> None:
        if self.banner_kind == "setup":
            self._run_camera_helper(remove=False)
        elif self.banner_kind == "install":
            self._show_install_help()
        else:
            self._alert(
                _("No Permission"),
                _(
                    "Beamcam can’t write to {path}. Add your user to the “video” group, then log out and back in:"
                ).format(path=virtualcam.find_camera().path)
                + "\n\nsudo usermod -aG video $USER",
            )

    def _run_camera_helper(self, remove: bool) -> None:
        self.banner.set_sensitive(False)

        def work() -> None:
            ok, error = virtualcam.run_helper(remove=remove)
            GLib.idle_add(done, ok, error)

        def done(ok: bool, error: str) -> None:
            self.banner.set_sensitive(True)
            self.refresh_camera_state()
            if ok:
                self.toast(_("Virtual camera removed.") if remove else _("Virtual camera is ready."))
            elif error:
                guide = virtualcam.HELPER_GUIDES.get(error)
                self._alert(_("Couldn’t Change the Virtual Camera"), _(error), _(guide) if guide else None)

        threading.Thread(target=work, daemon=True).start()

    # Updates

    def _build_update_bar(self) -> Gtk.Widget:
        label = Gtk.Label(
            label=_(
                "Look for new versions of Beamcam? Your computer then also asks Beamcam’s download page for "
                "them when it looks for its other updates."
            ),
            wrap=True,
            xalign=0,
            hexpand=True,
        )
        no = Gtk.Button(label=_("No"), valign=Gtk.Align.CENTER)
        no.connect("clicked", lambda _b: self._answer_updates(False))
        yes = Gtk.Button(label=_("Yes"), valign=Gtk.Align.CENTER, css_classes=["suggested-action"])
        yes.connect("clicked", lambda _b: self._answer_updates(True))
        box = Gtk.Box(spacing=12, css_classes=["update-bar"])
        box.append(label)
        box.append(no)
        box.append(yes)
        css = Gtk.CssProvider()
        css.load_from_string(".update-bar { background: alpha(@accent_bg_color, 0.15); padding: 8px 12px; }")
        Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        return Gtk.Revealer(child=box, reveal_child=False)

    def _render_updates(self) -> None:
        on = updates.turned_on()
        self.update_bar.set_reveal_child(updates.should_ask(updates.available(), on, self.config.check_updates))
        if self.updates_action is not None:
            self.updates_action.set_state(GLib.Variant.new_boolean(on))

    def _answer_updates(self, yes: bool) -> None:
        if yes:
            self._turn_updates(True)
            return
        self.config.check_updates = False
        self.config.save()
        self._render_updates()

    def _turn_updates(self, on: bool) -> None:
        self.update_bar.set_sensitive(False)
        if self.updates_action is not None:
            self.updates_action.set_enabled(False)

        def work() -> None:
            ok, error = updates.turn(on)
            GLib.idle_add(done, ok, error)

        def done(ok: bool, error: str) -> None:
            self.update_bar.set_sensitive(True)
            if self.updates_action is not None:
                self.updates_action.set_enabled(True)
            if ok:
                self.config.check_updates = on
                self.config.save()
                self.toast(
                    _("Done. New versions now come with your updates.") if on
                    else _("Beamcam no longer looks for new versions.")
                )
            elif error:
                self._alert(_("Couldn’t Turn On Updates") if on else _("Couldn’t Turn Off Updates"), _(error))
            self._render_updates()

        threading.Thread(target=work, daemon=True).start()

    def _show_install_help(self) -> None:
        command = virtualcam.install_command()
        body = (
            _("Beamcam needs the v4l2loopback driver to create a camera other apps can use.")
            + " "
            + (_("Install it by running this in a terminal, then restart your computer:") if command else
               _("Install the “v4l2loopback” package with your distribution’s software tool, then restart your computer."))
        )
        dialog = Adw.AlertDialog(heading=_("Install the Virtual Camera Driver"), body=body)
        if command:
            label = Gtk.Label(label=command, selectable=True, wrap=True, css_classes=["monospace", "card"])
            label.set_margin_top(6)
            for side in ("start", "end", "bottom"):
                getattr(label, f"set_margin_{side}")(6)
            dialog.set_extra_child(label)
            dialog.add_response("copy", _("Copy Command"))
        dialog.add_response("check", _("Check Again"))
        dialog.add_response("close", _("Close"))
        dialog.set_default_response("check")

        def on_response(_dialog, response: str) -> None:
            if response == "copy" and command:
                self.get_clipboard().set(command)
                self.toast(_("Command copied."))
            self.refresh_camera_state()

        dialog.connect("response", on_response)
        dialog.present(self)

    def _show_paired_phones(self) -> None:
        dialog = Adw.Dialog(title=_("Paired Phones"), content_width=440, content_height=420)

        def forget(phones: list[PairedPhone], message: str) -> None:
            target = self.reconnector.target
            busy = self.controller is not None or self.reconnector.reconnecting
            if busy and target is not None and any(p.phone_id == target.phone_id for p in phones):
                self.disconnect()
            for phone in phones:
                self.config.forget(phone.fingerprint)
            self._render_phones()
            self.toast(message)
            render()

        def render() -> None:
            phones = self.config.paired_phones()
            view = Adw.ToolbarView()
            view.add_top_bar(Adw.HeaderBar())
            if not phones:
                view.set_content(
                    Adw.StatusPage(
                        icon_name="phone-symbolic",
                        title=_("No Paired Phones"),
                        description=_("Phones you connect to show up here."),
                    )
                )
                dialog.set_child(view)
                return
            page = Adw.PreferencesPage()
            group = Adw.PreferencesGroup(
                description=_(
                    "These phones let this computer in without asking. If you forget one, click Connect "
                    "and tap Allow on the phone to use it again."
                )
            )
            for phone in phones:
                row = Adw.ActionRow(title=GLib.markup_escape_text(phone.name), subtitle=_last_connected(phone.last_connected))
                row.add_prefix(Gtk.Image(icon_name="phone-symbolic"))
                button = Gtk.Button(label=_("Forget"), valign=Gtk.Align.CENTER, css_classes=["flat"])
                button.connect("clicked", lambda _b, p=phone: forget([p], _("“{name}” forgotten.").format(name=p.name)))
                row.add_suffix(button)
                group.add(row)
            page.add(group)
            if len(phones) > 1:
                all_group = Adw.PreferencesGroup()
                button = Gtk.Button(label=_("Forget All"), halign=Gtk.Align.CENTER, css_classes=["destructive-action", "pill"])
                button.connect("clicked", lambda _b: forget(phones, _("Paired phones forgotten.")))
                all_group.add(button)
                page.add(all_group)
            view.set_content(page)
            dialog.set_child(view)

        render()
        dialog.present(self)

    def _choose_language(self) -> None:
        dialog = Adw.AlertDialog(
            heading=_("Language"),
            body=_("Beamcam restarts to switch the language. A running stream stops."),
        )
        system = i18n.LANGUAGES[i18n.system_language()]
        options = [(None, _("Same as this computer ({language})").format(language=system))]
        options += list(i18n.LANGUAGES.items())
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        group = None
        buttons = []
        for code, label in options:
            button = Gtk.CheckButton(label=label, group=group, active=code == self.config.language)
            group = group or button
            buttons.append((code, button))
            box.append(button)
        dialog.set_extra_child(box)
        dialog.add_response("cancel", _("Cancel"))
        dialog.add_response("restart", _("Restart Beamcam"))
        dialog.set_response_appearance("restart", Adw.ResponseAppearance.SUGGESTED)
        dialog.set_default_response("restart")

        def on_response(_dialog, response: str) -> None:
            chosen = next(code for code, button in buttons if button.get_active())
            if response != "restart" or chosen == self.config.language:
                return
            self.config.language = chosen
            self.config.save()
            self._restart()

        dialog.connect("response", on_response)
        dialog.present(self)

    def _restart(self) -> None:
        """A new process, so GTK's own texts switch language too. Sockets close on exec."""
        self._on_close(self)
        try:
            os.execv(sys.executable, [sys.executable, "-m", "beamcam"])
        except OSError as error:
            log.warning("restart failed: %s", error)
            self.toast(_("Close and open Beamcam to use the new language."))

    def _confirm_remove_camera(self) -> None:
        dialog = Adw.AlertDialog(
            heading=_("Remove the Virtual Camera?"),
            body=_(
                "Other apps will no longer see the “Beamcam” camera, and it won’t come back after a restart. "
                "You can set it up again at any time."
            ),
        )
        dialog.add_response("cancel", _("Cancel"))
        dialog.add_response("remove", _("Remove"))
        dialog.set_response_appearance("remove", Adw.ResponseAppearance.DESTRUCTIVE)

        def on_response(_dialog, response: str) -> None:
            if response == "remove":
                self.disconnect()
                self._run_camera_helper(remove=True)

        dialog.connect("response", on_response)
        dialog.present(self)

    # Discovery

    def _on_phones(self, phones: list[Phone]) -> bool:
        self.phones = phones
        self._render_phones()
        if self.reconnector.phones(phones) and self.reconnect_source:
            # The phone is back at a new address: no need to wait for the timer.
            GLib.source_remove(self.reconnect_source)
            self._reconnect()
        last = self.config.last_phone_id
        if self.controller is None and self.auto_connect_allowed and last and self.config.is_paired(last):
            remembered = next((p for p in phones if p.id == last), None)
            if remembered:
                self.connect_to(remembered.host, remembered.port, remembered.name, remembered.id, user=False)
        return False

    def _render_phones(self) -> None:
        while (row := self.phone_list.get_first_child()) is not None:
            self.phone_list.remove(row)
        for phone in self.phones:
            subtitle = _("Paired · {address}").format(address=phone.host) if self.config.is_paired(phone.id) else phone.host
            row = Adw.ActionRow(title=GLib.markup_escape_text(phone.name), subtitle=subtitle, activatable=True)
            row.add_prefix(Gtk.Image(icon_name="phone-symbolic"))
            button = Gtk.Button(label=_("Connect"), valign=Gtk.Align.CENTER, css_classes=["suggested-action"])
            button.connect("clicked", lambda _b, p=phone: self.connect_to(p.host, p.port, p.name, p.id))
            row.add_suffix(button)
            row.set_activatable_widget(button)
            self.phone_list.append(row)
        found = bool(self.phones)
        self.phone_list.set_visible(found)
        self.searching_spinner.set_visible(not found)
        if found:
            self.phones_status.set_title(_("Choose Your Phone"))
            self.phones_status.set_description(None)
        else:
            self.phones_status.set_title(_("Looking for Your Phone…"))
            self.phones_status.set_description(
                _("Open <b>Beamcam</b> on your Android phone.")
                + "\n"
                + _("Your phone and this computer need to be on the same Wi-Fi.")
            )

    # Connecting and streaming

    def _ask_address(self) -> None:
        dialog = Adw.AlertDialog(
            heading=_("Connect by Address"),
            body=_("Type the address shown in the Beamcam app on your phone."),
        )
        entry = Gtk.Entry(placeholder_text="192.168.1.23", activates_default=True, text=self.config.last_address or "")
        dialog.set_extra_child(entry)
        dialog.add_response("cancel", _("Cancel"))
        dialog.add_response("connect", _("Connect"))
        dialog.set_response_appearance("connect", Adw.ResponseAppearance.SUGGESTED)
        dialog.set_default_response("connect")

        def on_response(_dialog, response: str) -> None:
            if response != "connect":
                return
            text = entry.get_text()
            try:
                host, port = parse_address(text)
            except ValueError:
                self.toast(_("That doesn’t look like an address. It should look like {example}").format(example="192.168.1.23"))
                return
            self.config.last_address = text.strip()
            self.config.save()
            self.connect_to(host, port, host, None)

        dialog.connect("response", on_response)
        dialog.present(self)

    def connect_to(
        self, host: str, port: int, name: str, phone_id: str | None, reconnecting: bool = False, user: bool = True
    ) -> None:
        if self.controller is not None:
            return
        self.auto_connect_allowed = False
        if not reconnecting:
            self.reconnector.connecting(Target(host, port, name, phone_id), user=user)
        self.refresh_camera_state()
        title = _("Reconnecting to {name}…") if reconnecting else _("Connecting to {name}…")
        self.connecting_status.set_title(title.format(name=name))
        self.connecting_status.set_description(None)
        self.stack.set_visible_child_name("connecting")
        device = self.camera.path if self.camera else None
        self.controller = Controller(
            host,
            port,
            computer_name(),
            device,
            self,
            self.config,
            allow_pairing=self.reconnector.pairing_allowed,
            preview=True,
        )
        self.controller.start()

    def disconnect(self) -> None:
        self.reconnector.cancel()
        if self.reconnect_source:
            GLib.source_remove(self.reconnect_source)
            self.reconnect_source = 0
            self._show_phones()
        if self.controller is not None:
            self.controller.stop()

    def _switch_camera(self) -> None:
        if self.controller is None:
            return
        self.facing = "back" if self.facing == "front" else "front"
        self.controller.set_camera(self.facing)

    # ControllerEvents (main thread)

    def on_pending(self, code: str) -> None:
        self.connecting_status.set_title(_("Tap “Allow” on Your Phone"))
        self.connecting_status.set_description(
            _("Your phone is asking whether “{name}” may use its camera.").format(name=GLib.markup_escape_text(computer_name()))
            + "\n"
            + _("It shows the code <b>{code}</b>, the same as here.").format(code=code)
        )

    def on_camera(self, facing: str) -> None:
        self.facing = facing

    def on_streaming(self, info: StreamInfo, pipeline: Pipeline) -> None:
        self.facing = info.facing
        self.reconnector.streaming(info.device_id or None)
        if info.device_id:
            self.config.last_phone_id = info.device_id
            self.config.save()
        self.picture.set_paintable(pipeline.paintable)
        self.streaming_title.set_label(_("Streaming from {name}").format(name=info.device_name))
        if self.camera:
            self.streaming_hint.set_label(
                _("Choose “{camera}” as the camera in your video call, browser or any other app.").format(camera=self.camera.label)
            )
        else:
            self.streaming_hint.set_label(_("Preview only: set up the virtual camera to use your phone in other apps."))
        self.stack.set_visible_child_name("streaming")

    def on_ended(self, reason: str) -> None:
        target = self.reconnector.target
        known_id = target.phone_id if target else None
        changed_phone = reason == UNKNOWN_PHONE and bool(known_id) and self.config.is_paired(known_id)
        self.controller = None
        self.picture.set_paintable(None)
        retry = self.reconnector.ended(reason)
        if retry is not None:
            target, delay = retry
            self.connecting_status.set_title(_("Reconnecting to {name}…").format(name=target.name))
            self.connecting_status.set_description(_("The connection dropped. Trying again…"))
            self.stack.set_visible_child_name("connecting")
            self.browser.refresh()  # find the phone again in case its address changed
            self.reconnect_source = GLib.timeout_add(int(delay * 1000), self._reconnect)
            return
        self._show_phones()
        if changed_phone:
            self._alert(
                _("This Phone Has Changed"),
                _(
                    "If you reinstalled Beamcam on it, click Connect and tap Allow on the phone. "
                    "If you didn’t, don’t connect: someone else may be pretending to be your phone."
                ),
            )
        elif reason != CLOSED:
            self.toast(end_message(reason))

    def _reconnect(self) -> bool:
        self.reconnect_source = 0
        target = self.reconnector.attempting()
        if target is not None:
            self.connect_to(target.host, target.port, target.name, target.phone_id, reconnecting=True)
        return False

    def _show_phones(self) -> None:
        self.stack.set_visible_child_name("phones")
        self.browser.refresh()

    # Misc

    def toast(self, text: str) -> None:
        self.toasts.add_toast(Adw.Toast(title=GLib.markup_escape_text(text), timeout=6))

    def _alert(self, heading: str, body: str, guide: str | None = None) -> None:
        dialog = Adw.AlertDialog(heading=heading, body=body)
        dialog.add_response("ok", _("OK"))
        if guide:
            dialog.add_response("guide", _("Open Guide"))
            dialog.set_default_response("guide")

            def on_response(_dialog: Adw.AlertDialog, response: str) -> None:
                if response == "guide":
                    Gtk.UriLauncher(uri=guide).launch(self, None, None)

            dialog.connect("response", on_response)
        dialog.present(self)

    def _show_about(self) -> None:
        Adw.AboutDialog(
            application_name="Beamcam",
            application_icon=APP_ID,
            version=__version__,
            comments=_("Use your Android phone as a webcam."),
            copyright="© 2026 Beamcam contributors",
            license_type=Gtk.License.GPL_3_0,
            website="https://github.com/JannikHerter/beamcam",
        ).present(self)

    def _on_close(self, _window) -> bool:
        self.browser.stop()
        if self.controller is not None:
            self.controller.stop()
        return False


def run(argv: list[str]) -> int:
    app = Adw.Application(application_id=APP_ID, flags=Gio.ApplicationFlags.DEFAULT_FLAGS)

    def on_activate(application: Adw.Application) -> None:
        window = application.get_active_window() or Window(application)
        window.present()

    app.connect("activate", on_activate)
    return app.run(argv)

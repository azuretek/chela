#!/usr/bin/env python3
"""A stand-in freedesktop notification server, for scripts/test-attention-notify.mjs.

It owns org.freedesktop.Notifications on the session bus it is started on, which
must be a bus the harness owns (CI's dbus-launch bus, or a dbus-run-session), never
a person's desktop session. It records every Notify call as one JSON line on
stdout, exactly as the app sent it, and answers two commands on stdin, so the
harness can click a notification the way a person does:

    click <id>    ActionInvoked(id, "default"), then NotificationClosed(id, 2)
    quit

The first line it prints is {"ready": true} once the name is owned. Only Gio is
needed (python3-gi), so it runs wherever GLib does.
"""
import json
import sys

from gi.repository import Gio, GLib

XML = """
<node>
  <interface name="org.freedesktop.Notifications">
    <method name="GetCapabilities"><arg type="as" direction="out"/></method>
    <method name="GetServerInformation">
      <arg type="s" direction="out"/><arg type="s" direction="out"/>
      <arg type="s" direction="out"/><arg type="s" direction="out"/>
    </method>
    <method name="Notify">
      <arg type="s" direction="in"/><arg type="u" direction="in"/>
      <arg type="s" direction="in"/><arg type="s" direction="in"/>
      <arg type="s" direction="in"/><arg type="as" direction="in"/>
      <arg type="a{sv}" direction="in"/><arg type="i" direction="in"/>
      <arg type="u" direction="out"/>
    </method>
    <method name="CloseNotification"><arg type="u" direction="in"/></method>
    <signal name="ActionInvoked"><arg type="u"/><arg type="s"/></signal>
    <signal name="NotificationClosed"><arg type="u"/><arg type="u"/></signal>
  </interface>
</node>
"""

PATH = "/org/freedesktop/Notifications"
IFACE = "org.freedesktop.Notifications"
state = {"next": 0, "conn": None}


def emit(line):
    sys.stdout.write(json.dumps(line) + "\n")
    sys.stdout.flush()


def hint(value):
    """A hint as JSON: strings and numbers as they are, an image as its shape only."""
    v = value.unpack()
    if isinstance(v, tuple) and len(v) == 7:
        return {"image": True, "width": v[0], "height": v[1]}
    if isinstance(v, (str, int, float, bool)):
        return v
    return str(type(v).__name__)


def signal(name, args):
    state["conn"].emit_signal(None, PATH, IFACE, name, args)


def on_call(_conn, _sender, _path, _iface, method, params, invocation):
    if method == "GetCapabilities":
        invocation.return_value(GLib.Variant("(as)", (["body", "actions", "icon-static", "persistence"],)))
    elif method == "GetServerInformation":
        invocation.return_value(GLib.Variant("(ssss)", ("stand-in", "test", "1", "1.2")))
    elif method == "Notify":
        app_name, replaces, icon, summary, body, actions, hints, timeout = params.unpack()
        state["next"] += 1
        nid = replaces or state["next"]
        raw = params.get_child_value(6)
        emit({
            "notify": nid, "app_name": app_name, "replaces_id": replaces, "app_icon": icon,
            "summary": summary, "body": body, "actions": list(actions), "timeout": timeout,
            "hints": {raw.get_child_value(i).get_child_value(0).get_string():
                      hint(raw.get_child_value(i).get_child_value(1).get_variant())
                      for i in range(raw.n_children())},
        })
        invocation.return_value(GLib.Variant("(u)", (nid,)))
    elif method == "CloseNotification":
        (nid,) = params.unpack()
        emit({"closed_by_app": nid})
        signal("NotificationClosed", GLib.Variant("(uu)", (nid, 3)))
        invocation.return_value(None)


def on_stdin(channel, _cond):
    line = channel.readline()
    if not line:
        loop.quit()
        return False
    parts = line.split()
    if parts[:1] == ["click"] and len(parts) == 2:
        nid = int(parts[1])
        signal("ActionInvoked", GLib.Variant("(us)", (nid, "default")))
        signal("NotificationClosed", GLib.Variant("(uu)", (nid, 2)))
        emit({"clicked": nid})
    elif parts[:1] == ["quit"]:
        loop.quit()
        return False
    return True


def on_bus(conn, _name):
    state["conn"] = conn
    info = Gio.DBusNodeInfo.new_for_xml(XML)
    conn.register_object(PATH, info.interfaces[0], on_call, None, None)


loop = GLib.MainLoop()
Gio.bus_own_name(
    Gio.BusType.SESSION, IFACE, Gio.BusNameOwnerFlags.NONE, on_bus,
    lambda *_: emit({"ready": True}),
    lambda *_: (emit({"ready": False, "error": "could not own " + IFACE}), loop.quit()),
)
GLib.io_add_watch(GLib.IOChannel.unix_new(sys.stdin.fileno()), GLib.IO_IN | GLib.IO_HUP, on_stdin)
loop.run()

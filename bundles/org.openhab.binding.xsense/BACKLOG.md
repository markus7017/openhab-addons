# X-Sense Binding — Backlog

Future work and open verification items, tracked here until an upstream PR/repo exists and this can
move to GitHub issues.

## Planned phases

- **MQTT/WSS live updates**: subscribe to AWS IoT device shadows over MQTT/WSS instead of REST
  polling only. Reuse the existing `updateFromInventory(...)` entry points on each handler level
  rather than adding a parallel state-update path.
- **WiFi-direct devices** (`*-WX` models): these bypass the SBS50 base station and talk to the cloud
  directly; current handler/discovery model assumes a station parent.
- **Alarm history channels**: expose historical alarm events, not just current status.
- **Thermo-hygrometer on-demand reporting**: verify/implement `2nd_apptempdata`-style on-demand
  refresh for STH51 if it doesn't already flow through passively.
- **Keypad / security devices / cameras**: evaluate whether these fit the existing thing model or
  need their own bridge/thing types.
- **Local API**: revisit if X-Sense ever exposes one; none exists today (cloud-only).

## Verification items (need a live account / real hardware)

- Confirm bizCode 102007 and 103007 payload shapes against a real account; capture JSON for
  additional DTO tests.
- Verify `batInfo` (battery) scale semantics against real hardware readings.
- Verify whether STH (thermo-hygrometer) data flows without an explicit `2nd_apptempdata` request,
  or whether that request needs to be sent explicitly.

## Known, accepted tradeoffs

- **XSense Manager has no authentication** (`/xsense/manager`) — same precedent as ShellyManager in
  this codebase. Worth flagging explicitly in the PR/announcement so it's a conscious tradeoff, not
  a surprise to reviewers.
- **XSense Manager scope is deliberately narrow**: overview + rescan/reconnect only. Further actions
  (e.g. station reboot) are deferred to the MQTT/WSS phase, once there's a live channel to act on
  rather than just REST polling.

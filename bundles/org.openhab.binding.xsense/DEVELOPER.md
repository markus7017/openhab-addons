# Developer Guide

This document helps you get productive on the X-Sense binding and submit a good pull request.
It is guidance, not a full code reference — read the code and `README.md` for details.

## Architecture in One Minute

```text
Bridge xsense:account   (email, password)        — cloud session, owns the API client
 └─ Bridge xsense:home     (houseId)              — a home/house of the account
     └─ Bridge xsense:station  (stationSn)        — SBS50 base station
         └─ Thing xsense:smoke | co | smokeco | heat | water | thermohygro
                  | listener | driveway | mailbox | door | motion | strobe | keypad  (deviceSn)
```

- `internal/api` — cloud client (`XSenseApiClient`), Cognito SRP auth (`XSenseCognitoSrp`), DTOs.
- `internal/config` — thing/binding configuration classes.
- `internal/handler` — one handler per thing level; `XSensePath` (hierarchy path/unique id) and
  `XSenseChannelLabeler` (dynamic channel labels) are shared helpers.
- `internal/discovery` — cloud discovery service.
- `internal/manager` — the XSense Manager web view.

Data flows one way, top to bottom: the account handler polls the cloud, builds an inventory
snapshot, and calls `updateFromInventory(...)` on each home handler, which does the same for its
stations, which do the same for their sensors. Every handler's `updateFromInventory` is the single
place that applies inventory data to that thing — a future live-update (MQTT/WSS) phase is
expected to reuse the same entry points rather than adding a parallel path.

## Adding a New Sensor Model

Most new models are just a mapping addition:

1. Add the model code to `DEVICE_TYPE_TO_THING_TYPE` in `XSenseBindingConstants` if it fits an
   existing thing type (smoke/co/smokeco/heat/water/thermohygro or one of the security types
   listener/driveway/mailbox/door/motion/strobe/keypad).
1. If it needs a genuinely new thing type, add a `<thing-type>` in `thing-types.xml` (reuse the
   existing `<channel-group>` types where the channels match), a config class if it needs specific
   parameters, and register it in `XSenseHandlerFactory` and `XSenseBindingConstants`.
1. Regenerate i18n: `mvn i18n:generate-default-translations`, then add any thing-status keys the
   handler references (see the existing `offline.*` keys).
1. Add a DTO test with a real (or representative) JSON payload for the model.

## Adding a New Channel

1. Add the `<channel-type>` (and a `<channel-group-type>` if it's a new logical group) to
   `thing-types.xml`. Reuse an existing group across thing types where the semantics match — don't
   duplicate a group definition per thing type.
1. Regenerate i18n and check the label/description look right in the generated `.properties`.
1. Publish the value from the owning handler via the per-handler `updateChannel()` dedup cache —
   never call `updateState()` directly (see any handler for the pattern).
1. If the channel needs a stable semantic tag, verify it exists in the openHAB 5.x vocabulary
   before using it (`grep` the `org.openhab.core.semantics` jar, see `oh-generic` skill notes) —
   several plausible-looking tags (`CODetector`, `RFPower`) don't exist.

## Adding Discovery for a New Level

Follow the existing progressive pattern in `XSenseCloudDiscoveryService`: a level is only published
once its parent thing already exists in the registry, and every poll re-publishes all levels whose
parent exists. Don't skip this — flat "publish everything at once" discovery breaks the bridge
approval flow.

## Manual Configuration

Every thing can also be created via a `.things` file — the handlers only depend on
`getConfigAs()`, not on discovery. Keep this working: don't introduce state that only gets
initialized from a discovery result. See the README's `.things` example.

## Testing Conventions

Standard openHAB rules apply (see the `oh-generic` skill for full detail): no Javadoc in test
classes, camelCase test method names, no raw `RuntimeException`, `assertNotNull` after
`gson.fromJson()`. Prefer small, focused test classes per production class over one giant test
class.

## Code Quality and Long-Term Maintainability

- Keep classes under roughly 1000 lines; split by responsibility (e.g. this binding separates
  `api`, `config`, `handler`, `discovery`, `manager`) rather than growing one file.
- When fixing a bug or adding a feature, it's fine — and encouraged — to clean up the directly
  related code you're already touching (extract a confusing block, fix a stale comment, tighten a
  null check). Don't turn the change into an unrelated rewrite of code you didn't otherwise need to
  touch; that hides the actual fix in review and risks regressions in code nobody asked to change.
  This is how the codebase improves over time without ever needing a big-bang refactor.
- Thread safety matters where handlers genuinely share state across threads (scheduler callbacks,
  discovery, dispose vs. in-flight work) — see the account handler's `disposed` flag and volatile
  fields for the pattern. Don't add `synchronized`/`volatile` defensively where nothing is actually
  shared; it adds cost and noise without a benefit.
- See the `oh-generic` skill's binding lifecycle guide for the full policy this project follows
  across binding creation, review, and maintenance.

## Before You Push

1. `mvn spotless:apply`
1. `mvn clean install` — must be clean: no compiler warnings, no PMD/checkstyle/SpotBugs findings,
   all tests passing.
1. Skim the diff for direct field dereferences on `@Nullable` DTO fields without a null check or
   `XSenseDtoUtil` fallback.
1. Update `README.md` if you changed the thing/channel model or configuration.

## Commits and Pull Requests

- `git commit -s` (DCO), never an AI co-author trailer.
- Group changes into a small number of logically coherent commits from a reviewer's point of
  view (e.g. "add feature X" + "add tests for X", not one commit per file). See the `oh-generic`
  skill's binding lifecycle guide for the full commit/PR/review process, including how to extend
  an existing PR without invalidating reviewer progress.
- Once a PR is open, keep its description current: scope, what changed, what it fixes — written
  for a reviewer coming in cold, not a changelog of your commits. If the PR closes an issue, add a
  comment on the issue linking back to the PR ("Addressed in PR #NNN").

## Getting Unstuck

Open questions and protocol details (bizCodes, MQTT topics, device model list) live in the
`oh-xsense` skill's `protocol.md` and `devices.md` if you have access to it, and in the reference
implementations linked from `architecture.md`. When in doubt about scope or a breaking change, ask
before implementing rather than guessing.

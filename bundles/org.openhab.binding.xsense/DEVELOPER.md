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

- `internal/api` — cloud client (`XSenseApiClient`), Cognito SRP auth (`XSenseCognitoSrp`), pure-Java
  AWS SigV4 signer (`XSenseAwsSigV4`), device-shadow request builder (`XSenseShadowRequests`),
  sensor states of the station shadow (`XSenseStationShadow`), DTOs.
- `internal/config` — thing/binding configuration classes.
- `internal/handler` — one handler per thing level; `XSensePath` (hierarchy path/unique id) and
  `XSenseChannelLabeler` (dynamic channel labels) are shared helpers.
- `internal/discovery` — cloud discovery service.
- `internal/mqtt` — client for the local MQTT output of the base stations.
- `internal/manager` — the X-Sense Manager web view.

Data flows one way, top to bottom: the account handler polls the cloud, builds an inventory
snapshot, and calls `updateFromInventory(...)` on each home handler, which does the same for its
stations, which do the same for their sensors. Every handler's `updateFromInventory` is the single
place that applies inventory data to that thing — the live updates (MQTT/WSS) reuse the same entry
points rather than adding a parallel path.

## Cloud Connection Design

The binding uses the X-Sense cloud, a thin layer over AWS services.
The local MQTT output of the SBS50 is independent of it: `XSenseLocalMqttClient` subscribes to the topics of the configured `smoke` and `co` things and the account handler passes the states to `XSenseSensorHandler.updateLocalState(...)`.
Per detector `<node>` = `SBS50<stationSn>_<deviceSn>`: `homeassistant/binary_sensor/<node>/<node>_online/state`, `..._smokealarm/state` and `..._smokefault/state` or `..._coalarm/state` and `..._cofault/state` (JSON `{"status":...}`), for `co` also `homeassistant/sensor/<node>/<node>_co_ppm/state` (plain number); per station `xsense/sbs50/SBS50<stationSn>/availability`.
The MQTT transport does not tell retained messages from live ones, so the client does not trust the first "Cleared" or "Online" of a connection, and uses a CO level only from a repeated report.
A report counts as repeated if its status changed, if it arrives at least 60 seconds after the previous one, or if it arrives at least 3 seconds after the report request of the connection was confirmed.
With `requestLocalReports` (default off) the client publishes `online` to `homeassistant/status` (QoS 1, not retained) whenever the transport reports the connection, which it does only after restoring all subscriptions.
The broker sends the retained messages of a subscription before the PUBACK of the later request, but Paho delivers incoming messages and completed tokens on separate queues, so the PUBACK may overtake retained messages still queued.
The client therefore records when the request completed and treats reports of those topics as live only after a grace period of 3 seconds (`XSENSE_MQTT_REQUEST_GRACE_SEC`); a report the station repeats within it counts as retained.
Topics subscribed after the connect are excluded, because their retained message may arrive even later, and so are the topics of a base station that went offline during the connection.
Whether the SBS50 reacts to the birth message is not verified; without a reaction the rules above apply unchanged.
The fault states (`Fault`/`Normal`) follow the rules of the alarm (`Detected`/`Cleared`) and only feed `alarm#smokeFault`/`alarm#coFault`, the cloud does not provide them.
`XSenseCombinedAlarm` decides between the local and the cloud alarm; a current local CO level takes precedence over the cloud one.

The parts of the cloud interface:

1. **Cognito SRP** turns email and password into access, id and refresh tokens.
1. **REST gateway** (`https://api.x-sense-iot.com/app`) provides the inventory and temporary AWS credentials.
1. **AWS IoT device shadows** (`https://{mqttRegion}.x-sense-iot.com`) provide the live states and accept the arm/disarm and mute commands.
1. **AWS IoT MQTT over WSS** pushes live states between the polls.

### Authentication (AWS Cognito, SRP)

- Client id and user pool id are fetched from the REST gateway with an unauthenticated call (`bizCode 101001`).
  There are separate app registrations for iOS and Android, the binding uses the Android one.
- `XSenseCognitoSrp` implements the `USER_SRP_AUTH` flow against `https://cognito-idp.us-east-1.amazonaws.com` in pure Java, following the `warrant`/`pycognito` implementations.
  This avoids the large dependency tree of the AWS SDK.
- The access token is valid for about one hour and is refreshed with `REFRESH_TOKEN_AUTH`.
  The `SECRET_HASH` is `Base64(HMAC-SHA256(secret, username + clientId))`, where `username` is the `USER_ID_FOR_SRP` value of the login, not the email address.

### REST API

- Every request is a `POST` to the same URL; the `bizCode` field of the JSON body selects the operation.
- The `mac` field is an MD5 hash over the values of the request fields and a shared secret, not a network address.
  It depends on the order of the fields, so `XSenseApiClient` builds them in the order of the reference implementations.
- The inventory is read top-down: houses (`bizCode 102007`, including the `mqttRegion` of the house), then the stations with their devices per house.

### Device Shadows and AWS SigV4

Live states and commands use named shadows of the station, for example:

```text
https://{mqttRegion}.x-sense-iot.com/things/SBS50{stationSn}/shadow?name=2nd_appmode
```

- The requests are signed with AWS Signature Version 4 by `XSenseAwsSigV4`, which is verified against the official AWS test vectors.
- The temporary AWS credentials come from the REST gateway (`bizCode 101003`).
  On 401/403 they are renewed once; if the request is rejected again, the IAM policy probably does not cover this shadow.
- Response bodies of shadow requests must not be logged.

**Commands:** `XSenseShadowRequests` builds the desired state for the safe mode of a station and for muting a device, which is sent with a `POST`.
There is no synchronous confirmation, so channels are not updated optimistically but with the next poll.

**Live states:** Every poll reads the shadow `2nd_mainpage` of each online SBS50 with a `GET`.

- `XSenseStationShadow` assigns the records in `state.reported` to the sensors of the station by serial number or id.
  A key naming more than one sensor is ignored, so an alarm can't show up at the wrong sensor.
- `XSenseDeviceState` decodes a record.
  Two records for the same sensor are merged, and the more critical value wins if they contradict each other.
- The result is stored in `Device.state` and applied by `XSenseSensorHandler.updateFromInventory()`.
  `XSENSE_SENSOR_LIVE_CHANNELS` in that class defines the channels per thing type.
- If the shadow can't be read, the inventory is still applied and only the sensor channels change to `UNDEF`.

The combined smoke/CO detectors report a single alarm code, so there are no separate smoke and CO alarm channels.
Thermo-hygrometers report temperature and humidity only while the values are requested with a shadow update, see `XSenseShadowRequests`.

### MQTT over WSS

`XSenseLiveConnection` receives live updates by subscribing to the shadow topics and to `$aws/events/presence/+/{thingName}` on `wss://{mqttServer}/mqtt`, using the same temporary AWS credentials.

The WebSocket handshake is signed with HTTP headers by `XSenseAwsSigV4`.
The X-Sense app uses a presigned URL instead, but the HiveMQ client encodes the percent signs of the query string again and the cloud rejects the handshake with HTTP 403.

The MQTT transport of openHAB core can't be used, because `MqttBrokerConnection` doesn't support additional headers.

## Adding a New Sensor Model

Most new models are just a mapping addition:

1. Add the model code to `DEVICE_TYPE_TO_THING_TYPE` in `XSenseBindingConstants` if it fits an
   existing thing type (smoke/co/smokeco/heat/water/thermohygro or one of the security types
   listener/driveway/mailbox/door/motion/strobe/keypad).
1. If it needs a genuinely new thing type, add a `<thing-type>` in `OH-INF/thing/sensors.xml`
   (reuse the shared `<channel-group>` types from `channels.xml` where the channels match), a config class if it needs specific
   parameters, and register it in `XSenseHandlerFactory` and `XSenseBindingConstants`.
1. Regenerate i18n: `mvn i18n:generate-default-translations`, then add any thing-status keys the
   handler references (see the existing `offline.*` keys).
1. Live states need an entry in `XSENSE_SENSOR_LIVE_CHANNELS` of `XSenseSensorHandler`, muting needs one in `XSENSE_REQUEST_MUTE_DEFINITIONS` of `XSenseShadowRequests`.
1. Add a DTO test with a real (or representative) JSON payload for the model.

## Adding a New Channel

1. Add the `<channel-type>` (and a `<channel-group-type>` if it's a new logical group) to
   `OH-INF/thing/channels.xml` and reference the group from the thing types in `home.xml`,
   `station.xml` or `sensors.xml`. Only add a channel together with the code that populates it —
   declared but never updated channels confuse users. Reuse an existing group across thing types where the semantics match — don't
   duplicate a group definition per thing type.
1. Regenerate i18n and check the label/description look right in the generated `.properties`.
1. Publish the value from the owning handler via its `updateChannel()` method, backed by the shared
   `XSenseChannelState` dedup cache — never call `updateState()` directly (see any handler for the
   pattern).
1. If the channel needs a stable semantic tag, verify it exists in the openHAB 5.x vocabulary
   before using it (`grep` the `org.openhab.core.semantics` jar, see the [semantic tags documentation](https://www.openhab.org/docs/concepts/items.html#semantic-model)) —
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

Standard openHAB rules apply (see the [coding guidelines](https://www.openhab.org/docs/developer/guidelines.html)): no Javadoc in test
classes, camelCase test method names, no raw `RuntimeException`, `assertNotNull` after
`gson.fromJson()`. Prefer small, focused test classes per production class over one giant test
class.

## Code Quality

- Keep classes under roughly 1000 lines and split them by responsibility (`api`, `config`, `handler`, `discovery`, `manager`).
- Clean up code directly related to your change, but don't mix in unrelated rewrites, they hide the actual change in the review.
- Use `synchronized`/`volatile` only where state is shared between threads (scheduler callbacks, discovery, dispose during running requests).
  The `disposed` flag of the account handler shows the pattern.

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
  view (e.g. "add feature X" + "add tests for X", not one commit per file). See
  [CONTRIBUTING.md](../../CONTRIBUTING.md) for the full commit and pull request process.
- Once a PR is open, keep its description current: scope, what changed, what it fixes — written
  for a reviewer coming in cold, not a changelog of your commits. If the PR closes an issue, add a
  comment on the issue linking back to the PR ("Addressed in PR #NNN").

## Getting Unstuck

Protocol details (bizCodes, MQTT topics, device model list) are best looked up in the reference
implementations [python-xsense](https://github.com/theosnel/python-xsense) (`docs/protocol.rst`,
`docs/code-list.txt`) and the Home Assistant integration
[ha-xsense-component_test](https://github.com/Jarnsen/ha-xsense-component_test). When in doubt about scope or a breaking change, ask
before implementing rather than guessing.

# X-Sense Binding

This binding integrates [X-Sense](https://www.x-sense.com) home safety devices into openHAB: smoke detectors, carbon monoxide (CO) detectors, heat alarms, water leak sensors, thermo-hygrometers and security accessories (alarm listeners, driveway and mailbox alarms, door/window and motion sensors, strobe lights and keypads).
Sensors are connected through the X-Sense SBS50 Base Station, which links the battery powered sensors via a proprietary RF protocol and connects to the network via 2.4 GHz Wi-Fi.
The base station can be armed and disarmed through the binding (see [Arming and Disarming](#arming-and-disarming)).

## Scope and Cloud Usage

The X-Sense system does not provide a documented local API.
Communication is therefore performed through the X-Sense cloud services using the credentials of your X-Sense account.
The binding polls the device inventory via the cloud REST API: homes, base stations and sensors, their names, models, rooms and the online state of the base stations.
Alarm states and sensor values (smoke/CO/heat/water alarm, CO level, temperature, humidity, door/motion state, battery, signal strength) are not part of this inventory; they will be added together with the cloud's real-time (MQTT) interface in a follow-up release.
All cloud communication uses HTTPS.
A future version may add local communication once a local API becomes available.

The binding maps the X-Sense cloud data model to a four level thing hierarchy: `account` → `home` → `station` → sensor.
Multiple accounts, multiple homes per account, multiple base stations per home and multiple sensors per station are supported.

## Getting Started

1. In the X-Sense app, make sure the base station is running the latest firmware.
1. In the X-Sense app, open the base station's settings and enable **Connect with Home Assistant**.
   This unlocks the cloud data access used by third-party integrations.
1. Create a dedicated X-Sense cloud account for openHAB and share your home with it in the X-Sense app, rather than reusing your primary account.
1. In openHAB, add an `account` bridge thing with that account's email and password.
1. Once the `account` bridge is online, your home appears in the inbox — add it.
1. Adding the `home` thing surfaces its base stations together with their smoke/water sensors — add the `station` first, then the sensors.

## Binding Configuration

The binding configuration (Settings → Add-on Settings → X-Sense Binding) provides defaults for all accounts:

| Name            | Type    | Description                                                           | Default |
|-----------------|---------|-----------------------------------------------------------------------|---------|
| refreshInterval | integer | Default interval in seconds for polling the device inventory (min 30) | 300     |

Account things inherit this value unless they configure their own interval.

## Supported Things

| Thing Type UID     | Type   | Description                                        |
|--------------------|--------|----------------------------------------------------|
| xsense:account     | Bridge | Represents your X-Sense account (cloud connection) |
| xsense:home        | Bridge | A home (house) registered in the account           |
| xsense:station     | Bridge | X-Sense SBS50 Base Station                         |
| xsense:smoke       | Thing  | Smoke detector (e.g. XS01-M, XS0B-MR, XS0D-MR)     |
| xsense:co          | Thing  | Carbon monoxide detector (e.g. XC01-M)             |
| xsense:smokeco     | Thing  | Combined smoke/CO detector (e.g. SC07-MR, XP0A-MR) |
| xsense:heat        | Thing  | Heat detector (e.g. XH02-M)                        |
| xsense:water       | Thing  | Water leak detector (e.g. SWS51, SWS54)            |
| xsense:thermohygro | Thing  | Thermo-hygrometer (e.g. STH51, STH0A, STH0B)       |
| xsense:listener    | Thing  | Alarm listener (SAL51, SAL100)                     |
| xsense:driveway    | Thing  | Driveway alarm (SDA51)                             |
| xsense:mailbox     | Thing  | Mailbox alarm (SMA51, SMA11)                       |
| xsense:door        | Thing  | Door/window sensor (SDS0A, SES01)                  |
| xsense:motion      | Thing  | Motion sensor (SMS0A)                              |
| xsense:strobe      | Thing  | Strobe light (SSL51)                               |
| xsense:keypad      | Thing  | Security keypad (SKP0A)                            |

## Discovery

Discovery imports the whole account tree progressively, starting automatically as soon as the `account` bridge goes online (or manually via a scan):

1. Once the `account` bridge is online, all homes of the account appear in the inbox.
1. Once a `home` thing has been added, its base stations and their attached sensors appear.
   Add a `station` before its sensors, since the sensors use the station as their bridge.

Each inventory poll re-publishes all levels whose parent thing already exists, so after approving a thing the next level appears within seconds without a manual rescan.
Unsupported device models are logged on debug level, please report them so support can be added.

## Thing Configuration

### `account` Bridge Configuration

| Name            | Type    | Description                                                   | Default         | Required | Advanced |
|-----------------|---------|---------------------------------------------------------------|-----------------|----------|----------|
| email           | text    | Email address of your X-Sense account                         | N/A             | yes      | no       |
| password        | text    | Password of your X-Sense account                              | N/A             | yes      | no       |
| refreshInterval | integer | Interval in seconds for polling the device inventory (min 30) | binding default | no       | yes      |

### `home` Bridge Configuration

| Name    | Type | Description                                 | Default | Required | Advanced |
|---------|------|---------------------------------------------|---------|----------|----------|
| houseId | text | Identifier of the home in the X-Sense cloud | N/A     | yes      | no       |

### `station` Bridge Configuration

| Name      | Type | Description                       | Default | Required | Advanced |
|-----------|------|-----------------------------------|---------|----------|----------|
| stationSn | text | Serial number of the base station | N/A     | yes      | no       |

### Sensor Thing Configuration

All sensor things (`smoke`, `co`, `smokeco`, `heat`, `water`, `thermohygro`, `listener`, `driveway`, `mailbox`, `door`, `motion`, `strobe`, `keypad`) share the same configuration:

| Name     | Type | Description                 | Default | Required | Advanced |
|----------|------|-----------------------------|---------|----------|----------|
| deviceSn | text | Serial number of the sensor | N/A     | yes      | no       |

### Full Example (`.things` file)

Things can be created through auto-discovery (see above) or manually via a `.things` file.
The `deviceSn`/`stationSn`/`houseId` values are taken from the X-Sense app or from a discovered thing's properties.

```java
Bridge xsense:account:myaccount "My X-Sense Account" [ email="user@example.com", password="secret" ] {
    Bridge home h1a2b3 "My Home" [ houseId="h1a2b3" ] {
        Bridge station sbs50 "Hallway Base Station" [ stationSn="SBS50-1234" ] {
            Thing smoke kitchen "Kitchen Smoke Detector" [ deviceSn="DEV567" ]
            Thing thermohygro living "Living Room Sensor" [ deviceSn="DEV890" ]
            Thing door frontdoor "Front Door Sensor" [ deviceSn="DEV123" ]
            Thing keypad entry "Entry Keypad" [ deviceSn="DEV456" ]
        }
    }
}
```

## Channels

| Channel             | Thing Types                                                                  | Type   | Read/Write | Description                                                                                  | Advanced |
|---------------------|------------------------------------------------------------------------------|--------|------------|----------------------------------------------------------------------------------------------|----------|
| `info#path`         | all except `account`                                                         | String | R          | JSON describing the position of the thing in the account → home → station → sensor hierarchy | yes      |
| `security#safeMode` | `station`                                                                    | String | R/W        | Security mode of the base station: `Disarmed`, `Home` or `Away` (see below)                  | no       |
| `control#mute`      | `smoke`, `co`, `smokeco`, `heat`, `water`, `listener`, `driveway`, `mailbox` | Switch | W          | Mutes an active alarm of the device (momentary, see below)                                   | no       |
| `control#muteAll`   | `home`                                                                       | Switch | W          | Mutes an active alarm on every device below the home (momentary, see below)                  | no       |

Example value of a sensor's `info#path` channel:

```json
{"account":"a03c377df2","home":{"id":"h1","name":"Home"},"station":{"sn":"SN1","name":"Hall"},"device":{"sn":"D1","name":"Kitchen"}}
```

The `account` value is the id of the `account` thing, not the email address.
The thing status reflects the inventory: a home, base station or sensor that is removed in the X-Sense app goes `OFFLINE (GONE)`, and a base station that lost its cloud connection goes `OFFLINE (COMMUNICATION_ERROR)`.

### Arming and Disarming

The `station` thing provides the writable channel `security#safeMode` with three modes matching the X-Sense app:

| Mode     | Meaning                                                   |
|----------|-----------------------------------------------------------|
| Disarmed | Security sensors do not trigger the alarm                 |
| Home     | Perimeter protection (e.g. door/window sensors) is active |
| Away     | Full protection including motion sensors is active        |

Sending one of these values (case-insensitive) to the channel arms or disarms the base station via the X-Sense cloud.
The channel is not updated optimistically: the new mode is confirmed by the next inventory poll, which the binding triggers right after sending the command.
If the cloud rejects the request, a warning is logged and the previous mode remains — the command path uses the same cloud interface as the X-Sense app but is still considered experimental, so please report failures.

Example item and rule:

```java
String Station_SafeMode "Security Mode" { channel="xsense:station:myaccount:h1a2b3:sbs50:security#safeMode" }
```

```javascript
items.getItem("Station_SafeMode").sendCommand("Away");
```

### Muting Alarms

Every sensor thing that supports it provides the writable channel `control#mute`; sending `ON` mutes an active alarm on that device via the X-Sense cloud.
The `home` thing additionally provides `control#muteAll`: sending `ON` cascades a mute request to every mute-capable device below that home (all stations and their sensors).
Devices without a mute mechanism (door/window sensors, motion sensors, keypads, thermo-hygrometers) are silently skipped.
Both channels are momentary: since there is no cloud readback state for "muted", the channel bounces back to `OFF` immediately after the command is sent rather than latching `ON`.
As with arming/disarming, a failed request only logs a warning; the command path mirrors the X-Sense app but is still considered experimental, so please report failures.

Example item:

```java
Switch Home_MuteAll "Mute All Alarms" { channel="xsense:home:myaccount:h1a2b3:control#muteAll" }
```

## X-Sense Manager

The binding provides a built-in status page at `http://<openhab-ip>:8080/xsense/manager` (also available via HTTPS on port 8443).
It shows the full account → home → station → device tree with thing status, core configuration (credentials masked) and the unique id of every entity.
Per account the page offers two actions: **Rescan** (refresh inventory and discovery results) and **Reconnect** (force a new cloud login).

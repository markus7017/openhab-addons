# X-Sense Binding

This binding integrates [X-Sense](https://www.x-sense.com) home safety devices into openHAB.
X-Sense offers smoke detectors, carbon monoxide (CO) detectors, heat alarms, water leak sensors and thermo-hygrometers.
Sensors are connected through the X-Sense SBS50 Base Station, which links the battery powered sensors via a proprietary RF protocol and connects to the network via 2.4 GHz Wi-Fi.

The X-Sense system does not provide a documented local API.
Communication is therefore performed through the X-Sense cloud services using the credentials of your X-Sense account.
A future version may add local communication once a local API becomes available.

## Supported Things

| Thing Type  | Type   | Description                                            |
|-------------|--------|--------------------------------------------------------|
| account     | Bridge | Represents your X-Sense account (cloud connection)     |
| station     | Bridge | X-Sense SBS50 Base Station                             |
| smoke       | Thing  | Smoke detector (e.g. XS01-M, XS0B-MR, XS0D-MR)         |
| co          | Thing  | Carbon monoxide detector (e.g. XC01-M)                 |
| smokeco     | Thing  | Combined smoke/CO detector (e.g. SC07-MR, XP0A-MR)     |
| heat        | Thing  | Heat detector (e.g. XH02-M)                            |
| water       | Thing  | Water leak detector (e.g. SWS51, SWS54)                |
| thermohygro | Thing  | Thermo-hygrometer (e.g. STH51, STH0A, STH0B)           |

## Discovery

After creating and configuring the `account` bridge, the binding discovers all base stations registered in your X-Sense account and adds them to the inbox.
The sensors attached to a base station are discovered once the corresponding `station` thing has been added.
Unsupported device models are logged on debug level, please report them so support can be added.

## Thing Configuration

### `account` Bridge Configuration

| Name            | Type    | Description                                                | Default | Required | Advanced |
|-----------------|---------|------------------------------------------------------------|---------|----------|----------|
| email           | text    | Email address of your X-Sense account                      | N/A     | yes      | no       |
| password        | text    | Password of your X-Sense account                           | N/A     | yes      | no       |
| refreshInterval | integer | Interval in seconds for polling the device inventory (min 30) | 300     | no       | yes      |

### `station` Bridge Configuration

| Name      | Type | Description                       | Default | Required | Advanced |
|-----------|------|-----------------------------------|---------|----------|----------|
| stationSn | text | Serial number of the base station | N/A     | yes      | no       |

### Sensor Thing Configuration

All sensor things (`smoke`, `co`, `smokeco`, `heat`, `water`, `thermohygro`) share the same configuration:

| Name     | Type | Description                 | Default | Required | Advanced |
|----------|------|-----------------------------|---------|----------|----------|
| deviceSn | text | Serial number of the sensor | N/A     | yes      | no       |

## Channels

Live channel states are pushed by the X-Sense cloud and will be filled with the upcoming real-time (MQTT) support.
The channel model is already defined as follows:

| Group   | Channel     | Type               | Access | Things                             | Description                                  |
|---------|-------------|--------------------|--------|------------------------------------|----------------------------------------------|
| device  | battery     | Number             | R      | all sensors                        | Battery level in percent                     |
| device  | lowBattery  | Switch             | R      | all sensors                        | Low battery indication                       |
| device  | signal      | Number             | R      | all sensors                        | RF signal strength to the base station (0-3) |
| alarm   | smoke       | Switch             | R      | smoke, smokeco                     | Smoke alarm active                           |
| alarm   | co          | Switch             | R      | co, smokeco                        | CO alarm active                              |
| alarm   | coPpm       | Number:Dimensionless | R    | co, smokeco                        | Measured CO concentration                    |
| alarm   | water       | Switch             | R      | water                              | Water leak alarm active                      |
| control | mute        | Switch             | R/W    | smoke, co, smokeco, heat, water    | Mute an active alarm                         |
| sensor  | temperature | Number:Temperature | R      | thermohygro                        | Measured temperature                         |
| sensor  | humidity    | Number:Dimensionless | R    | thermohygro                        | Measured relative humidity                   |

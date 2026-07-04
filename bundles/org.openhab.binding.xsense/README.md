# X-Sense Binding

This binding integrates [X-Sense](https://www.x-sense.com) home safety devices into openHAB.
X-Sense offers smoke detectors, carbon monoxide (CO) detectors, heat alarms, water leak sensors and thermo-hygrometers.
Sensors are connected through the X-Sense SBS50 Base Station, which links the battery powered sensors via a proprietary RF protocol and connects to the network via 2.4 GHz Wi-Fi.

The X-Sense system does not provide a documented local API.
Communication is therefore performed through the X-Sense cloud services using the credentials of your X-Sense account.
A future version may add local communication once a local API becomes available.

## Supported Things

| Thing Type | Type   | Description                                                    |
|------------|--------|----------------------------------------------------------------|
| account    | Bridge | Represents your X-Sense account (cloud connection)             |
| station    | Bridge | X-Sense SBS50 Base Station                                     |

Support for the individual sensors (smoke, CO, heat, water leak, thermo-hygrometer) is under development.

## Discovery

After creating and configuring the `account` bridge, the binding discovers all base stations and sensors registered in your X-Sense account and adds them to the inbox.

## Thing Configuration

### `account` Bridge Configuration

| Name     | Type | Description                          | Default | Required | Advanced |
|----------|------|--------------------------------------|---------|----------|----------|
| email    | text | Email address of your X-Sense account | N/A     | yes      | no       |
| password | text | Password of your X-Sense account      | N/A     | yes      | no       |

## Channels

Channel definitions are under development and will be documented once sensor support is completed.

# OpenWii Cricket Controller

Native Android motion bat controller built in **Kotlin + Jetpack Compose** (Material 3, Dark AMOLED) that turns your phone into an ultra-low-latency **200–400 Hz Wi-Fi UDP** bat controller for the Windows **OpenWii Cricket** game.

## Build APK

```bash
./gradlew assembleDebug
```

Output APK path: `app/build/outputs/apk/debug/app-debug.apk`

Run protocol & filter unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

## Architecture & Wireless Performance

- **Dedicated IMU Thread (`SensorStreamer.kt`)**: Registers `TYPE_GAME_ROTATION_VECTOR` (magnetometer-free, fallback `TYPE_ROTATION_VECTOR`), `TYPE_LINEAR_ACCELERATION` (automatic `GravityHighPassFilter` fallback on `TYPE_ACCELEROMETER`), and `TYPE_GYROSCOPE` at `SENSOR_DELAY_FASTEST` on `HandlerThread("ImuUdpThread", Process.THREAD_PRIORITY_URGENT_AUDIO)`.
- **Zero-Allocation Hot Path**: Single pre-allocated `56-byte` Little-Endian `ByteBuffer` and `DatagramPacket` transmitted directly over UDP (rate-capped cleanly at `120 / 200 / 250 Hz`).
- **Hardware Locks (`ControllerForegroundService.kt`)**: Acquires `WifiManager.WIFI_MODE_FULL_LOW_LATENCY` (API 29+, fallback `WIFI_MODE_FULL_HIGH_PERF`) and `PowerManager.PARTIAL_WAKE_LOCK` inside a `specialUse` Foreground Service, plus `FLAG_KEEP_SCREEN_ON` in `MainActivity` while connected.
- **CRK3 Haptics (`CricketHaptics.kt`)**: Supports `VibratorManager` (Android 12+) and legacy `Vibrator` (Android 8–11) with scaled amplitude control (`1–255`).
- **Persistence (`SettingsRepository`)**: Stores last IP/host, ports, batting stance (`RHB / LHB`), `Invert X-Axis`, `Haptics Intensity`, `Volume-Down = Zero Stance`, and `Rate Cap` via Jetpack DataStore.
- **Optional QR Pairing (`QrScannerScreen.kt`)**: CameraX + ML Kit Barcode Scanning (`CAMERA` permission is requested only when tapping **Scan QR**).

## Shared LAN UDP Protocol (Little-Endian)

### Auto-Discovery (PC → Android, UDP `5006`)
```json
{"app":"OPENWII_CRICKET","v":1,"host":"<MACHINE_NAME>","udpPort":5005,"feedbackPort":5007}
```

### `CRK1` Sensor Packet (Android → PC, UDP `5005`, `56 bytes`)
| Offset | Type | Field |
| --- | --- | --- |
| `0..3` | `Int32` | Magic `0x43524B31` |
| `4..7` | `Int32` | Monotonic `seq` |
| `8..15` | `Int64` | `timestampUs` (`elapsedRealtimeNanos / 1000L`) |
| `16..31` | `Float32[4]` | `qw, qx, qy, qz` |
| `32..43` | `Float32[3]` | `lx, ly, lz` (`m/s²`) |
| `44..55` | `Float32[3]` | `gx, gy, gz` (`rad/s`) |

### `CRK2` Command Packet (Android → PC, UDP `5005`, `12 bytes`)
| Offset | Type | Field |
| --- | --- | --- |
| `0..3` | `Int32` | Magic `0x43524B32` |
| `4..7` | `Int32` | `cmdId` (`1=ZERO_STANCE`, `2=PUSH_RUN`, `3=STAY_RUN`, `4=DRS_REVIEW`, `5=PAUSE_TOGGLE`, `6=PING`) |
| `8..11` | `Int32` | `payload` (sequence token for `PING`, `0` otherwise) |

### `CRK3` Haptics & Match State (PC → Android, UDP `5007`, `16 bytes`)
| Offset | Type | Field |
| --- | --- | --- |
| `0..3` | `Int32` | Magic `0x43524B33` |
| `4..7` | `Int32` | `eventId` (`1=RELEASE_TICK`, `2=SWEET_SPOT_HIT`, `3=EDGE_HIT`, `4=BOWLED_WICKET`, `5=ZERO_CONFIRM`, `6=RUNNING_PROMPT_ON`, `7=RUNNING_PROMPT_OFF`, `8=DRS_PROMPT_ON`, `9=PONG`) |
| `8..11` | `Float32` | `intensity` (`0.0–1.0`) |
| `12..15` | `Int32` | `durationOrToken` |

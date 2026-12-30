# Shared Frames

:::{note}
Only our fork of PhotonVision has this.
:::

Only one program can open a camera, and that is PhotonVision. This gives other programs on the same computer its pictures, for example to find objects in them while PhotonVision finds AprilTags.

- Grey, half the camera's size, 15 pictures a second from each camera.
- As the detector got them: rotated, and with nothing drawn on them.
- Nothing is shared, and nothing takes any time, until a program asks.
- PhotonVision never waits for a program that reads.
- Secondary feeds have no pictures of their own, as they are their camera's.

It needs shared memory as files in `/dev/shm`, so it is only there on Linux.

## Asking for Pictures

Touch `/dev/shm/photonvision/request` at least once a second, for example with `utimensat()`. Any user may. PhotonVision stops 3 seconds after the last touch.

Each camera then has a file `/dev/shm/photonvision/<camera>.frames`. Characters other than letters, digits, `.`, `_` and `-` in its name become `_`.

## Reading Them

Map the file into memory, read-only. All numbers are little-endian.

| Byte | Type       | What                                                                     |
| ---- | ---------- | ------------------------------------------------------------------------ |
| 0    | 8 bytes    | `PVFRAMES`                                                               |
| 8    | int32      | Version of this format: 1                                                |
| 12   | int32      | Number of slots                                                          |
| 16   | 2 × int32  | Width and height of the pictures here                                    |
| 24   | 2 × int32  | Width and height of the camera's pictures, which the calibration is for  |
| 32   | int64      | Pictures so far. The newest is in slot *this* modulo *number of slots*   |
| 40   | int32      | Number of distortion terms, 0 if the camera is not calibrated            |
| 48   | 9 × double | Camera matrix, row by row                                                |
| 120  | doubles    | Distortion, in OpenCV's order                                            |

The slots begin at byte 4096. Each takes 64 + width × height bytes, rounded up to a multiple of 64:

| Byte | Type   | What                                                                                                    |
| ---- | ------ | ------------------------------------------------------------------------------------------------------- |
| 0    | int64  | Twice the picture's number. Odd while it is being written                                               |
| 8    | int64  | When it was taken, in nanoseconds on this computer's clock                                              |
| 16   | int64  | Add this for the robot's clock. 0 until the clocks are compared, so do not use the robot's time then    |
| 64   | pixels | One byte each, row by row, with no gaps                                                                 |

To read a picture:

1. Read the number of pictures so far with *acquire* order. If it is 0 or the one you had, there is nothing new.
2. Read the slot's first number, also with *acquire*. It should be twice that.
3. Use or copy the pixels.
4. After an *acquire* fence, read the slot's first number again. If it changed, throw the picture away. That takes a program that is more than 3 pictures behind, 0.2 seconds.

PhotonVision makes a new file when it restarts, and when the calibration or the size changes. **If no picture comes for a second, open the file again.**

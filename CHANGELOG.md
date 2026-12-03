# Changelog

What changed in each release, in plain words.

## 0.4.0

Update the phone and the computer together: with this phone app, a computer on 0.3.0 can take up
to 10 seconds to catch up when its picture falls behind.

- **See yourself on the phone:** while streaming, the phone shows what the camera sends, like a
  camera app, with buttons to switch camera, stop, or hide the picture.
- **Every camera:** **Choose camera** in the phone's menu lists all the cameras Android lets apps
  use, like a wide angle one. Front and back each remember the one you picked.
- **Slow Wi-Fi:** on a slow connection the picture gets softer instead of lagging seconds behind
  your voice, and it stutters less.
- **Website:** [beamcam.org](https://beamcam.org) now has the downloads and the guides, in English
  and German.

## 0.3.0

If you have 0.2.0 or older, install this version by hand once, on the phone and on the computer.
After that, new versions can come by themselves.

- **New versions:** Beamcam now asks whether it should look for new versions, and only looks
  after you say yes. On the phone and on Windows, a new version installs with one tap or click.
  On Linux, yes adds Beamcam to your computer's updates (`.deb` and `.rpm`), so new versions
  come with your other updates. If you got the phone app from F-Droid, F-Droid keeps updating it.
- **Tablets and foldables:** held sideways, the picture no longer turns into a narrow strip.
- **Command line on Linux:** `beamcam stream --camera back` now really uses the back camera.

## 0.2.0

- **Fedora:** Beamcam now comes as an `.rpm` for Fedora. On Fedora, **How to Install** for the
  virtual camera driver now gives one command that sets up everything the driver needs.
- **Secure Boot:** if Secure Boot blocks the virtual camera driver, Beamcam now says so and
  **Open Guide** shows how to allow it.
- **Phone:** nothing changes for you. The app is now ready for F-Droid.

## 0.1.0

The first public version. It works on the phones and computers we could test, but it is new: if
something goes wrong, please [open an issue](https://github.com/JannikHerter/beamcam/issues).

- Use your Android phone (Android 9 or newer) as a webcam on Linux and Windows 11, over your Wi-Fi.
- Click Connect on the computer and tap Allow on the phone. After that, opening both apps is enough.
- Front and back camera. Turn the phone sideways for a wide picture.
- Private: the video stays on your Wi-Fi and is encrypted. No account, no cloud.
- English and German.

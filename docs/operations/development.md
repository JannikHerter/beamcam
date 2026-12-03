# Development

## Requirements

- **Android app:** Android SDK (with platform 37 and build-tools 36; Gradle downloads missing ones
  once licenses are accepted) and a JDK 17–27. The Gradle wrapper (9.9) is checked in.
- **Linux app:** Python 3.10+, PyGObject, python-cryptography, GTK 4, libadwaita 1.5+, GStreamer 1.22+ with
  gst-plugins-base, -good (`v4l2sink`, `videoflip`), gst-libav (`avdec_h264`) and gst-plugin-gtk4
  (`gtk4paintablesink`). On Arch: `pacman -S python-gobject python-cryptography gtk4 libadwaita gst-plugins-good gst-libav gst-plugin-gtk4`.
- **Virtual camera:** `v4l2loopback-dkms` (see `install_command()` in `apps/linux/src/beamcam/virtualcam.py`).
- **Windows app:** builds on Linux with Docker only (see [Windows](#windows)); on Windows, the .NET 10
  SDK, Visual Studio 2022 with the C++ desktop workload (or its Build Tools) and Inno Setup 6.

## Build and run

```sh
# Android
cd apps/android
./gradlew assembleDebug testDebugUnitTest
adb install -r -g app/build/outputs/apk/debug/app-debug.apk

# Linux
cd apps/linux
PYTHONPATH=src python3 -m beamcam               # the app
PYTHONPATH=src python3 -m beamcam discover      # list phones
PYTHONPATH=src python3 -m beamcam -v stream 192.168.1.23 --no-camera --frames 300
PYTHONPATH=src python3 -m unittest discover -s tests -t .
```

`pipx install --system-site-packages ./apps/linux` installs a `beamcam` command instead
(`--system-site-packages` lets it use the distribution's PyGObject and GStreamer). It adds no
menu entry or icon; only the packages below do.

## Packages

What users install. Each puts the app in the app menu with its icon, and installs the virtual
camera helper with a polkit action, so the password prompt says what it is for.
`apps/linux/packaging/install-data.sh` lists those files once for every package; the `.deb` and
`.rpm` also get the helper that adds Beamcam's repository and its key
([Linux repositories](#linux-repositories)). Each script
builds the checkout in a clean container and writes to `apps/linux/packaging/dist/`; the Arch and
Fedora ones take only the files git tracks (with your changes), so a new file needs `git add` first.

```sh
# Debian 13+, Ubuntu 26.04+
apps/linux/packaging/build-deb.sh
sudo apt install ./apps/linux/packaging/dist/beamcam_*.deb
# Arch, Manjaro
apps/linux/packaging/build-arch.sh
sudo pacman -U apps/linux/packaging/dist/beamcam-*.pkg.tar.*
# Fedora
apps/linux/packaging/build-rpm.sh
sudo dnf install ./apps/linux/packaging/dist/beamcam-*.noarch.rpm
```

Older releases such as Ubuntu 24.04 lack `gstreamer1.0-gtk4`, which the preview needs.

`apps/linux/packaging/check-install.sh PACKAGE` installs a built package in a clean container,
without recommended packages, and checks that the app starts and finds every GStreamer element
it needs. CI runs it for the `.deb` and `.rpm` on x64 and arm64, and for the Arch package on x64
(Arch Linux ARM has no official container image).

- **Arch:** `arch/PKGBUILD` is also the AUR package. On its own it downloads the release tarball;
  `build-arch.sh` puts a tarball of the checkout next to it (`source-tarball.sh`), which makepkg
  uses instead. It keeps `sha256sums=('SKIP')`, because the tarball's checksum is only known once
  the tag exists; `arch/update-aur.sh` fills it in for the AUR.
- **Fedora:** one `.rpm` serves every Fedora release. It installs the app into
  `/usr/share/beamcam` with a small `/usr/bin/beamcam` launcher instead of the versioned
  site-packages, so it does not depend on one Python version. Fedora's FFmpeg cannot decode H.264,
  so it uses OpenH264 (`openh264dec`), and v4l2loopback comes from RPM Fusion (`akmod-v4l2loopback`).

## Translations

All apps follow the device's language and offer **Language** in their menu to pick another.
English is the source; German is the only translation so far.

- **Phone:** `res/values/strings.xml`, with one `values-<lang>/strings.xml` per language. A new
  language also goes in `res/xml/locales_config.xml` and `AppLanguage.SUPPORTED`. Android 13+
  keeps the choice itself (it also appears in the phone's Settings → Apps → Beamcam → Language);
  older versions store it in the app's settings and apply it in `AppLanguage.wrap`.
- **Linux:** texts are wrapped in `_()` (or `N_()` where they are defined and shown elsewhere).
  Translations are gettext `.po` files in `apps/linux/src/beamcam/locale/`, edited with any .po
  editor and read at startup, so no compile step is needed. A new language also goes in
  `i18n.LANGUAGES`. `tests/test_i18n.py` fails when a text is untranslated, no longer used, or its
  `{placeholders}` differ. Picking a language restarts the window. The command line stays
  English, because scripts read it.
- **Windows:** texts are keys in `apps/windows/src/Beamcam.Core/Strings.resx`, with one
  `Strings.<lang>.resx` per language, read through `Text.Get` and `{app:Tr Key}` in XAML. Keep the
  wording of Linux's `.po` where the texts match. A new language also goes in `Text.Languages` and the
  installer's `[Languages]`. `TextTests` fails when a text is untranslated, a key is missing or
  unused, or its placeholders differ. Picking a language restarts the window; `beamcam-cli` stays English.

## Emulator

The emulator sits behind its own NAT: its mDNS may reach the computer, but its address (10.0.2.x)
is not reachable. Forward the port and connect to localhost:

```sh
adb forward tcp:47800 tcp:47800
PYTHONPATH=src python3 -m beamcam stream 127.0.0.1:47800 --no-camera --frames 150 --snapshot /tmp/frame.png
```

Start it with `-camera-front emulated -camera-back emulated` for cameras that work without a GPU.
`-read-only` keeps the AVD unchanged.

## End-to-end test

`scripts/e2e-emulator.sh` builds and installs the app on the running emulator, streams, switches
cameras and, when a writable v4l2loopback device exists, writes to it and reads it back with
GStreamer and ffmpeg like a video app would. Pass `--launch` to start the app with `adb`; otherwise
open it yourself after the install step. The first run needs a tap on **Allow** in the emulator.

adb forwards only TCP, so on the emulator video always takes the TCP fallback ("Video transport:
tcp"); the UDP path needs a real phone on the same network. With several devices attached, set
`ANDROID_SERIAL=emulator-5554`. If local port 47800 is taken (another emulator's forward), pick another with `E2E_PORT=47810`.

What it cannot cover: discovery over a real Wi-Fi network, a real phone's encoder, UDP video, and
the `pkexec` prompt. Check those by hand before a release.

## Real phone and a real browser

- `adb install -r -g …` and open the app; then `beamcam discover` should list the phone and
  `beamcam stream <phone-ip> --frames 300 --snapshot /tmp/f.png` streams over Wi-Fi.
- For a real camera consumer without clicking through a browser, run Firefox headless with a
  throwaway profile whose `user.js` sets `permissions.default.camera` to `1` and
  `media.navigator.permission.disabled` to `true`, and open a page that calls `getUserMedia` and
  counts frames with `requestVideoFrameCallback`. (T3 Code's built-in browser denies camera access.)
- Reference numbers (Redmi Note 10 Pro, 2.4 GHz Wi-Fi): 29.6 fps in Firefox, phone sensor to encoded
  frame about 71 ms, computer receive to virtual camera about 2.5 ms.

## Virtual camera by hand

```sh
sudo sh apps/linux/src/beamcam/data/setup-virtual-camera            # create + persist
sudo sh apps/linux/src/beamcam/data/setup-virtual-camera --remove   # undo
v4l2-ctl --list-devices
```

## Windows

The Windows 11 app lives in `apps/windows` (layout in its [README](../../apps/windows/README.md)).

### Build and unit tests

```sh
cd apps/windows
cross/build.sh     # Linux, in containers: out/app (the app) and out/tools (test programs)
docker run --rm -u $(id -u):$(id -g) -e HOME=/tmp -v "$PWD":/src -w /src mcr.microsoft.com/dotnet/sdk:10.0 \
  dotnet test tests/Beamcam.Core.Tests
```

`cross/build.sh` compiles `BeamcamCamera.dll` with clang-cl against Microsoft's CRT and SDK (fetched
by [xwin](https://github.com/Jake-Shadle/xwin), which accepts Microsoft's license for them) and
publishes the C# projects self-contained for `win-x64`. The installer is made in Windows:
`iscc installer\Beamcam.iss` with `out\app` next to it, giving `out\Beamcam-Setup-0.1.0.exe`.
On a Windows machine, the commands in the app's README build everything natively.

### A Windows 11 VM for end-to-end tests

Real phones need a Windows that sits on the same network, so mDNS and UDP from the phone reach it.
[dockurr/windows](https://github.com/dockur/windows) runs Windows 11 in Docker with KVM and downloads
it from Microsoft. With `DHCP=Y` and a macvlan network on a **wired** interface the VM gets its own
address from the router. The host itself cannot talk to a macvlan guest; a second container on the
same macvlan network can (a small container with `openssh-client`, below).

`DHCP=Y` needs the host's `macvtap` and `tun` kernel modules. They can't load when the kernel was
updated and the computer not restarted yet, so restart first. Give the VM's container a fixed
`--mac-address` so the router keeps giving it the same address.

```sh
docker network create -d macvlan --subnet=192.168.2.0/24 --gateway=192.168.2.1 \
  --ip-range=192.168.2.240/29 -o parent=<wired interface> beamcam-lan
docker run -d --name beamcam-win11 --network beamcam-lan --ip 192.168.2.241 \
  -e VERSION=11 -e RAM_SIZE=8G -e CPU_CORES=6 -e DISK_SIZE=64G -e DHCP=Y \
  -e USERNAME=tester -e PASSWORD=<password> \
  --device /dev/kvm --device /dev/net/tun --device /dev/vhost-net --device-cgroup-rule='c *:* rwm' \
  --cap-add NET_ADMIN -v beamcam-win11:/storage -v <oem folder>:/oem --stop-timeout 120 dockurr/windows
```

The OEM folder's `install.bat` runs once after setup; ours installs Win32-OpenSSH from its MSI, puts a
public key in `C:\ProgramData\ssh\administrators_authorized_keys` and turns off sleep. Then, from a
small container with `openssh-client` on `beamcam-lan`: `ssh tester@<vm address>` (find it with
`nmap -sn` or the router).

Programs started over SSH run in session 0 and cannot show windows. To run the app on the desktop,
start it with a scheduled task for the signed-in user (`schtasks /create /tn beamcam /tr ... /sc once
/st 00:00 /ru tester /it`, then `schtasks /run /tn beamcam`), and drive it with UI Automation from the
same session. Screenshots come from the same trick or from QEMU's monitor.

### End to end in Windows

1. Install `out\Beamcam-Setup-0.1.0.exe` (silent: `/VERYSILENT /SUPPRESSMSGBOXES`).
2. `beamcam-cli discover` lists the phone; `beamcam-cli stream <phone> --frames 300 --snapshot f.png`
   pairs on first use (tap **Allow**), `--tcp-only` forces the TCP fallback.
3. While the app or `beamcam-cli stream` runs, `beamcam-capture --frames 90 --out cam.bmp` reads the
   camera through Media Foundation like a browser does, and
   `ffmpeg -f dshow -i video="Beamcam (Windows Virtual Camera)" -frames:v 1 cam.png` reads it like a
   DirectShow app. Windows adds that suffix to the name of every virtual camera.
4. Compare orientation with the Linux CLI's `--snapshot` for the same phone position: both apps apply
   the same rotation.

Remove the VM with `docker rm -f beamcam-win11 && docker volume rm beamcam-win11 && docker network rm
beamcam-lan` (and `docker rmi dockurr/windows`).

## Website

The website for beamcam.org lives in `site/`. `site/build.py` turns `site/src` into plain files in
`site/dist` (not committed); it needs Python 3.11 or newer and nothing else.

    python3 site/build.py --serve     # build, then open http://localhost:8000

- Every page is one file per language in `site/src/pages`; the home page is one file whose words
  are in `site/src/strings.toml`. The build fails when a page or a word is missing in one language.
- The user guides live here (`linux`, `windows`, `help`, `questions`); `docs/user` only links to them.
  The Linux app opens `help/#secure-boot` from **Open Guide**, so keep that page and anchor.
- Download links follow the version in `apps/linux/pyproject.toml`; the file names are in `site/src/site.toml`.
- The legal notice and the privacy page take name and address from `[contact]` in `site/src/site.toml`.
  `python3 site/build.py --strict` fails while they are empty; use it before publishing.

`.github/workflows/website.yml` publishes it after every push to main that changes `site/` and
after every release, with the download links of GitHub's latest release. CI builds it on every pull
request. It runs on Cloudflare, as a Worker with static assets and no code (`site/wrangler.jsonc`),
not on GitHub Pages: this repository's GitHub Pages already holds the
[Linux repositories](#linux-repositories), and a deploy replaces everything there. Unknown
addresses get `404.html` (or `de/404.html`). `site/src/_headers` sets the response headers.

What lives outside this repository, in case it has to be set up again:

- The Worker `beamcam-site` (the name in `wrangler.jsonc`) owns the custom domains `beamcam.org`
  and `www.beamcam.org`. A deploy replaces its files, and the `routes` keep both domains attached.
- A redirect rule in the zone (Rules → Redirect Rules, “www to beamcam.org”) sends `www.beamcam.org/…`
  to `https://beamcam.org/…` with 301, so search engines see one site.
- The deploy token (Cloudflare → My Profile → API Tokens, custom token): **Account → Workers Scripts →
  Edit** (this account) and **Zone → Workers Routes → Edit** (`beamcam.org`).
- GitHub → Settings → Environments → `website`, deployable only from `main`, with the secrets
  `CLOUDFLARE_API_TOKEN` (the token) and `CLOUDFLARE_ACCOUNT_ID`.

To publish by hand: `python3 site/build.py --strict`, then
`CLOUDFLARE_API_TOKEN=… CLOUDFLARE_ACCOUNT_ID=… npx wrangler@4.162.0 deploy --config site/wrangler.jsonc`,
or Actions → Website → Run workflow.

Flathub checks an app's website at `/.well-known/org.flathub.VerifiedApps.txt`. If Beamcam goes
there, put that file into `site/src/.well-known/` and make `build.py` copy it.

Don't turn on Web Analytics or other statistics for it: the privacy page promises none.

## Releases

Pushing a tag `vX.Y.Z` runs `.github/workflows/release.yml`: it checks that every file says that
version, runs CI, builds the signed phone app, the Debian, Arch and Fedora packages and the Windows installer, and
publishes them with `SHA256SUMS.txt` as a GitHub release. It also signs `update.json` with the
release key (`scripts/sign-update.sh`); the phone and Windows apps update from it, see
[updates](../internals/updates.md). Releases are no longer marked pre-release, so GitHub's
"latest" link, which the README and the apps use, finds them. (The workflow would mark a version
with a dash as pre-release and skip its `update.json`, but the version checks only accept `X.Y.Z`
today.)

1. Set the new version everywhere `scripts/check-version.sh` looks, and raise `versionCode` in
   `apps/android/app/build.gradle.kts` by one (Android refuses an update with the same code).
   Add a section to `CHANGELOG.md` (it becomes the release notes), an entry on top of
   `apps/linux/packaging/debian/changelog` and of the `%changelog` in
   `apps/linux/packaging/rpm/beamcam.spec`, a `<release>` in the metainfo, and the phone's store
   changelog `fastlane/metadata/android/{en-US,de-DE}/changelogs/<versionCode>.txt` (at most 500
   characters, shown by F-Droid).
2. `scripts/check-version.sh X.Y.Z`, then commit and push. It also checks that `versionCode` is
   higher than at the last release's tag.
3. `git tag vX.Y.Z && git push origin vX.Y.Z`, and watch the Release workflow.
4. Once the release is published, the **Linux repositories** workflow (`repos.yml`) publishes its
   `.deb` and `.rpm` in the apt and dnf repositories; watch that it ends green.
5. Update the AUR package: `apps/linux/packaging/arch/update-aur.sh
   <checkout of ssh://aur@aur.archlinux.org/beamcam.git>` on Arch or Manjaro, then commit and push
   there. F-Droid needs nothing: it finds the new tag by itself and builds it within a few days.

The F-Droid listing (texts, icon, changelogs, and screenshots in `images/phoneScreenshots/` once
there are some) lives in `fastlane/metadata/android/`, one folder per language; F-Droid reads it
from the tagged commit. F-Droid builds the phone app
from source and publishes our signed APK when its build matches ours byte for byte, so phones can
update between the GitHub download and F-Droid. Keep the build reproducible: no timestamps or
machine-specific paths in the APK, and no dependency on the build machine beyond the JDK and SDK.
F-Droid's recipe (`metadata/org.beamcam.yml` in fdroiddata) downloads our APK as
`Beamcam-X.Y.Z.apk` from the release and builds with JDK 21; renaming the download or changing
the JDK in `release.yml` needs the same change there, or F-Droid stops publishing updates.

The in-app updater needs `REQUEST_INSTALL_PACKAGES`. Google Play only allows that permission for
apps whose main job is installing apps, so a Play build has to drop it from the manifest (the
updater already stays hidden when Play installed the app).

The phone app is signed with the release key. Phones only accept an update signed with the same
key, so losing it means every user has to uninstall and set Beamcam up again. The same key signs
`update.json`, and both apps carry its public half: a new key also needs an app update that
trusts it. The maintainer keeps
the key (`beamcam-release.p12`, alias `beamcam`) and its password backed up outside the repo; the
workflow gets them from the repository secrets `BEAMCAM_KEYSTORE_BASE64` and
`BEAMCAM_KEYSTORE_PASSWORD`, and refuses any certificate but the one pinned in the workflow.
To sign a release build locally, set `BEAMCAM_KEYSTORE` to the key file and
`BEAMCAM_KEYSTORE_PASSWORD`. Without them `assembleRelease` signs with the debug key, which is
handy for testing the shrunk release build over a debug install. CI builds it that way on every
push, so a release build that breaks shows up before the tag, and the release finds its
dependencies in the Gradle cache instead of downloading them from Maven Central, which turns away
GitHub's runners when they ask too often.

### Linux repositories

The `.deb` and `.rpm` add Beamcam's apt or dnf repository once the user says yes
([updates](../internals/updates.md#linux)). `repos.yml` publishes them on GitHub Pages at
`https://jannikherter.github.io/beamcam/` after every release. It runs from main, triggered by
the finished Release workflow, because the `github-pages` and `linux-repos` environments only let
the default branch use them. To publish the latest release again, run it under Actions → Linux
repositories with its tag; that works while GitHub keeps the Release run's files (90 days). Do the
same if a run's deploy was cancelled: one deployment waits at a time, and a newer one replaces it.

Once, before the first release that should reach the repositories:

1. Settings → Pages → Build and deployment → Source: **GitHub Actions**.
2. Settings → Environments → **New environment** `linux-repos`; under Deployment branches and tags
   pick **Selected branches and tags** and add `main`.
3. Add the repository key there as the secret `BEAMCAM_REPO_KEY`:
   `gh secret set BEAMCAM_REPO_KEY --env linux-repos < beamcam-repo-key.asc`.
4. Once this is merged, run Actions → Linux repositories by hand with the latest release's tag. It
   checks the environment and the secret now; while every release is still a pre-release it
   publishes nothing, so Pages is first used at the first stable release.

The key (`beamcam-repo-key.asc`, an armored OpenPGP secret key without a passphrase) is backed up
next to the release key, outside the repo. Its public half is `apps/linux/packaging/beamcam.asc`;
the packages trust only that key, and `build-repos.sh` signs with nothing else. Losing it means a
new key that installed packages don't trust: everyone who turned on updates would have to install
the next `.deb` or `.rpm` by hand once.

`apps/linux/packaging/check-repos.sh` tests the repositories the way users get them; CI runs it
with a throwaway key on every pull request. To try an update from an older version, pass an older
package that already has the helper (0.2.0 and earlier don't):
`check-repos.sh SITE old/beamcam_X_all.deb old/beamcam-X.noarch.rpm`.

Packages from 0.2.0 and earlier have no helper, so they never ask: their users install the first
version with it by hand once, which the release notes should say.

<img src="docs/icon.png" width="96" align="right" alt="Crunch-o-meter icon">

# Crunch-o-meter

Keep an eye on your BOINC machine from your phone.

[<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="54">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/aahspaghetticode/crunch-o-meter)

- **Tasks:** progress on everything running, what's queued, and what finished recently.
- **Gridcoin:** your magnitude, wallet balance and pending research reward.
- **System:** CPU and GPU load with live graphs, temperatures, clocks, power draw, VRAM and fan speed.
- **LACT:** your GPU overclock, power limit and fan settings, view-only.
- **Facilities:** group machines by where they're plugged in, set each place's electricity price, and see what they cost to run against the Gridcoin they earn.
- **Home screen widget:** the key numbers at a glance, transparent by default.

Free, open source, no ads, no trackers.

## How it works

Crunch-o-meter has two parts:

- a small **server** that runs on the computer doing the crunching, and
- the **Android app**, which talks to that server over [Tailscale](https://tailscale.com).

Your BOINC client, Gridcoin wallet and GPU tools stay off the network. Only the server listens, and only inside your own tailnet, behind a token.

## What you need

- A Linux computer running BOINC (tested on Arch Linux), with Python 3.11 or newer
- Tailscale on that computer and on your phone
- An Android phone running Android 8.0 or newer
- Optional: the Gridcoin wallet for magnitude and balance, an NVIDIA or AMD GPU for GPU stats, and LACT for overclock settings

## 1. Install the server

```bash
git clone https://github.com/aahspaghetticode/crunch-o-meter ~/crunch-o-meter
cd ~/crunch-o-meter/server
python -m venv .venv
.venv/bin/pip install .
```

Create your config and a token. The token is the password your phone uses to connect.

```bash
mkdir -p ~/.config/crunch-o-meter
cp config.example.toml ~/.config/crunch-o-meter/config.toml
.venv/bin/crunch-o-meter gen-token
```

Open `~/.config/crunch-o-meter/config.toml` and paste the token between the quotes in `token = "..."`. Keep a copy for your phone.

Check that it can see everything:

```bash
.venv/bin/crunch-o-meter check
```

Each part shows `[ ok ]`, or `[fail]` with a reason. The usual fixes are below.

| If this fails | Do this |
|---|---|
| BOINC | `sudo usermod -aG boinc $USER`, then log out and back in |
| Gridcoin | see [Gridcoin wallet](#gridcoin-wallet) below |
| LACT | make sure your user is in a group listed under `admin_groups` in `/etc/lact/config.yaml` (`wheel` by default) |
| CPU/GPU | NVIDIA GPUs need the NVIDIA driver; AMD GPUs need the `amdgpu` driver (the default on Linux). Everything else works without a GPU |

Then start it in the background, and keep it running after reboots:

```bash
mkdir -p ~/.config/systemd/user
cp crunch-o-meter.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now crunch-o-meter
loginctl enable-linger $USER
```

## 2. Make it reachable from your phone

```bash
sudo tailscale serve --bg 8765
tailscale serve status
```

The second command prints your server's address, something like `https://my-pc.tail1234.ts.net`. This needs HTTPS turned on for your tailnet: in the Tailscale admin console, go to **DNS** and enable **HTTPS Certificates**.

## 3. Install the app

Download the latest APK from the [Releases](https://github.com/aahspaghetticode/crunch-o-meter/releases) page and open it on your phone.

To get updates automatically, install it with [Obtainium](https://github.com/ImranR98/Obtainium) instead: tap the badge at the top of this readme, or in Obtainium tap **Add App**, paste `https://github.com/aahspaghetticode/crunch-o-meter`, and tap **Add**. Obtainium installs the latest release and lets you know when a new one is out.

In the app, go to **Settings**, enter your server address and token, tap **Test connection**, then **Save**.

Crunching on more than one computer? Install the server on each, then tap **Add machine** in Settings for each one. A **Machines** tab then shows them all side by side, and tapping the name under the title switches between them.

### Widget

Long-press your home screen, choose **Widgets**, and add **Crunch-o-meter**. You can choose which machine it shows (if you have more than one), what it shows, how see-through the background is, and whether the text is light or dark. To change it later, long-press the widget.

The widget updates every 15 minutes (Android doesn't allow more often in the background), and every minute while the app is open. Tap it to open the app.

### Notifications

Under **Settings → Notifications** you can get alerted when a machine goes offline (and when it's back), runs out of work, has a task fail, or gets hotter than a limit you choose. They're off until you turn them on. The app checks about every 15 minutes, also while it's closed, and notifies once when something changes rather than on every check. Each kind has its own channel in Android's notification settings, so you can silence one without the others.

### Facilities and electricity cost

Under **Settings → Facilities**, tap **Add facility**, give it a name (Home, Garage…), enter your electricity price per kWh from your bill, and tick the machines plugged in there. Each machine can be in one facility.

The **Machines** tab then shows a card per facility with:

- its power draw, kWh per day and month, and the electricity cost per day and month,
- the Gridcoin its machines earn per day, and what each GRC costs you in electricity.

Set a **GRC price** under the facilities list to see the profit or loss per day and month as well. The app doesn't look prices up online, so update it when you like.

How the numbers are worked out:

- **Electricity** uses each machine's average power over the last 24 hours, once it has 10 minutes of readings, and its current draw before that. See [Power draw](#power-draw) for where the watts come from.
- **Gridcoin** starts from your wallet's earning rate, the GRC per day on the Gridcoin tab. That needs the wallet running on one of your machines, and includes staking rewards. Each machine gets the part of it that matches its share of your BOINC RAC, project by project. If other computers crunch for your account too, their part isn't counted in any facility. When `mag_per_rac` factors are set in the server configs for every project you run, RAC is weighted by them, because a point of RAC earns more on some projects than others.

## Gridcoin wallet

Crunch-o-meter reads your magnitude and balance from the wallet on the same computer. Turn on the wallet's local RPC by adding these lines to `gridcoinresearch.conf` in your wallet's data folder (usually `~/.GridcoinResearch/`):

```
server=1
rpcuser=crunch
rpcpassword=<a long random string>
```

You can make a random string with `openssl rand -hex 32`. Restart the wallet afterwards. Don't add `rpcallowip`, so the RPC stays private to that computer.

If your wallet's data folder is somewhere else, such as an external drive, point Crunch-o-meter at it in `~/.config/crunch-o-meter/config.toml` under `[gridcoin]`:

```toml
conf_file = "/path/to/your/gridcoinresearch.conf"
```

When the wallet isn't running, the app can show an estimate from your BOINC RAC instead. That needs per-project factors in the config; the comments in `config.example.toml` explain how.

## Power draw

Each server reports how many watts its machine draws from the wall. `crunch-o-meter check` shows what it found:

```
[ ok ] Power
       149 W from sensors; parts: CPU 45 W (from load), GPUs 60 W, other 30 W, PSU 90% efficient
```

By default it adds up the CPU's and GPUs' power, plus 30 W for the parts without a sensor (motherboard, RAM, drives, fans), then allows for a power supply that's 90% efficient. You can change both under `[power]` in `~/.config/crunch-o-meter/config.toml`:

```toml
[power]
other_watts = 30
psu_efficiency = 0.9
```

For the real figure, measure the machine at the wall:

- with a plug-in power meter: put the reading in `watts = 350`, or
- with a smart plug that has a local JSON API (Tasmota, Shelly and similar): set `meter_url` and `meter_field`. `config.example.toml` has examples.

### Measured CPU power

Linux only lets root read the CPU's energy counters (RAPL), so by default the CPU's watts are estimated from its load and its rated TDP. To measure them instead, give your user read access through a group:

```bash
sudo groupadd --system rapl
sudo usermod -aG rapl $USER
echo 'ACTION=="add", SUBSYSTEM=="powercap", RUN+="/usr/bin/chgrp rapl $sys$devpath/energy_uj", RUN+="/usr/bin/chmod g+r $sys$devpath/energy_uj"' | sudo tee /etc/udev/rules.d/99-crunch-o-meter-rapl.rules
```

Reboot, and `crunch-o-meter check` shows the CPU as `measured`. The kernel hides these counters because detailed power readings can leak secrets to other programs (the "Platypus" attack), so only add users you trust to the group. Don't use the `boinc` group for this: BOINC's science apps run in it.

## Troubleshooting

| What you see | What it means |
|---|---|
| **HTTP 502** in the app | Tailscale is fine, but the server isn't running. Run `systemctl --user status crunch-o-meter`. |
| **Server rejected the token** | The token in the app doesn't match the one in `config.toml`. |
| **Can't resolve host** or **timed out** | Tailscale isn't connected on your phone or the computer. |
| Service shows `status=203/EXEC` | The service can't find the program. Make sure you installed with the venv steps above, in `~/crunch-o-meter/server`. |
| Service shows `status=2` | Your config has a mistake. Run `crunch-o-meter check` to see which line. |
| Gridcoin shows **source: none** | The wallet isn't running, or the RPC settings above aren't set. |

To see the server's log: `journalctl --user -u crunch-o-meter -n 50`

## Privacy

The app talks only to your own server, over your own tailnet. It has no analytics, ads or third-party services. Your token stays on your phone and is left out of backups.

## Support the app

Crunch-o-meter is free. Every few days the app shows donation addresses, and you can open them any time under **Settings → Support**.

A code hidden in the source turns the reminders off. If you'd rather not dig, donate and email your transaction hash to shutup@clowds.net, and you'll get the code.

## Contributing

[DEVELOPING.md](DEVELOPING.md) covers building from source, running the tests and how the code is laid out.

## License

MIT. See [LICENSE](LICENSE).

# Samap Print

Print from anywhere to a printer that sits on **person B's phone hotspot**.

```
Person A (anywhere) ──► Website (Cloudflare, free) ◄── checks every 8 s ── Samap Printer app on B's phone
                                                                                │ hotspot
                                                                                ▼
                                                                         Brother printer
```

* **server/** – the website person A uses + the job queue (Cloudflare Worker, free plan).
* **android/** – the "Samap Printer" app for person B's phone.
* **test/** – a fake printer and a laptop test runner.

Cost: ₹0 (Cloudflare free plan, no extra hardware).

---

## 1. Put the website online (person A, once, ~15 min)

You need a free Cloudflare account and Node.js (https://nodejs.org, LTS) on your laptop.

```bash
cd server
npm install
npx wrangler login                          # opens the browser, log in to Cloudflare

npx wrangler d1 create samap                # copy the "database_id" it prints
npx wrangler kv namespace create FILES      # copy the "id" it prints
```

Open `server/wrangler.toml` and paste the two IDs in place of `PUT_YOUR_D1_DATABASE_ID_HERE`
and `PUT_YOUR_KV_NAMESPACE_ID_HERE`. Then:

```bash
npm run db:init                             # creates the tables
npx wrangler secret put PRINT_PIN           # type the PIN you will use on the website (6+ digits)
npx wrangler secret put DEVICE_TOKEN        # type a long random key, e.g. 24 random letters/numbers
npm run deploy
```

The last command prints your website address, like `https://samap-print.<your-name>.workers.dev`.
Open it on your phone, enter the PIN, and add it to your home screen.

## 2. Get the app (APK)

**Option A – GitHub builds it for you (no Android Studio needed)**
1. Create a new **private** GitHub repository and upload this whole folder to it.
2. Open the repository → **Actions** → "Build Android app" → it runs by itself (or press **Run workflow**).
3. When it finishes (green tick, ~5 min) open the run and download **samap-printer-apk**. Inside is `app-debug.apk`.

**Option B – Android Studio**
Open the `android` folder in Android Studio → wait for sync → **Build ▸ Build App Bundle(s) / APK(s) ▸ Build APK(s)**.
The APK is at `android/app/build/outputs/apk/debug/app-debug.apk`.

## 3. Set up person B's phone (person A does this, once)

1. **Hotspot** (Settings ▸ Hotspot): choose a name and password you will never change, set **band = 2.4 GHz**,
   and turn **off** "Turn off hotspot automatically". Turn the hotspot ON.
2. **Printer → hotspot**: on the Brother printer (its panel/Wi-Fi button or the Brother Mobile Connect app),
   connect it to B's hotspot like any Wi-Fi network (normal Wi-Fi mode, not Wi-Fi Direct).
3. **Install the APK** on B's phone (send it by WhatsApp/Drive; allow "install unknown apps" when asked).
4. Open **Samap Printer**:
   * Under **Connection**, type the website address and the **DEVICE_TOKEN**, press **Save**.
   * Press setup buttons **1–4** (notifications, background/battery, hotspot, Autostart on Xiaomi/Vivo/Oppo/Realme).
   * Press **START**. Within a few seconds it should say **"Ready - waiting for print jobs"** and show the printer name.
5. On your phone, open the website: the top card should say **Printer ready**.

The app starts by itself after the phone restarts.

## 4. Daily use

**Person A**: open the website → choose a photo or PDF → Colour / Black & white / Brown, copies, pages (PDF),
paper, quality → **Print**. The "Recent prints" list shows *Waiting → Sent to phone → Printing… → Printed ✓*.
If something goes wrong it says why (e.g. "No paper - ask B to add paper") and failed jobs have a **Retry** button.

**Person B**: keep the hotspot ON, the phone charging, and paper in the printer. When there is a jam or no paper,
the phone rings with an alarm-style notification that says exactly what to do.

When A is next to the printer he can also just connect to B's hotspot and print normally from Android.

## 5. How printing works

The app asks the printer what it accepts (IPP, the same protocol AirPrint/Mopria use):
* If it accepts **JPEG/PDF**, the file is sent as-is with your settings.
* Otherwise the app draws each page itself at 300 dpi and sends **PWG raster**, which every Mopria printer understands.
  (Landscape photos are turned automatically to use the whole sheet.)

No printer driver is needed.

## 6. Test without a printer (on a laptop)

```bash
# terminal 1 – local website  (create server/.dev.vars with PRINT_PIN="2468" and DEVICE_TOKEN="test")
cd server && cp wrangler.toml wrangler.local.toml   # put any dummy IDs in it
npx wrangler d1 execute samap --local --file schema.sql -c wrangler.local.toml
npx wrangler dev -c wrangler.local.toml             # http://127.0.0.1:8787

# terminal 2 – fake printer (saves every job; raster pages become PNG files)
pip install pillow
python test/fake_printer.py --port 8631 --out printed            # add --formats image/pwg-raster to test raster, --jam to test alerts

# terminal 3 – run the app's printing engine on the laptop
javac -d build android/app/src/main/java/com/samap/printer/core/*.java test/java/E2E.java
java -cp build E2E http://127.0.0.1:8787 test 127.0.0.1:8631 work 60
```

Then upload something on http://127.0.0.1:8787 (PIN 2468) and watch it "print".

## 7. Troubleshooting

| Website says | Fix |
|---|---|
| Printer phone is offline | B's hotspot/mobile data is off, or the app was stopped / killed by battery saver (redo setup buttons 2 and 4) |
| Phone online, printer not found | Printer off, or not connected to B's hotspot (check the hotspot's connected devices; 2.4 GHz) |
| Paper jam / No paper / Cover open | B fixes it and presses Resume/OK on the printer; printing continues by itself |
| File never arrived from the website | Press Retry |
| Printer refused the job (0x040…) | Send the "Details" text from the app screen to whoever maintains this |

Limits: files up to 20 MB; Cloudflare free plan (100,000 requests/day, 1,000 uploads/day) is far more than needed.
If B changes phones, install the app again and give the new hotspot the **same name and password**.

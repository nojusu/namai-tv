# Namai TV

Paprastas Android TV / Google TV pradžios ekranas, kuris nustatomas iš Home Assistant: programos, scenos, šviesos, kameros, orai ir namų būsena.

- `custom_components/namai_tv` – Home Assistant integracija (susiejimas kodu, nustatymų langas, vietinis API)
- `android` – TV programa (Java, be papildomų bibliotekų, ~340 KB, su [hls.js](https://github.com/video-dev/hls.js) kamerų vaizdui, Apache 2.0)

## Diegimas

1. HACS → ⋮ → *Custom repositories* → `https://github.com/nojusu/namai-tv`, tipas *Integration*. Įdiek ir perkrauk HA.
2. Įdiek `namai-tv.apk` iš [Releases](https://github.com/nojusu/namai-tv/releases) televizoriuje ir atidaryk **Susieti namus**.
3. HA: *Settings → Devices & services → Add integration → Namai TV*, įvesk TV rodomą kodą.
4. Turinį rinkis integracijos nustatymuose (**Configure**). TV pasikeičia iš karto.

## Atnaujinimas

HACS atnaujina integraciją, o joje yra ir tos pačios versijos TV programa. Perkrovus HA, *Settings → Updates* atsiranda „TV programa“: paspaudus **Install**, televizorius ją pasiima iš HA ir įsidiegia.

Nauja versija išleidžiama pakeitus `version` faile `custom_components/namai_tv/manifest.json` ir įkėlus į `main`: „GitHub Actions“ patikrina, sukompiliuoja ir sukuria Release. Reikia dviejų *Actions secrets*: `KEYSTORE_BASE64` ir `KEYSTORE_PASS`.

## Pranešimai televizoriuje

```yaml
action: namai_tv.show_notification
data:
  title: Kieme žmogus
  message: Priekinė kamera
  camera: camera.priekis   # nebūtina, rodo vaizdą
  icon: mdi:account        # nebūtina
  duration: 20             # sekundės, nebūtina
```

Kad pranešimai matytųsi virš kitų programų, programai reikia leidimo: `adb shell appops set lt.nojus.namai SYSTEM_ALERT_WINDOW allow`. Kai ekranas išjungtas, pranešimai praleidžiami.

## Kameros mygtukas

*Configure → Kameros mygtukas pulte*: parink kamerą ir pulto mygtuką. Mygtukas parodo ir paslepia kamerą ekrano kampe virš bet kurios programos. Tam reikia prieinamumo (accessibility) paslaugos `lt.nojus.namai/lt.nojus.namai.KeyService`. Ji mato tik pulto mygtukus, ekrano turinio neskaito.

## Orai

Fonas „Paros metas ir orai“ piešiamas gyvai (`Sky.java`): saulė, tikra mėnulio fazė, debesys, lietus, sniegas, rūkas, žaibai. Paspaudus orus viršuje atsidaro išsami prognozė. Lauko temperatūrai galima parinkti savo jutiklį.

## Saugumas

Kiekvienas televizorius turi atsitiktinį raktą. Jis tinka tik `/api/namai_tv/` ir tik toms esybėms, kurias parinkai; Susieti galima tik iš vietinio tinklo.

Dashboardui gali parinkti HA naudotoją be administratoriaus teisių: tada TV prisijungia juo pats, be slaptažodžio, tik iš vietinio tinklo. Pašalinus televizorių, jo prisijungimas panaikinamas.

## Kompiliavimas ir testai

```bash
sudo apt install openjdk-21-jdk-headless aapt apksigner zipalign dalvik-exchange libandroid-23-java
KEYSTORE=raktas.jks KEYSTORE_PASS=... ./release.sh
pip install -r requirements_test.txt && pytest
```

Ikonos: [Material Design Icons](https://pictogrammers.com/library/mdi/) (Apache 2.0), atnaujinamos su `node android/tools/icons.mjs <@mdi/js>`.

# Namai TV

Paprastas Android TV / Google TV pradžios ekranas, kuris nustatomas iš Home Assistant: programos, Jellyfin „Tęsti žiūrėjimą“, scenos, šviesos, kameros, orai ir namų būsena.

- `custom_components/namai_tv` – Home Assistant integracija (susiejimas kodu, nustatymų langas, vietinis API)
- `android` – TV programa (Java, be papildomų bibliotekų, ~175 KB)

## Diegimas

1. Nukopijuok `custom_components/namai_tv` į Home Assistant `/config/custom_components/` ir perkrauk HA.
2. Įdiek APK televizoriuje ir atidaryk **Susieti namus**.
3. HA: *Settings → Devices & services → Add integration → Namai TV*, įvesk TV rodomą kodą.
4. Turinį rinkis integracijos nustatymuose (**Configure**). TV pasikeičia iš karto.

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

## Jellyfin

Reikia HA Jellyfin integracijos ir oficialios Jellyfin programos televizoriuje. Paspaudus televizorius atidaro filmo langą, o HA per serverį paspaudžia „Play“ toje programoje, kurios IP adresas sutampa su televizoriaus. Jei jos atpažinti nepavyksta, lieka atidarytas filmo langas.

## Saugumas

Kiekvienas televizorius turi atsitiktinį raktą. Jis tinka tik `/api/namai_tv/` ir tik toms esybėms, kurias parinkai; Susieti galima tik iš vietinio tinklo.

Dashboardui gali parinkti HA naudotoją be administratoriaus teisių: tada TV prisijungia juo pats, be slaptažodžio, tik iš vietinio tinklo. Pašalinus televizorių, jo prisijungimas panaikinamas.

## Kompiliavimas ir testai

```bash
sudo apt install openjdk-21-jdk-headless aapt apksigner zipalign dalvik-exchange libandroid-23-java
KEYSTORE=raktas.jks KEYSTORE_PASS=... android/build.sh
pip install pytest-homeassistant-custom-component && pytest
```

Ikonos: [Material Design Icons](https://pictogrammers.com/library/mdi/) (Apache 2.0), atnaujinamos su `node android/tools/icons.mjs <@mdi/js>`.

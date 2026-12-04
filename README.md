# Bougie — appli Android

Une bougie animée plein écran : la flamme vacille, penche quand on glisse le doigt,
s'éteint d'une touche (avec fumée) et se rallume d'une autre. L'écran reste allumé.

## Synchro entre téléphones proches (Bluetooth LE)

Les téléphones qui ont le même **code de groupe** s'allument et s'éteignent ensemble.
Pas d'appairage, pas de réseau : chaque téléphone diffuse l'état de son groupe en BLE
et écoute les autres. Un changement se propage de proche en proche (portée ~10–30 m
par saut), et un téléphone qui arrive prend tout de suite l'état du groupe.

- Le bandeau en haut indique le nombre de bougies à proximité et le groupe ; touche-le pour changer de code.
- Autorisation demandée : « Appareils à proximité » (Android 12+) ou localisation (Android 8–11, qui exige aussi la localisation activée).
- La synchro s'arrête quand l'appli passe en arrière-plan.
- Format de la trame : voir l'en-tête de `BleSync.java` (données constructeur 0xFFFF, réservé aux essais).

## Construire

**Android Studio** : File → Open → ce dossier, puis Run ▶.

**Ligne de commande** (SDK Android installé, `ANDROID_HOME` défini) :

    ./gradlew assembleDebug
    adb install app/build/outputs/apk/debug/app-debug.apk

**GitHub Actions** : pousse ce dossier dans un dépôt GitHub ; le workflow
`.github/workflows/build.yml` construit l'APK et le met en artefact `bougie-apk`
(onglet Actions → dernier run).

## Structure

- `app/src/main/assets/index.html` — l'animation (HTML/CSS/JS)
- `app/src/main/java/fr/frederic/bougie/MainActivity.java` — WebView plein écran, autorisations, pont JS
- `app/src/main/java/fr/frederic/bougie/BleSync.java` — diffusion / écoute BLE et règle de fusion des états
- `app/src/main/res/drawable/ic_launcher_foreground.xml` — icône adaptative

minSdk 26 (Android 8), targetSdk 35.

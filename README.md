# Bougie — appli Android

Une bougie animée plein écran : la flamme vacille, penche quand on glisse le doigt,
s'éteint d'une touche (avec fumée) et se rallume d'une autre. L'écran reste allumé.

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
- `app/src/main/java/fr/frederic/bougie/MainActivity.java` — WebView plein écran, mode immersif, écran maintenu allumé
- `app/src/main/res/drawable/ic_launcher_foreground.xml` — icône adaptative

minSdk 26 (Android 8), targetSdk 35. Aucune permission demandée.

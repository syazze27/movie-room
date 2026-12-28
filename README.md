# Movie Room

A private movie date for two. The person sharing uses the Android app. The partner only needs the website.

- `site/` is the website. GitHub Pages puts it online.
- `android/` is the app. GitHub builds `MovieRoom.apk` and puts it on the Releases page.

## First time
1. Upload everything in this folder to a public repository, including the `.github` folder.
2. Settings > Pages > Source: choose **GitHub Actions**.
3. Actions > Build Movie Room > Run workflow.
4. On an Android phone (Android 10 or newer for movie sound), open Releases and tap `MovieRoom.apk`.

The signing key in `android/app` is a test key that anyone can see. Make a private one before giving the app to other people.

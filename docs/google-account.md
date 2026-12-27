# Automatic sync of private albums

The app can sign in to Google Photos once and then keep the albums you choose up to date, without any public link. It uses Google's own interface for photo frames, the [Google Photos Ambient API](https://developers.google.com/photos/ambient/guides/about).

**Read this first:** Google requires that a project is [accepted into the Google Photos partner program](https://developers.google.com/photos/partner-program/overview) before it can use this interface. Whether Google accepts a personal project is up to Google. Until then signing in may work, but Google refuses to give photos and the app says so.

## 1. Ask Google for access
Open the [partner program page](https://developers.google.com/photos/partner-program/overview) and express interest. Say that you want the Ambient API for a photo frame.

## 2. Create a project
1. Open the [Google Cloud Console](https://console.cloud.google.com/) and create a project. No billing is needed.
2. Under **APIs & Services → Library**, find **Google Photos Ambient API** and enable it.
3. Under **Google Auth Platform**, fill in the app name and your email address.
4. Under **Audience**, choose **Personal** if it is offered. Otherwise choose **External** and then **Publish app**. In "Testing", Google ends the sign-in [after seven days](https://support.google.com/cloud/answer/15549945).
5. Under **Clients**, create a client of the type **TVs and Limited Input devices** and download its JSON file.

Google describes these steps in [Configure your app for the Ambient API](https://developers.google.com/photos/ambient/guides/configure-your-app).

## 3. Connect the frame
1. Copy the JSON file to the tablet.
2. In the app choose **My Google Photos → Sync my albums automatically → Choose the client file**, then delete the file from the tablet.
3. Tap **Sign in with Google** and scan the QR code with your phone. An "unverified app" warning is expected, because the project is your own.
4. Choose albums. The slideshow starts by itself.

## Privacy
- The file and the sign-in are encrypted on the tablet, sent only to Google, and not included in backups.
- Do not publish the JSON file and do not add it to this repository.
- **Settings → Google Photos: connected → Disconnect** removes the frame and its permission from your account. You can also do that in your [Google Account](https://myaccount.google.com/connections).
- Saved photos stay on the tablet so that the slideshow works offline. Choosing another source removes them.

# With Office Panel Kiosk

[Office Panel Kiosk](https://github.com/yayaya142/office-panel-kiosk) shows a Home Assistant dashboard and can open this app as its photo mode. Photo Frame notices that the kiosk is installed and adapts by itself. Nothing in the kiosk has to change.

## Set up
1. In Photo Frame, choose the photos once, so that it opens straight to the slideshow.
2. In the kiosk's settings, choose **Photo Frame Slideshow** as the photo app and give the kiosk the permissions it asks for. "Usage access" is how it knows that photos are on the screen.
3. In the tablet's battery settings, exclude both apps from sleeping.

In Home Assistant, set the mode to `Photos` or `Panel`.

## Who does what
| | Kiosk | Photo Frame |
|---|---|---|
| Dashboard or photos, also after a restart | ✓ | Does not start by itself |
| Turning the screen on and off | ✓ | Only keeps it on while photos are shown |
| Brightness | ✓ | Leaves it alone; the night mode darkens the picture instead |
| Photos, clock, night mode, looking for new photos | | ✓ |

The kiosk learns from Android's list of opened and closed screens that photos are showing. When another screen of Photo Frame closes, that entry comes last and looks as if the photos were gone. Photo Frame therefore reads its own part of the list, which needs no permission, and if necessary opens the slideshow once more by way of an invisible screen.

While Android's lock screen is there, even one without a code, the kiosk reports `unknown` with `keyguard_locked`, although the photos show above it. Turning the screen off through the kiosk also locks the tablet. When the screen comes back, Photo Frame therefore closes a lock screen that has no code.

To turn all of this off: Photo Frame → Settings → "Work with Office Panel Kiosk".

## Good to know
- **With a PIN or password on the tablet,** the kiosk does not open another app while the tablet is locked, and reports `keyguard_locked`. A slideshow that is already open stays visible above the lock screen. To switch from the dashboard to photos at any time, the tablet must be unlocked.
- **Night:** choose one of the two. Either Home Assistant turns the screen off through the kiosk, or Photo Frame's night mode shows dim photos, a clock or black.

Every change to Photo Frame is tested on emulators with Android 11, 13 and 14 together with the published kiosk 1.0.1: opening, returning from the settings, the screen going off and on, also with a lock screen without a code, brightness, changing to the dashboard and back.

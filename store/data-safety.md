# Data safety form answers

Play Console → **Policy → App content → Data safety**.

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Is all of the user data collected by your app encrypted in transit? | (Not asked when you answer "No") |
| Do you provide a way for users to request that their data is deleted? | (Not asked when you answer "No") |

Why "No" is accurate:
- The app has **no INTERNET permission** and contains **no third-party SDKs** (no analytics, ads or crash reporting).
  Nothing can be sent to the developer or to any server.
- Touch and keyboard input is converted on the device and sent over a direct Bluetooth link to the computer the user
  chose to pair. It is never sent to the developer or to any third party, and it is not stored.
- Settings, the last-connected Bluetooth address and the chosen computer type are stored only in the app's private
  storage on the device.

## Other "App content" declarations
| Section | Answer |
|---|---|
| Privacy policy | https://thrishankkuntimaddi.github.io/trackpad/privacy.html |
| Ads | **No, my app does not contain ads** |
| App access | **All functionality is available without special access** (no login) |
| Content rating | Fill in the IARC questionnaire: category **Utility, Productivity, Communication, or Other**; answer **No** to all content questions → rated **Everyone / PEGI 3** |
| Target audience | **18 and over** (or 13+). Don't select under-13 ages, or the Families policy applies |
| News app | No |
| COVID-19 apps | No |
| Data safety | As above |
| Government apps | No |
| Financial features | None |
| Health | None |
| **Foreground service permissions** | Declare **Connected device** (`FOREGROUND_SERVICE_CONNECTED_DEVICE`). Use case: *"Keeps the Bluetooth HID connection to the user's paired computer alive while the screen is off or the user switches apps. Android unregisters Bluetooth HID apps that leave the foreground, which would disconnect the trackpad. The service runs only while the trackpad is active, shows an ongoing notification, and stops from its Stop button."* Google asks for a short video link: record the app connected to a computer, switch apps, show the cursor still moving, then tap **Stop** in the notification (upload as an unlisted YouTube video). |

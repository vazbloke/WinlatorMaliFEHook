# Winlator QoL

An Xposed/LSPatch module with some Quality of Life improvements to the incredible Winlator: 
Front-end support for unified Android gaming frontends (like Retrohrai, Daijisho, Pegasus), Global Hide touch screen controls setting.

<video src="[Page not found · GitHub · GitHub](https://github.com/user-attachments/assets/8536ff60-12e0-4b2f-9923-30adeda54e11)" autoplay loop muted playsinline width="100%"> </video>

## Features

* **Direct Game Launching:** Bypasses the Winlator UI entirely. 
* **Seamless Auto-Quit:** Automatically intercepts Winlator's internal exit routines and drops you smoothly back into your frontend.
* **Automatic Shortcut Sync/Export:** Shortcuts created in any container get automatically saved as `.desktop` (`~/Downloads/Winlator/FrontendShortcuts`). Updates on shortcut edit(. Your frontend can scan this folder to build the game library.
* **Touch Control hide Global:** A setting to globally visually show/hide Winlator's on-screen touch controls on boot for a cleaner, controller-first experience.

## Installation and FE configuration

Install apk, and enable in Vector/Xposed/LSPosed manager. Can also patch into the apk using LSPatch.

To launch a game from your unified frontend, you need to point it to the exported `.desktop` files and pass a specific Intent Launch Command.

**Export Directory:** `Internal Storage/Download/Winlator/FrontendShortcuts/`

**Launch Command (Example for Retrohrai ):** Configure your platform to pass the file path as an extra using the `-e` flag. You **must** include the `-S` flag to force-stop Winlator before launching to ensure a clean boot.

Plaintext
```
-S -n com.winlator/com.winlator.MainActivity -e frontend_desktop_path {file.path}
```

Same thing can be launched via adb by prepending `adb shell am start` to the above. Having spaces in the file path could have issues i think

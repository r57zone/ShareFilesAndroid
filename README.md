[![EN](https://user-images.githubusercontent.com/9499881/33184537-7be87e86-d096-11e7-89bb-f3286f752bc6.png)](https://github.com/r57zone/ShareFilesAndroid/) 
[![RU](https://user-images.githubusercontent.com/9499881/27683795-5b0fbac6-5cd8-11e7-929c-057833e01fb1.png)](https://github.com/r57zone/ShareFilesAndroid/blob/master/README.RU.md) 
← Choose language | Выберите язык

# ShareFiles Android
App for sharing files between Android devices and PCs using FTP.

[![Screenshots](https://github.com/user-attachments/assets/0e43709c-6e93-4580-939c-92acc6835b9c)](https://github.com/user-attachments/assets/85bfc51a-78b4-4831-8f71-6cd723322bc0)
![Widget](https://github.com/user-attachments/assets/4e78b66a-e2e5-4c46-926b-264957b53837)
[![Explorer](https://github.com/user-attachments/assets/f8f35c0e-7699-43db-852b-cf3181a5de2f)](https://github.com/user-attachments/assets/8cbb646f-d711-49b6-9408-237c3465a155)

## Features
![flag-united-kingdom](https://github.com/user-attachments/assets/8c03c9b8-d154-466f-b9c4-6ea60278d537)
![flag-russia](https://user-images.githubusercontent.com/9499881/27683795-5b0fbac6-5cd8-11e7-929c-057833e01fb1.png)
![flag-china](https://github.com/user-attachments/assets/16848591-2baf-4300-893b-b95d5249a34e)
![flag-spanish](https://github.com/user-attachments/assets/a892b7ce-d83f-4914-9c54-9ba16c9c9e38)
![flag-brazil](https://github.com/user-attachments/assets/f2544579-81df-43b4-94c5-59c569828182)
![flag-french](https://github.com/user-attachments/assets/57f54331-32a3-4146-823c-4aa85a4c6669)
![flag-germany](https://github.com/user-attachments/assets/11066aa3-7c0d-4507-9df1-cad00fe53fad)
![flag-japan](https://github.com/user-attachments/assets/37cfc183-4de7-4d5a-a698-0da1286a6ee1)
![flag-egypt](https://github.com/user-attachments/assets/44399d0f-f05f-4d44-a4ab-13b6d7ded087)
![flag-saudi-arabia](https://github.com/user-attachments/assets/07d7d133-5a21-4bde-8c37-c1ef3772ac91)
![flag-united-arab-emirates](https://github.com/user-attachments/assets/81d3b610-a2f4-44c9-b2ad-20e4d7cfb2b2)
![flag-italy](https://github.com/user-attachments/assets/692490d6-bc53-446f-99b8-bf2becb8ec0d)
![flag-north-korea](https://github.com/user-attachments/assets/5b315a3d-6ce0-4cbb-b7a3-133ef2bcb2c5)
![flag-south-korea](https://github.com/user-attachments/assets/ed3d3778-9193-444a-85fd-ac5dd7bc91c6)
![flag-turkey](https://github.com/user-attachments/assets/e18e5455-7321-4632-bf3f-19921b42a7ce)

- Support for 12 interface languages: English, Russian, Simplified and Traditional Chinese, Spanish, Brazilian Portuguese, French, German, Japanese, Arabic, Italian, Korean, and Turkish.
- Automatically start the FTP server when connected to Wi-Fi.
- Support for username and password authentication, as well as anonymous access.
- Control the FTP server using a widget that mimics the app icon.
- Support for light and dark themes.

## Setup
1. Install the app and grant it access to your device's files.
2. (Recommended) Assign a static local IP address to your smartphone in your router settings. You can do this by reserving an IP address for the device's MAC address.
3. Open the app and start the FTP server.
4. Tap the FTP server address in the app to generate a ready-to-use link for creating a Windows shortcut. This allows you to access your smartphone's files directly through Windows File Explorer.

   You can also create a shortcut manually:

   Right-click on the Windows desktop → **New → Shortcut** and enter one of the following commands.

   **For anonymous access:**
   ```cmd
   %windir%\explorer.exe ftp://192.168.0.101:3725/Podcasts/```

   **For authenticated access::**
   ```cmd
   %windir%\explorer.exe ftp://login:password@192.168.0.101:3725/Podcasts/
   ```

   Replace the IP address, port, username, and password with the values configured in the app.

5. Add the app's widget to your smartphone's home screen for quick access to FTP server controls.

## Download
>Supports Android 9+.

**[Download](https://github.com/r57zone/ShareFilesAndroid/releases)**

## Credits
- [Claude AI](https://claude.ai) - for writing assistance.
- [ChatGPT](https://chatgpt.com) — for the app icon.

## Обратная связь
`r57zone@gmail.com`